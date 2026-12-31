package top.ispace.wiseeye.data

import android.content.Context
import java.util.UUID

/**
 * 轻量配置存储（SharedPreferences）。
 */
object ConfigStore {

    private const val PREFS = "ipcam_prefs"

    private const val KEY_AUTO_START = "auto_start"
    private const val KEY_WIDTH = "width"
    private const val KEY_HEIGHT = "height"
    private const val KEY_FPS = "fps"
    private const val KEY_BITRATE = "bitrate"
    private const val KEY_RTSP_PORT = "rtsp_port"
    private const val KEY_USERNAME = "username"
    private const val KEY_PASSWORD = "password"
    private const val KEY_RTMP_URL = "rtmp_url"
    private const val KEY_ROTATION = "rotation"
    private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
    private const val KEY_PUSH_MODE = "push_mode"
    private const val KEY_DEVICE_UUID = "device_uuid"
    private const val KEY_PRIVACY_CONSENT_VERSION = "privacy_consent_version"
    private const val KEY_SUB_STREAM_ENABLED = "sub_stream_enabled"
    private const val KEY_RECORDING_ENABLED = "recording_enabled"
    private const val KEY_RECORDING_MAX_DAYS = "recording_max_days"
    private const val KEY_RECORDING_MAX_MB = "recording_max_mb"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isAutoStart(context: Context) = prefs(context).getBoolean(KEY_AUTO_START, false)
    fun setAutoStart(context: Context, v: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO_START, v).apply()

    fun width(context: Context) = prefs(context).getInt(KEY_WIDTH, 1280)
    fun height(context: Context) = prefs(context).getInt(KEY_HEIGHT, 720)
    fun setResolution(context: Context, w: Int, h: Int) =
        prefs(context).edit().putInt(KEY_WIDTH, w).putInt(KEY_HEIGHT, h).apply()

    fun fps(context: Context) = prefs(context).getInt(KEY_FPS, 25)
    fun setFps(context: Context, v: Int) = prefs(context).edit().putInt(KEY_FPS, v).apply()

    fun bitrate(context: Context) = prefs(context).getInt(KEY_BITRATE, 2_000_000)
    fun setBitrate(context: Context, v: Int) = prefs(context).edit().putInt(KEY_BITRATE, v).apply()

    fun rtspPort(context: Context) = prefs(context).getInt(KEY_RTSP_PORT, 8554)
    fun setRtspPort(context: Context, v: Int) = prefs(context).edit().putInt(KEY_RTSP_PORT, v).apply()
    fun subRtspPort(context: Context) = top.ispace.wiseeye.util.subRtspPort(rtspPort(context))

    fun username(context: Context) = prefs(context).getString(KEY_USERNAME, "admin") ?: "admin"
    fun password(context: Context) = prefs(context).getString(KEY_PASSWORD, "admin123") ?: "admin123"
    fun setCredentials(context: Context, u: String, p: String) =
        prefs(context).edit().putString(KEY_USERNAME, u).putString(KEY_PASSWORD, p).apply()

    fun rtmpUrl(context: Context) = prefs(context).getString(KEY_RTMP_URL, "") ?: ""
    fun setRtmpUrl(context: Context, v: String) = prefs(context).edit().putString(KEY_RTMP_URL, v).apply()

    /** 每个安装唯一的 UUID，用于 WS-Discovery 的 EndpointReference 与 ONVIF 序列号。 */
    fun deviceUuid(context: Context): String {
        val prefs = prefs(context)
        prefs.getString(KEY_DEVICE_UUID, null)?.let { return it }
        val uuid = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_UUID, uuid).apply()
        return uuid
    }

    /** 推流方式：仅 RTSP / 仅 RTMP / RTSP + RTMP。 */
    const val MODE_RTSP = 0
    const val MODE_RTMP = 1
    const val MODE_BOTH = 2

    /**
     * 未显式保存过时：原来只有填了 RTMP 地址才会推 RTMP，所以有 RTMP URL 就推导为双路，
     * 否则为仅 RTSP，保持旧版行为。
     */
    fun pushMode(context: Context): Int {
        val p = prefs(context)
        if (p.contains(KEY_PUSH_MODE)) return p.getInt(KEY_PUSH_MODE, MODE_RTSP)
        return if (rtmpUrl(context).isNotBlank()) MODE_BOTH else MODE_RTSP
    }
    fun setPushMode(context: Context, mode: Int) = prefs(context).edit().putInt(KEY_PUSH_MODE, mode).apply()

    fun usesRtsp(mode: Int) = mode != MODE_RTMP
    fun usesRtmp(mode: Int) = mode != MODE_RTSP

    /**
     * RTSP 子码流（低清第二路，给网页/多画面预览）。默认开启；
     * 仅在使用 RTSP（仅 RTSP 或 RTSP + RTMP）时生效。
     */
    fun subStreamEnabled(context: Context) = prefs(context).getBoolean(KEY_SUB_STREAM_ENABLED, true)
    fun setSubStreamEnabled(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_SUB_STREAM_ENABLED, v).apply()

    /** 本地循环录像：默认关闭，开启后随推流一起录制主码流。 */
    fun recordingEnabled(context: Context) = prefs(context).getBoolean(KEY_RECORDING_ENABLED, false)
    fun setRecordingEnabled(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean(KEY_RECORDING_ENABLED, v).apply()

    /** 录像最多保留天数；与存储上限同时生效，超过任一条件删除最旧文件。 */
    fun recordingMaxDays(context: Context) =
        prefs(context).getInt(KEY_RECORDING_MAX_DAYS, 7).coerceAtLeast(1)
    fun setRecordingMaxDays(context: Context, v: Int) =
        prefs(context).edit().putInt(KEY_RECORDING_MAX_DAYS, v.coerceAtLeast(1)).apply()

    /** 录像占用空间上限（MB）。 */
    fun recordingMaxMb(context: Context) =
        prefs(context).getInt(KEY_RECORDING_MAX_MB, 4096).coerceAtLeast(1)
    fun setRecordingMaxMb(context: Context, v: Int) =
        prefs(context).edit().putInt(KEY_RECORDING_MAX_MB, v.coerceAtLeast(1)).apply()

    /** 推流时保持屏幕常亮（默认开），避免自动锁屏后部分机型停流；按电源键手动锁屏不受影响。 */
    fun keepScreenOn(context: Context) = prefs(context).getBoolean(KEY_KEEP_SCREEN_ON, true)
    fun setKeepScreenOn(context: Context, v: Boolean) = prefs(context).edit().putBoolean(KEY_KEEP_SCREEN_ON, v).apply()

    /** 输出方向旋转角度：0=横屏，90=竖屏 */
    fun rotation(context: Context) = prefs(context).getInt(KEY_ROTATION, 0)
    fun setRotation(context: Context, v: Int) = prefs(context).edit().putInt(KEY_ROTATION, v).apply()

    /**
     * 隐私政策版本。政策有实质变化时递增，已同意的用户会重新看到首启同意页。
     * 新安装默认 0，必须同意后才能开始推流。
     */
    const val CURRENT_PRIVACY_VERSION = 1

    fun privacyConsentVersion(context: Context): Int =
        prefs(context).getInt(KEY_PRIVACY_CONSENT_VERSION, 0)

    fun isPrivacyAccepted(context: Context): Boolean =
        privacyConsentVersion(context) >= CURRENT_PRIVACY_VERSION

    fun acceptPrivacyPolicy(context: Context) =
        prefs(context).edit().putInt(KEY_PRIVACY_CONSENT_VERSION, CURRENT_PRIVACY_VERSION).apply()
}
