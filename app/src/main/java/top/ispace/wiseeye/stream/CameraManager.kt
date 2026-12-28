package top.ispace.wiseeye.stream

import android.content.Context
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalLensFacing
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner

/**
 * 基于 CameraX 的相机采集，将 Preview 直接输出到编码器输入 Surface（零拷贝）。
 * 支持前/后摄切换与输出方向旋转，同时创建 [ZoomController]。
 */
@OptIn(markerClass = [ExperimentalLensFacing::class])
class CameraManager(private val context: Context) {

    private var provider: ProcessCameraProvider? = null
    private var zoomController: ZoomController? = null
    private var surface: Surface? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var facing = CameraSelector.LENS_FACING_BACK
    private var rotation = Surface.ROTATION_0

    /** 变焦控制器就绪回调（相机绑定后触发） */
    var onZoomReady: ((ZoomController) -> Unit)? = null

    /** 相机/绑定失败回调（主线程触发）。 */
    var onError: ((String) -> Unit)? = null

    /** 可用摄像头朝向与当前朝向变化回调（主线程触发）。 */
    var onCameraState: ((List<Int>, Int) -> Unit)? = null

    private var glRenderer: CameraGlRenderer? = null
    private var rendererOutW = 0
    private var rendererOutH = 0
    private var rendererOutRotation = -1
    private var width = 1280
    private var height = 720

    fun bind(
        surface: Surface,
        lifecycleOwner: LifecycleOwner,
        facing: Int = CameraSelector.LENS_FACING_BACK,
        rotation: Int = 0,
        width: Int = 1280,
        height: Int = 720
    ) {
        this.surface = surface
        this.lifecycleOwner = lifecycleOwner
        this.facing = facing
        this.rotation = rotation
        this.width = width
        this.height = height
        doBind()
    }

    /**
     * 按 后置 → 前置 → USB外置(由系统 Camera2 HAL 暴露的 LENS_FACING_EXTERNAL) 轮询摄像头。
     * 无内置摄像头、只有 USB 摄像头的开发板也会自动选择可用摄像头。
     */
    fun switchCamera() {
        val p = provider
        val available = if (p != null) availableFacings(p) else emptyList()
        facing = nextFacing(available, facing)
        doBind()
    }

    fun availableFacings(): List<Int> = provider?.let { availableFacings(it) } ?: emptyList()

    /** 切换到指定可用朝向；USB 外置等超过两种摄像头时由设置 UI 选择。 */
    fun switchToFacing(newFacing: Int) {
        val p = provider ?: return
        if (newFacing in availableFacings(p)) {
            facing = newFacing
            doBind()
        }
    }

    private fun availableFacings(p: ProcessCameraProvider): List<Int> {
        val result = mutableListOf<Int>()
        for (info in p.availableCameraInfos) {
            val facingValue = try {
                info.lensFacing
            } catch (_: Exception) {
                CameraSelector.LENS_FACING_UNKNOWN
            }
            if (facingValue != CameraSelector.LENS_FACING_UNKNOWN && facingValue !in result) {
                result.add(facingValue)
            }
        }
        return result.sortedBy {
            when (it) {
                CameraSelector.LENS_FACING_BACK -> 0
                CameraSelector.LENS_FACING_FRONT -> 1
                CameraSelector.LENS_FACING_EXTERNAL -> 2
                else -> 3
            }
        }
    }

    /** 设置输出方向（0=横屏，90=竖屏） */
    fun setRotation(rotation: Int) {
        this.rotation = rotation
        doBind()
    }

    fun currentFacing(): Int = facing

    /** 重新绑定（刷新本地预览） */
    fun refresh() {
        doBind()
    }

