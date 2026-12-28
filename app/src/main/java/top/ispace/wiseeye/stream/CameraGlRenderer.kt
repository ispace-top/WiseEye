package top.ispace.wiseeye.stream

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.SurfaceRequest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * CameraX Preview 的 SurfaceRequest → OpenGL 旋转/镜像 → MediaCodec input Surface。
 *
 * CameraX 的 Preview 对 MediaCodec 这类 Surface 不会自动旋转像素。本类在独立 GL 线程上
 * 用 SurfaceTexture 的变换矩阵把相机 buffer 转到设备自然方向，再按界面方向（竖屏 0°、
 * 横屏 90°）额外旋转，把不拉伸、方向正确的画面画到一个或多个编码器 Surface。
 *
 * 多输出共用一个相机输入纹理和 EGL context，用于「RTSP 保持竖屏、Telegram RTMP 单独
 * 输出 16:9 黑边画布」这类需要不同画布尺寸/铺放方式的场景。
 */
class CameraGlRenderer(
    private val outputs: List<CameraOutput>,
    /**
     * 矩阵（SurfaceTexture 的 transform）已经把相机 buffer 转到设备自然方向，
     * 这里再按界面方向额外逆时针旋转的角度：竖屏 0°、横屏 90°。
     */
    private val outputRotationDegrees: Int = 0,
    mirrorFront: Boolean = false
) {
    @Volatile
    private var desiredMirror = mirrorFront
    private val thread = HandlerThread("WiseEyeGl").also { it.start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private val eglSurfaces = arrayOfNulls<EGLSurface>(outputs.size)
    private var program = 0
    private var textureId = 0
    private val texMatrix = FloatArray(16)
    private var positionBuffer: FloatBuffer? = null
    private var texCoordBuffer: FloatBuffer? = null
    private var posLoc = -1
    private var texLoc = -1
    private var texMatrixLoc = -1
    private var rotationLoc = -1
    private var mirrorLoc = -1
    private var sourceSizeLoc = -1
    private var outSizeLoc = -1
    private var coverLoc = -1
    private var requestWidth = 0
    private var requestHeight = 0
    private var lastLoggedScales: List<Float>? = null
    private var texLogged = false
    /** SurfaceTexture 变换矩阵解析结果：用于镜像补偿与日志。 */
    private var textureTransform = TextureTransform(0, false)
    /**
     * 相机传感器方向（CameraInfo.sensorRotationDegrees）。矩阵把 buffer 转到自然方向时，
     * 只有 90/270° 才会交换宽高；用这个稳定值而不是逐帧矩阵，避免切换摄像头的过渡帧
     * 短暂给出错误旋转（已实测前置刚 attach 时矩阵会先给 180° 再回到 270°）。
     * -1 表示尚未设置，此时退回用矩阵判断。
     */
    private var sensorRotationDegrees = -1

    private var surfaceTexture: SurfaceTexture? = null
    private var currentRequest: SurfaceRequest? = null
    private var rotationDegrees = 0
    private var mirror = false
    private var released = false
    private var initialized = false

    /** 切换摄像头时复用 renderer：更新前置摄像头是否镜像后再 attach 新 SurfaceRequest。 */
    fun setMirrorFront(front: Boolean) {
        desiredMirror = front
        handler.post { mirror = front }
    }

    /** 相机绑定后设置稳定的传感器方向，用于判断矩阵后画面宽高是否互换。 */
    fun setSensorRotationDegrees(degrees: Int) {
        val normalized = ((degrees % 360) + 360) % 360
        handler.post {
            sensorRotationDegrees = normalized
            lastLoggedScales = null
        }
    }

    init {
        handler.post { initialize() }
    }

    fun attach(request: SurfaceRequest, executor: Executor) {
        handler.post {
            if (released) return@post
            if (!initialized) {
                request.willNotProvideSurface()
                return@post
            }
            currentRequest?.clearTransformationInfoListener()
            try {
                surfaceTexture?.release()
            } catch (_: Exception) {
            }
            surfaceTexture = null

            if (textureId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
                textureId = 0
            }
            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            textureId = tex[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

            requestWidth = request.resolution.width
            requestHeight = request.resolution.height
            val st = SurfaceTexture(textureId)
            st.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            st.setOnFrameAvailableListener({ _ -> handler.post { onFrameAvailable() } }, handler)
            surfaceTexture = st
            currentRequest = request
            rotationDegrees = 0
            mirror = desiredMirror
            texLogged = false
            textureTransform = TextureTransform(0, false)
            lastLoggedScales = null
            Log.i(TAG, "attach request=${requestWidth}x${requestHeight} outputs=${outputDescription(outputs)} mirror=$mirror")

            request.setTransformationInfoListener(executor) { info ->
                handler.post {
                    if (rotationDegrees != info.rotationDegrees) {
                        Log.i(TAG, "transform rotation=${info.rotationDegrees} crop=${info.cropRect}")
                    }
                    rotationDegrees = info.rotationDegrees
                }
            }

            val surface = Surface(st)
            request.provideSurface(surface, executor) {
                try {
                    surface.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun initialize() {
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) throw RuntimeException("eglGetDisplay failed")
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw RuntimeException("eglInitialize failed")

            val configAttrs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGLExt.EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(display, configAttrs, 0, configs, 0, 1, num, 0)
            val config = configs[0] ?: throw RuntimeException("no EGL config")
            val contextAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttrs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) throw RuntimeException("eglCreateContext failed")
            if (outputs.isEmpty()) throw RuntimeException("no GL output")
            for ((index, output) in outputs.withIndex()) {
                val surface = EGL14.eglCreateWindowSurface(
                    display, config, output.surface, intArrayOf(EGL14.EGL_NONE), 0
                )
                if (surface == EGL14.EGL_NO_SURFACE) {
                    throw RuntimeException("eglCreateWindowSurface failed (output $index)")
                }
                eglSurfaces[index] = surface
            }
            val firstSurface = eglSurfaces[0] ?: throw RuntimeException("no EGL surface")
            if (!EGL14.eglMakeCurrent(display, firstSurface, firstSurface, context)) {
                throw RuntimeException("eglMakeCurrent failed")
            }

            program = buildProgram()
            posLoc = GLES20.glGetAttribLocation(program, "aPosition")
            texLoc = GLES20.glGetAttribLocation(program, "aTexCoord")
            texMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")
            rotationLoc = GLES20.glGetUniformLocation(program, "uRotation")
            mirrorLoc = GLES20.glGetUniformLocation(program, "uMirror")
            sourceSizeLoc = GLES20.glGetUniformLocation(program, "uSourceSize")
            outSizeLoc = GLES20.glGetUniformLocation(program, "uOutSize")
            coverLoc = GLES20.glGetUniformLocation(program, "uCover")
            val fpp = 4 * 4
            positionBuffer = ByteBuffer.allocateDirect(4 * 2 * fpp).order(ByteOrder.nativeOrder()).asFloatBuffer()
                .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).also { it.position(0) }
            texCoordBuffer = ByteBuffer.allocateDirect(4 * 2 * fpp).order(ByteOrder.nativeOrder()).asFloatBuffer()
                .put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)).also { it.position(0) }
            initialized = true
            Log.i(TAG, "GL renderer ready (${outputDescription(outputs)})")
        } catch (e: Exception) {
            Log.e(TAG, "GL initialize failed", e)
            cleanup()
            initialized = false
        }
    }

    private fun onFrameAvailable() {
        if (released) return
        val st = surfaceTexture ?: return
        try {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            val analysis = analyzeTextureTransform(texMatrix)
            if (!texLogged || analysis != textureTransform) {
                texLogged = true
                Log.i(TAG, "texMatrix rotation=${analysis.rotation} mirrored=${analysis.mirrored} source=${requestWidth}x${requestHeight} outputs=${outputDescription(outputs)}")
            }
            textureTransform = analysis
            drawFrame(st.timestamp)
        } catch (e: Exception) {
            Log.e(TAG, "draw frame failed", e)
        }
    }

    /**
     * 经 SurfaceTexture 变换矩阵处理后的画面才是设备自然方向的画面。矩阵带 90/270°
     * 旋转时，其宽高与 request.resolution 相比是互换的；几何体必须按这个尺寸建，
     * 否则会把竖屏画面按横屏的宽高比采样，出现严重横向拉伸。
     */
    private fun naturalSize(): Pair<Int, Int> {
        val swap = if (sensorRotationDegrees >= 0) {
            sensorRotationSwapsDimensions(sensorRotationDegrees)
        } else {
            textureTransform.swapsDimensions
        }
        return if (swap) requestHeight to requestWidth else requestWidth to requestHeight
    }

    /** 自然方向画面再按界面方向旋转后的宽高。 */
    private fun visibleSize(): Pair<Int, Int> {
        val (naturalW, naturalH) = naturalSize()
        val rot = ((outputRotationDegrees % 360) + 360) % 360
        val uprightW = if (rot == 90 || rot == 270) naturalH else naturalW
        val uprightH = if (rot == 90 || rot == 270) naturalW else naturalH
        return uprightW to uprightH
    }

    /**
     * 像素坐标系中的统一缩放系数（必须在像素空间而不是 NDC 空间乘到顶点上）：
     * fit=true 取较小的比例，完整显示且留黑边；fit=false 取较大的比例，居中裁满。
     */
    private fun scaleFor(output: CameraOutput, uprightW: Int, uprightH: Int): Float {
        if (requestWidth <= 0 || requestHeight <= 0) return 1f
        val sx = output.width.toFloat() / uprightW
        val sy = output.height.toFloat() / uprightH
        return if (output.fit) minOf(sx, sy) else maxOf(sx, sy)
    }

    private fun drawFrame(timestampNanos: Long) {
        val (uprightW, uprightH) = visibleSize()
        val scales = outputs.map { scaleFor(it, uprightW, uprightH) }
        if (scales != lastLoggedScales) {
            lastLoggedScales = scales
            Log.i(TAG, "scales=${scales.joinToString(",")} source=${requestWidth}x${requestHeight} sensorRot=$sensorRotationDegrees matrixRot=${textureTransform.rotation} extraRot=$outputRotationDegrees outputs=${outputDescription(outputs)}")
        }
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniformMatrix4fv(texMatrixLoc, 1, false, texMatrix, 0)
        val (naturalW, naturalH) = naturalSize()
        // 矩阵已经把 buffer 转到自然方向；这里只按界面方向额外旋转，不能再用
        // rotationDegrees 叠加，否则同一角度会被旋转两次。
        GLES20.glUniform1f(rotationLoc, outputRotationDegrees.toFloat())
        // 前置预览需要镜像，但前置摄像头的变换矩阵本身通常已经包含一次镜像，
        // 相对目标镜像状态再决定 shader 是否翻转，避免镜像被抵消。
        GLES20.glUniform1f(mirrorLoc, if (mirror != textureTransform.mirrored) -1f else 1f)
        GLES20.glUniform2f(sourceSizeLoc, naturalW.toFloat(), naturalH.toFloat())
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, positionBuffer)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)
        for ((index, output) in outputs.withIndex()) {
            val surface = eglSurfaces[index] ?: continue
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
                Log.w(TAG, "eglMakeCurrent failed for output $index: ${EGL14.eglGetError()}")
                continue
            }
            GLES20.glViewport(0, 0, output.width, output.height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUniform2f(outSizeLoc, output.width.toFloat(), output.height.toFloat())
            GLES20.glUniform1f(coverLoc, scales[index])
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            if (timestampNanos > 0) EGLExt.eglPresentationTimeANDROID(display, surface, timestampNanos)
            if (!EGL14.eglSwapBuffers(display, surface)) {
                Log.w(TAG, "eglSwapBuffers failed for output $index: ${EGL14.eglGetError()}")
            }
        }
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(texLoc)
        // updateTexImage 需要 EGL context 处于 current 状态；恢复第一个输出为 current，
        // 下一帧进来时即可直接 updateTexImage。
        eglSurfaces.firstOrNull()?.let {
            EGL14.eglMakeCurrent(display, it, it, context)
        }
    }

    private fun buildProgram(): Int {
        val vs = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform float uRotation;
            uniform float uMirror;
            uniform vec2 uSourceSize;
            uniform vec2 uOutSize;
            uniform float uCover;
            varying vec2 vTexCoord;
            void main() {
                // 在像素坐标（y-up）而不是 NDC 里旋转：NDC 是非等比的，直接转 NDC
                // 在横竖 viewport 下会得到不同的视觉角度/拉伸。
                vec2 q = aPosition.xy * 0.5 * uSourceSize;
                float rad = radians(uRotation);
                float c = cos(rad);
                float s = sin(rad);
                vec2 rq = vec2(q.x * c - q.y * s, q.x * s + q.y * c);
                vec2 p = rq * uCover;
                p.x *= uMirror;
                gl_Position = vec4(p / (uOutSize * 0.5), 0.0, 1.0);
                vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
            }
        """.trimIndent()
        val fs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """.trimIndent()
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            throw RuntimeException("program link failed: ${GLES20.glGetProgramInfoLog(p)}")
        }
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("shader compile failed: ${GLES20.glGetShaderInfoLog(s)}")
        return s
    }

    fun release() {
        released = true
        handler.post { cleanup() }
        thread.quitSafely()
    }

    private fun cleanup() {
        try {
            currentRequest?.clearTransformationInfoListener()
            currentRequest = null
            surfaceTexture?.setOnFrameAvailableListener(null)
            surfaceTexture?.release()
            surfaceTexture = null
            if (program != 0) GLES20.glDeleteProgram(program)
            if (textureId != 0) GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            program = 0
            textureId = 0
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                for ((index, surface) in eglSurfaces.withIndex()) {
                    if (surface != null && surface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(display, surface)
                    }
                    eglSurfaces[index] = null
                }
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                // 不要调用 eglTerminate：EGL_DEFAULT_DISPLAY 是进程级共享资源，
                // 摄像头切换/重启时新 renderer 可能正在同一 display 上初始化。
            }
            context = EGL14.EGL_NO_CONTEXT
            display = EGL14.EGL_NO_DISPLAY
        } catch (e: Exception) {
            Log.w(TAG, "GL cleanup error", e)
        }
    }

    private fun outputDescription(list: List<CameraOutput>): String =
        list.joinToString("+") { "${it.width}x${it.height}${if (it.fit) ":fit" else ""}" }

    companion object {
        private const val TAG = "CameraGlRenderer"
    }
}
