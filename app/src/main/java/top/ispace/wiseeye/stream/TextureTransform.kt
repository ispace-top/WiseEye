package top.ispace.wiseeye.stream

import kotlin.math.roundToInt

/**
 * SurfaceTexture 变换矩阵中与几何摆放有关的信息。
 *
 * @param rotation 变换矩阵的旋转方向（0/90/180/270，按 CameraX 官方 OpenGL 示例的
 *   “画面上方向”向量求得）。矩阵后画面的宽高是否互换由它决定。
 * @param mirrored 相对 SurfaceTexture 默认矩阵是否额外带一次水平镜像；前置摄像头通常为 true。
 */
internal data class TextureTransform(val rotation: Int, val mirrored: Boolean) {
    /** 矩阵带 90°/270° 旋转时，画面尺寸相对相机 buffer 的宽高互换。 */
    val swapsDimensions: Boolean get() = rotation == 90 || rotation == 270
}

/**
 * 解析 `SurfaceTexture.getTransformMatrix()` 的线性部分。
 *
 * 矩阵同时包含 buffer 缩放、裁剪、旋转以及默认的上下翻转。旋转判定沿用 CameraX
 * core test app 官方 OpenGLRenderer 的方法：把“上方向”向量 (0,-1) 经矩阵变换后归一化，
 * 看它落在哪个轴上；镜像则相对默认矩阵（s'=s, t'=1-t，线性部分行列式为负）判断，
 * 多出一次镜像时行列式为正。
 */
internal fun analyzeTextureTransform(m: FloatArray): TextureTransform {
    // 忽略平移项：取上方向向量 (0,-1,0,0) 经矩阵变换后的方向。
    val s = (-m[4]).roundToInt()
    val t = (-m[5]).roundToInt()
    val rotation = when {
        s == 0 && t == 1 -> 0
        s == 1 && t == 0 -> 90
        s == 0 && t == -1 -> 180
        s == -1 && t == 0 -> 270
        else -> 0
    }
    val det = m[0] * m[5] - m[1] * m[4]
    return TextureTransform(rotation, det > 0f)
}


/** 传感器方向为 90°/270° 时，矩阵转到自然方向后的画面宽高与相机 buffer 互换。 */
internal fun sensorRotationSwapsDimensions(sensorRotationDegrees: Int): Boolean {
    val normalized = ((sensorRotationDegrees % 360) + 360) % 360
    return normalized == 90 || normalized == 270
}