    private fun doBind() {
        val s = surface ?: return
        val lo = lifecycleOwner ?: return
        val main = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                // 没有后置摄像头（例如只有 USB 外置摄像头的开发板）时，自动落到第一个可用摄像头。
                val available = availableFacings(p)
                if (available.isNotEmpty() && facing !in available) facing = available.first()
                // 本 App 的 rotation=90 表示竖屏输出（Activity 锁竖屏）、0 表示横屏输出。
                // CameraX targetRotation 沿用已验证的映射：竖屏 → ROTATION_90、横屏 → ROTATION_0。
                // 编码流的最终方向由 CameraGlRenderer 按 SurfaceTexture 矩阵 + 界面方向处理。
                val targetRotation = targetRotationFor(rotation)
                val rawW = width.coerceAtLeast(1)
                val rawH = height.coerceAtLeast(1)
                // 不指定时 CameraX 默认按 4:3 选尺寸，会把「1280x720 / 1920x1080」
                // 选成 1280x960 / 1920x1440，随后 cover 裁剪成巨大局部画面。
                // 让 AspectRatioStrategy 跟着用户选的输出比例走，才会得到对应的 16:9 / 4:3 流。
                val aspectStrategy = if (is16By9(rawW, rawH)) {
                    AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                } else {
                    AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
                }
                val resSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspectStrategy)
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(rawW, rawH), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    ).build()

                p.unbindAll()
                val outW = if (rotation == 90) rawH else rawW
                val outH = if (rotation == 90) rawW else rawH
                // 摄像头切换 / 预览刷新时复用同一个 GL renderer。旧实现在每次切换时
                // release 旧 renderer 并新建，旧 cleanup 的 eglTerminate 与新的 EGL
                // context 竞争，可能让新摄像头帧写不到编码器 Surface（预览已是前置，
                // 服务端却仍是后置）。复用的 renderer 只需更新镜像并 attach 新 request。
                val extraRotation = rendererRotationFor(rotation)
                val renderer = glRenderer?.takeIf {
                    rendererOutW == outW && rendererOutH == outH && rendererOutRotation == extraRotation
                }
                    ?: run {
                        glRenderer?.release()
                        CameraGlRenderer(s, outW, outH, extraRotation).also {
                            glRenderer = it
                            rendererOutW = outW
                            rendererOutH = outH
                            rendererOutRotation = extraRotation
                        }
                    }
                renderer.setMirrorFront(facing == CameraSelector.LENS_FACING_FRONT)

                // 编码器预览（推流用）
                val encoderPreview = Preview.Builder().setResolutionSelector(resSelector).build()
                encoderPreview.setTargetRotation(targetRotation)
                encoderPreview.setSurfaceProvider(main) { request -> renderer.attach(request, main) }
                val useCases = mutableListOf<UseCase>(encoderPreview)
                // 显示预览（本地预览，若有 PreviewView）
                PreviewViewProvider.surfaceProvider?.let { sp ->
                    Log.i(TAG, "绑定显示预览")
                    val displayPreview = Preview.Builder().setResolutionSelector(resSelector).build()
                    displayPreview.setTargetRotation(targetRotation)
                    displayPreview.setSurfaceProvider(sp)
                    useCases.add(displayPreview)
                } ?: Log.w(TAG, "显示预览未绑定(surfaceProvider 为 null)")
                val selector = CameraSelector.Builder().requireLensFacing(facing).build()
                val camera = p.bindToLifecycle(lo, selector, *useCases.toTypedArray())
                // 用稳定的传感器方向决定矩阵后的画面宽高是否互换（90/270° 交换）。
                renderer.setSensorRotationDegrees(camera.cameraInfo.sensorRotationDegrees)
                zoomController = ZoomControllerFactory.create(camera)
                zoomController?.let { onZoomReady?.invoke(it) }
                Log.i(TAG, "camera facing=$facing available=$available")
                onCameraState?.invoke(available, facing)
            } catch (e: Exception) {
                Log.e(TAG, "camera bind failed", e)
                glRenderer?.release()
                glRenderer = null
                rendererOutW = 0
                rendererOutH = 0
                rendererOutRotation = -1
                onError?.invoke("camera bind failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }, main)
    }

    fun getZoomController(): ZoomController? = zoomController

    fun unbind() {
        try {
            provider?.unbindAll()
        } catch (_: Exception) {
        }
        glRenderer?.release()
        glRenderer = null
        rendererOutW = 0
        rendererOutH = 0
        rendererOutRotation = -1
        surface = null
        lifecycleOwner = null
        zoomController = null
    }

    companion object {
        private const val TAG = "CameraManager"

        /**
         * 后置 → 前置 → USB 外置 的循环；只有一种摄像头时保持该摄像头。
         * 独立成纯函数便于单元测试。
         */
        /** 可选朝向超过两种（后置/前置/USB 外置）时用列表选择，而不是盲目循环。 */
        internal fun shouldShowCameraPicker(available: List<Int>): Boolean = available.size > 2

        /** 与 AspectRatioStrategy 配套：16:9 请求必须显式指定 16:9 策略，否则 CameraX 默认 4:3。 */
        internal fun is16By9(width: Int, height: Int): Boolean = width * 9 == height * 16

        /** 已验证的 CameraX targetRotation 映射：竖屏(rotation=90) → ROTATION_90，横屏 → ROTATION_0。 */
        internal fun targetRotationFor(configRotation: Int): Int =
            if (configRotation == 90) Surface.ROTATION_90 else Surface.ROTATION_0

        /**
         * SurfaceTexture 矩阵已经给出设备自然方向的画面。再按界面方向额外逆时针旋转：
         * 竖屏 0°、横屏 90°；旋转由 GL 顶点几何完成。
         */
        internal fun rendererRotationFor(configRotation: Int): Int = if (configRotation == 90) 0 else 90

        internal fun nextFacing(available: List<Int>, current: Int): Int {
            if (available.isEmpty()) {
                return if (current == CameraSelector.LENS_FACING_BACK) {
                    CameraSelector.LENS_FACING_FRONT
                } else {
                    CameraSelector.LENS_FACING_BACK
                }
            }
            if (available.size == 1) return available[0]
            val index = available.indexOf(current)
            val next = if (index < 0) 0 else (index + 1) % available.size
            return available[next]
        }
    }
}
