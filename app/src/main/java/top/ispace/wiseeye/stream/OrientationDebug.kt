package top.ispace.wiseeye.stream

/** 临时诊断：把解码方向相关参数附到 ONVIF HardwareId，便于远程读取（修好方向后删除）。 */
object OrientationDebug {
    @Volatile var camera: String = "pending"
    @Volatile var transform: String = "pending"
}
