package top.ispace.wiseeye.stream

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.Log
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.camera.core.CameraSelector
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

    /** 切换前/后摄像头 */
    fun switchCamera() {
        facing = if (facing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        doBind()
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
                // CameraX 的 targetRotation 是「相对设备自然方向」的。自然方向(0) = 竖屏，
                // 90 = 横屏；之前把两者用反了。实际的像素旋转由 CameraGlRenderer 按
                // SurfaceRequest.TransformationInfo.rotationDegrees 完成。
                val targetRotation = if (rotation == 90) Surface.ROTATION_0 else Surface.ROTATION_90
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
                try {
                    val ri = encoderPreview.resolutionInfo
                    val dm = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
                    OrientationDebug.camera = "cfg=$rotation tr=$targetRotation sensor=${camera.cameraInfo.sensorRotationDegrees} disp=$dm riRes=${ri?.resolution} riRot=${ri?.rotationDegrees} out=${outW}x${outH}"
                } catch (e: Exception) {
                    OrientationDebug.camera = "diag:${e.message}"
                }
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
    }
}
