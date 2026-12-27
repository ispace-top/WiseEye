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
                // 用户会按输出方向把手机转成横 / 竖使用（本 App 的 requestedOrientation 也同步切换）。
                // 横屏(config=0，手机横放) → target 0，CameraX rotationDegrees=90；
                // 竖屏(config=90，手机竖放) → target 90，rotationDegrees=0。
                // CameraGlRenderer 再按这个角度做像素级旋转和居中裁剪。
                val targetRotation = if (rotation == 90) Surface.ROTATION_90 else Surface.ROTATION_0
                val rawW = width.coerceAtLeast(1)
                val rawH = height.coerceAtLeast(1)
                val resSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(rawW, rawH), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    ).build()

                p.unbindAll()
                glRenderer?.release()
                glRenderer = null
                val outW = if (rotation == 90) rawH else rawW
                val outH = if (rotation == 90) rawW else rawH
                val renderer = CameraGlRenderer(s, outW, outH, mirrorFront = facing == CameraSelector.LENS_FACING_FRONT)
                glRenderer = renderer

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
                zoomController = ZoomControllerFactory.create(camera)
                zoomController?.let { onZoomReady?.invoke(it) }
                Log.i(TAG, "camera facing=$facing available=$available")
                onCameraState?.invoke(available, facing)
            } catch (e: Exception) {
                Log.e(TAG, "camera bind failed", e)
                glRenderer?.release()
                glRenderer = null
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
