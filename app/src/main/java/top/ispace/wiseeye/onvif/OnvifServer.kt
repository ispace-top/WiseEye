package top.ispace.wiseeye.onvif

import android.content.Context
import android.os.Build
import android.util.Log
import top.ispace.wiseeye.data.ConfigStore
import top.ispace.wiseeye.stream.ZoomController
import top.ispace.wiseeye.util.NetworkUtil
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

/**
 * 轻量 ONVIF HTTP/SOAP 服务端（NVT 设备角色，Profile S 子集）。
 * 实现 Device 服务与 Media 服务的核心取流方法。
 */
class OnvifServer(
    private val port: Int = 8000,
    private val rtspPort: Int = 8554,
    private val width: Int = 1280,
    private val height: Int = 720,
    private val fps: Int = 25,
    private val username: String = "admin",
    private val password: String = "admin123",
    private val context: Context? = null,
    private val mainBitrate: Int = 2_000_000,
    private val subStreamEnabled: Boolean = false,
    private val subRtspPort: Int = rtspPort + 1,
    private val subWidth: Int = 0,
    private val subHeight: Int = 0,
    private val subFps: Int = 15,
    private val subBitrate: Int = 512_000
) {

    private val manufacturer = "ispace"
    private val model = xmlEscape("WiseEye " + Build.MODEL)
    private val firmwareVersion = context?.let {
        try {
            it.packageManager.getPackageInfo(it.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    } ?: "1.0.0"
    private val serialNumber = "SN-" + (context?.let { ConfigStore.deviceUuid(it) } ?: run {
        @Suppress("DEPRECATION")
        val legacySerial: String? = Build.SERIAL
        legacySerial?.takeIf { it.isNotBlank() && it != "unknown" } ?: "UNKNOWN"
    })

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var zoomController: ZoomController? = null

    fun setZoomController(zc: ZoomController) {
        zoomController = zc
    }

    @Volatile
    var running = false
        private set

    fun start() {
        serverSocket = ServerSocket(port)
        running = true
        acceptThread = Thread({
            while (running) {
                try {
                    val socket = serverSocket?.accept() ?: break
                    Thread { handleClient(socket) }.start()
                } catch (e: Exception) {
                    if (!running) break
                }
            }
        }, "OnvifAccept")
        acceptThread?.start()
        Log.i(TAG, "ONVIF server listening on port $port")
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            try { socket.soTimeout = 15000 } catch (_: Exception) {}
            val input = BufferedInputStream(socket.getInputStream())
            val body = readHttpBody(input) ?: return
            val bodyStr = String(body, Charsets.UTF_8)
            // ONVIF 规范把 GetSystemDateAndTime（以及 GetServices 等）归为 PRE_AUTH，
            // 客户端发现设备后通常会先匿名调用它来校时。
            val allowed = isPreAuthAction(bodyStr) || verifyWsSecurity(bodyStr)
            val response = if (allowed) dispatch(bodyStr) else faultResponse("Not authorized")
            val responseBody = response.toByteArray()
            val output = BufferedOutputStream(socket.getOutputStream())
            val head = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/soap+xml; charset=utf-8\r\n" +
                "Content-Length: ${responseBody.size}\r\n" +
                "Connection: close\r\n\r\n"
            output.write(head.toByteArray())
            output.write(responseBody)
            output.flush()
        } catch (e: Exception) {
            Log.e(TAG, "handleClient error", e)
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun readHttpBody(input: BufferedInputStream): ByteArray? {
        val sb = StringBuilder()
        var lastChar = '\u0000'
        while (true) {
            val b = input.read()
            if (b == -1) return null
            val c = b.toChar()
            sb.append(c)
            if (sb.length > MAX_HTTP_HEADER_BYTES) return null
            // 检测空行（\r\n\r\n 或 \n\n）
            if (c == '\n' && (lastChar == '\n' || (sb.length >= 2 && sb[sb.length - 2] == '\r' && sb.length >= 4 && sb.toString().endsWith("\r\n\r\n")))) break
            lastChar = c
        }
        val headers = sb.toString()
        val cl = headers.lineSequence()
            .firstOrNull { it.startsWith("Content-Length", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        if (cl <= 0 || cl > MAX_HTTP_BODY_BYTES) return null
        val body = ByteArray(cl)
        var read = 0
        while (read < cl) {
            val r = input.read(body, read, cl - read)
            if (r == -1) break
            read += r
        }
        return body
    }

    private fun isPreAuthAction(body: String): Boolean =
        body.contains("GetSystemDateAndTime") || body.contains("GetServices")

    private fun dispatch(body: String): String {
        return when {
            body.contains("GetSystemDateAndTime") -> systemDateAndTimeResponse()
            body.contains("GetDeviceInformation") -> deviceInfoResponse()
            body.contains("GetCapabilities") -> capabilitiesResponse()
            body.contains("GetServices") -> servicesResponse()
            body.contains("GetScopes") -> scopesResponse()
            body.contains("GetNetworkInterfaces") -> networkInterfacesResponse()
            body.contains("GetProfiles") -> profilesResponse()
            body.contains("GetStreamUri") -> streamUriResponse(body)
            body.contains("GetSnapshotUri") -> faultResponse("The action requested is not supported")
            body.contains("GetVideoSources") -> videoSourcesResponse()
            body.contains("GetVideoSourceConfigurations") -> videoSourceConfigurationsResponse()
            body.contains("GetVideoSourceConfiguration") -> videoSourceConfigurationResponse()
            body.contains("GetVideoEncoderConfigurationOptions") -> videoEncoderOptionsResponse()
            body.contains("GetVideoEncoderConfigurations") -> videoEncoderConfigurationsResponse()
            body.contains("GetVideoEncoderConfiguration") -> videoEncoderConfigurationResponse(body)
            body.contains("GetAudioSourceConfigurations") -> audioSourceConfigurationsResponse()
            body.contains("GetAudioSourceConfiguration") -> audioSourceConfigurationResponse()
            body.contains("GetAudioEncoderConfigurations") -> audioEncoderConfigurationsResponse()
            body.contains("GetAudioEncoderConfiguration") -> audioEncoderConfigurationResponse()
            body.contains("GetNodes") -> ptzNodesResponse()
            body.contains("GetConfigurations") -> ptzConfigurationsResponse()
            body.contains("GetConfigurationOptions") -> ptzConfigOptionsResponse()
            body.contains("GetStatus") -> ptzStatusResponse()
            body.contains("AbsoluteMove") -> { handleAbsoluteMove(body); ptzMoveResponse("AbsoluteMove") }
            body.contains("RelativeMove") -> { handleRelativeMove(body); ptzMoveResponse("RelativeMove") }
            body.contains("ContinuousMove") -> { handleContinuousMove(body); ptzMoveResponse("ContinuousMove") }
            body.contains("Stop") -> { zoomController?.stopContinuousZoom(); ptzMoveResponse("Stop") }
            else -> faultResponse("The action requested is not supported")
        }
    }

    /** WS-Security UsernameToken 校验（PasswordDigest，兼容 PasswordText） */
    private fun verifyWsSecurity(body: String): Boolean {
        val u = extractTag(body, "Username") ?: return false
        if (u != username) return false
        val pw = extractTag(body, "Password") ?: return false
        if (pw == password) return true // PasswordText 兼容
        val nonceB64 = extractTag(body, "Nonce") ?: return false
        val created = extractTag(body, "Created") ?: return false
        if (!isFreshCreated(created)) return false
        val nonce = base64Decode(nonceB64)
        val hashInput = nonce + created.toByteArray(Charsets.UTF_8) + password.toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-1").digest(hashInput)
        val expected = base64Encode(digest)
        return expected == pw
    }

    // ONVIF auth 用的 Base64 自己实现，避免依赖 Android 测试桩，也便于在 JVM 单测复现。
    private fun base64Decode(input: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in input) {
            val v = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+' -> 62
                '/' -> 63
                '=' -> break
                else -> continue
            }
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    private fun base64Encode(data: ByteArray): String {
        val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder()
        var i = 0
        while (i + 3 <= data.size) {
            val n = ((data[i].toInt() and 0xFF) shl 16) or ((data[i + 1].toInt() and 0xFF) shl 8) or (data[i + 2].toInt() and 0xFF)
            sb.append(table[n shr 18 and 63]).append(table[n shr 12 and 63]).append(table[n shr 6 and 63]).append(table[n and 63])
            i += 3
        }
        val rem = data.size - i
        if (rem == 1) {
            val n = (data[i].toInt() and 0xFF) shl 16
            sb.append(table[n shr 18 and 63]).append(table[n shr 12 and 63]).append("==")
        } else if (rem == 2) {
            val n = ((data[i].toInt() and 0xFF) shl 16) or ((data[i + 1].toInt() and 0xFF) shl 8)
            sb.append(table[n shr 18 and 63]).append(table[n shr 12 and 63]).append(table[n shr 6 and 63]).append('=')
        }
        return sb.toString()
    }

    /**
     * WS-Security Created is an xs:dateTime; do NOT use javax.xml.datatype.DatatypeFactory here:
     * Android has no guarantee of a default DatatypeFactory provider, making newInstance() throw
     * and every PasswordDigest auth fail on device. Parse the common ISO-8601 UTC forms manually.
     * If the value cannot be parsed we accept it (compatibility first; digest already requires
     * knowing the password, and HTTP runs on the LAN).
     */
    private fun isFreshCreated(created: String): Boolean {
        val m = ISO_TIME.matchEntire(created.trim()) ?: return true
        return try {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear() }
            cal.set(
                m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt(),
                m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toInt()
            )
            var ms = cal.timeInMillis
            val frac = m.groupValues[7]
            if (frac.isNotEmpty()) ms += ("0." + frac.take(3).padEnd(3, '0')).toDouble().times(1000).toLong()
            val zone = m.groupValues[8]
            if (zone.isNotEmpty() && zone != "Z") {
                val sign = if (zone[0] == '-') -1 else 1
                val z = zone.substring(1).replace(":", "")
                val offsetMs = (z.substring(0, 2).toLong() * 60 + z.substring(2, 4).toLong()) * 60_000L
                ms -= sign * offsetMs
            }
            kotlin.math.abs(System.currentTimeMillis() - ms) <= CREATED_TOLERANCE_MS
        } catch (_: Exception) {
            false
        }
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    private fun pad2(v: Int): String = v.toString().padStart(2, '0')

    private fun dateTimeXml(cal: Calendar): String =
        "<tt:Time><tt:Hour>${pad2(cal.get(Calendar.HOUR_OF_DAY))}</tt:Hour>" +
            "<tt:Minute>${pad2(cal.get(Calendar.MINUTE))}</tt:Minute>" +
            "<tt:Second>${pad2(cal.get(Calendar.SECOND))}</tt:Second></tt:Time>" +
            "<tt:Date><tt:Year>${cal.get(Calendar.YEAR)}</tt:Year>" +
            "<tt:Month>${cal.get(Calendar.MONTH) + 1}</tt:Month>" +
            "<tt:Day>${cal.get(Calendar.DAY_OF_MONTH)}</tt:Day></tt:Date>"

    private fun utcNow(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    private fun systemDateAndTimeResponse(): String {
        val now = System.currentTimeMillis()
        val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).also { it.timeInMillis = now }
        val local = Calendar.getInstance().also { it.timeInMillis = now }
        val offsetMinutes = TimeZone.getDefault().getOffset(now) / 60000
        val sign = if (offsetMinutes >= 0) "+" else "-"
        val abs = kotlin.math.abs(offsetMinutes)
        val tz = "UTC$sign${pad2(abs / 60)}:${pad2(abs % 60)}"
        val dst = if (TimeZone.getDefault().inDaylightTime(Date(now))) "true" else "false"
        return envelope(
            """<tds:GetSystemDateAndTimeResponse>
<tds:SystemDateAndTime>
<tt:DateTimeType>Manual</tt:DateTimeType>
<tt:DaylightSavings>$dst</tt:DaylightSavings>
<tt:TimeZone><tt:TZ>$tz</tt:TZ></tt:TimeZone>
<tt:UTCDateTime>${dateTimeXml(utc)}</tt:UTCDateTime>
<tt:LocalDateTime>${dateTimeXml(local)}</tt:LocalDateTime>
</tds:SystemDateAndTime>
</tds:GetSystemDateAndTimeResponse>"""
        )
    }

    private fun extractTag(body: String, tag: String): String? {
        for (p in listOf(
            Regex("<[^>]*:$tag[^>]*>([^<]*)</[^>]*:$tag>"),
            Regex("<$tag[^>]*>([^<]*)</$tag>")
        )) {
            val m = p.find(body)
            if (m != null) return m.groupValues[1].trim()
        }
        return null
    }

    // ---- PTZ（仅变焦）----

    private fun ptzNodesResponse(): String = envelope(
        """<tptz:GetNodesResponse>
<tptz:PTZNode token="PTZNodeToken" FixedHomePosition="false">
<tt:Name>ZoomOnly</tt:Name>
<tt:SupportedPTZSpaces>
<tt:AbsoluteZoomPositionSpace><tt:URI>http://www.onvif.org/ver10/tptz/ZoomPositionGenericSpace</tt:URI><tt:XRange><tt:Min>0</tt:Min><tt:Max>1</tt:Max></tt:XRange></tt:AbsoluteZoomPositionSpace>
<tt:RelativeZoomTranslationSpace><tt:URI>http://www.onvif.org/ver10/tptz/ZoomTranslationGenericSpace</tt:URI><tt:XRange><tt:Min>-1</tt:Min><tt:Max>1</tt:Max></tt:XRange></tt:RelativeZoomTranslationSpace>
<tt:ContinuousZoomVelocitySpace><tt:URI>http://www.onvif.org/ver10/tptz/ZoomVelocityGenericSpace</tt:URI><tt:XRange><tt:Min>-1</tt:Min><tt:Max>1</tt:Max></tt:XRange></tt:ContinuousZoomVelocitySpace>
</tt:SupportedPTZSpaces>
<tt:MaximumNumberOfPresets>0</tt:MaximumNumberOfPresets>
<tt:HomeSupported>false</tt:HomeSupported>
</tptz:PTZNode>
</tptz:GetNodesResponse>"""
    )

    private fun ptzConfigurationsResponse(): String = envelope(
        """<tptz:GetConfigurationsResponse>
<tptz:PTZConfiguration token="PTZToken">
<tt:Name>ZoomOnly</tt:Name>
<tt:UseCount>1</tt:UseCount>
<tt:NodeToken>PTZNodeToken</tt:NodeToken>
<tt:DefaultAbsoluteZoomPositionSpace>http://www.onvif.org/ver10/tptz/ZoomPositionGenericSpace</tt:DefaultAbsoluteZoomPositionSpace>
<tt:DefaultContinuousZoomVelocitySpace>http://www.onvif.org/ver10/tptz/ZoomVelocityGenericSpace</tt:DefaultContinuousZoomVelocitySpace>
</tptz:PTZConfiguration>
</tptz:GetConfigurationsResponse>"""
    )

    private fun ptzConfigOptionsResponse(): String = envelope(
        """<tptz:GetConfigurationOptionsResponse>
<tptz:PTZConfigurationOptions>
<tt:Spaces>
<tt:AbsoluteZoomPositionSpace><tt:URI>http://www.onvif.org/ver10/tptz/ZoomPositionGenericSpace</tt:URI><tt:XRange><tt:Min>0</tt:Min><tt:Max>1</tt:Max></tt:XRange></tt:AbsoluteZoomPositionSpace>
<tt:ContinuousZoomVelocitySpace><tt:URI>http://www.onvif.org/ver10/tptz/ZoomVelocityGenericSpace</tt:URI><tt:XRange><tt:Min>-1</tt:Min><tt:Max>1</tt:Max></tt:XRange></tt:ContinuousZoomVelocitySpace>
</tt:Spaces>
<tt:PTZTimeout><tt:Min>PT1S</tt:Min><tt:Max>PT60S</tt:Max></tt:PTZTimeout>
</tptz:PTZConfigurationOptions>
</tptz:GetConfigurationOptionsResponse>"""
    )

    private fun ptzStatusResponse(): String {
        val pos = currentZoomPosition()
        return envelope(
            """<tptz:GetStatusResponse>
<tptz:PTZStatus><tt:Position><tt:Zoom x="$pos"/></tt:Position><tt:UtcTime>${utcNow()}</tt:UtcTime></tptz:PTZStatus>
</tptz:GetStatusResponse>"""
        )
    }

    private fun ptzMoveResponse(method: String): String = envelope("<tptz:${method}Response/>")

    private fun handleAbsoluteMove(body: String) {
        extractZoomValue(body)?.let { setZoomPosition(it) }
    }

    private fun handleRelativeMove(body: String) {
        val t = extractZoomValue(body) ?: return
        val zc = zoomController ?: return
        zc.setZoomRatio(zc.currentZoomRatio + t * (zc.maxZoomRatio - 1.0f))
    }

    private fun handleContinuousMove(body: String) {
        extractZoomValue(body)?.let { zoomController?.startContinuousZoom(it) }
    }

    private fun extractZoomValue(body: String): Float? =
        Regex("<[^>]*:Zoom[^>]*x=\"([^\"]*)\"").find(body)?.groupValues?.get(1)?.toFloatOrNull()

    private fun setZoomPosition(pos: Float) {
        val zc = zoomController ?: return
        val ratio = 1.0f + pos.coerceIn(0f, 1f) * (zc.maxZoomRatio - 1.0f)
        zc.setZoomRatio(ratio)
    }

    private fun currentZoomPosition(): Float {
        val zc = zoomController ?: return 0f
        val max = zc.maxZoomRatio
        if (max <= 1.0f) return 0f
        return ((zc.currentZoomRatio - 1.0f) / (max - 1.0f)).coerceIn(0f, 1f)
    }

    private fun deviceInfoResponse(): String = envelope(
        """<tds:GetDeviceInformationResponse>
<tds:Manufacturer>$manufacturer</tds:Manufacturer>
<tds:Model>$model</tds:Model>
<tds:FirmwareVersion>$firmwareVersion</tds:FirmwareVersion>
<tds:SerialNumber>$serialNumber</tds:SerialNumber>
<tds:HardwareId>$serialNumber</tds:HardwareId>
</tds:GetDeviceInformationResponse>"""
    )

    private fun capabilitiesResponse(): String = envelope(
        """<tds:GetCapabilitiesResponse>
<tds:Capabilities>
<tt:Device><tt:XAddr>${deviceUrl()}</tt:XAddr><tt:Network><tt:IPFilter>false</tt:IPFilter></tt:Network><tt:System><tt:DiscoveryResolve>true</tt:DiscoveryResolve><tt:DiscoveryBye>true</tt:DiscoveryBye><tt:RemoteDiscovery>false</tt:RemoteDiscovery><tt:SystemBackup>false</tt:SystemBackup><tt:SystemLogging>false</tt:SystemLogging><tt:FirmwareUpgrade>false</tt:FirmwareUpgrade><tt:SupportedVersions><tt:Major>2</tt:Major><tt:Minor>6</tt:Minor></tt:SupportedVersions></tt:System></tt:Device>
<tt:Media><tt:XAddr>${mediaUrl()}</tt:XAddr><tt:StreamingCapabilities><tt:RTPMulticast>false</tt:RTPMulticast><tt:RTP_TCP>true</tt:RTP_TCP><tt:RTP_RTSP_TCP>true</tt:RTP_RTSP_TCP></tt:StreamingCapabilities></tt:Media>
<tt:PTZ><tt:XAddr>${ptzUrl()}</tt:XAddr></tt:PTZ>
</tds:Capabilities>
</tds:GetCapabilitiesResponse>"""
    )

    private fun servicesResponse(): String = envelope(
        """<tds:GetServicesResponse>
<tds:Service><tds:Namespace>http://www.onvif.org/ver10/device/wsdl</tds:Namespace><tds:XAddr>${deviceUrl()}</tds:XAddr><tds:Version><tt:Major>2</tt:Major><tt:Minor>6</tt:Minor></tds:Version></tds:Service>
<tds:Service><tds:Namespace>http://www.onvif.org/ver10/media/wsdl</tds:Namespace><tds:XAddr>${mediaUrl()}</tds:XAddr><tds:Version><tt:Major>2</tt:Major><tt:Minor>6</tt:Minor></tds:Version></tds:Service>
<tds:Service><tds:Namespace>http://www.onvif.org/ver20/ptz/wsdl</tds:Namespace><tds:XAddr>${ptzUrl()}</tds:XAddr><tds:Version><tt:Major>2</tt:Major><tt:Minor>6</tt:Minor></tds:Version></tds:Service>
</tds:GetServicesResponse>"""
    )

    private fun scopesResponse(): String = envelope(
        """<tds:GetScopesResponse>
<tds:Scopes><tt:ScopeDef>Fixed</tt:ScopeDef><tt:ScopeItem>onvif://www.onvif.org/type/video_encoder</tt:ScopeItem></tds:Scopes>
<tds:Scopes><tt:ScopeDef>Fixed</tt:ScopeDef><tt:ScopeItem>onvif://www.onvif.org/Profile/Streaming</tt:ScopeItem></tds:Scopes>
<tds:Scopes><tt:ScopeDef>Fixed</tt:ScopeDef><tt:ScopeItem>onvif://www.onvif.org/name/$manufacturer</tt:ScopeItem></tds:Scopes>
</tds:GetScopesResponse>"""
    )

    private fun networkInterfacesResponse(): String = envelope(
        """<tds:GetNetworkInterfacesResponse>
<tds:NetworkInterfaces token="eth0">
<tt:Enabled>true</tt:Enabled>
<tt:Info><tt:Name>eth0</tt:Name><tt:HwAddress>00:00:00:00:00:00</tt:HwAddress></tt:Info>
</tds:NetworkInterfaces>
</tds:GetNetworkInterfacesResponse>"""
    )

    private fun profilesResponse(): String {
        val mainProfile = """<trt:Profiles token="MainProfile" fixed="true">
<tt:Name>MainProfile</tt:Name>
<tt:VideoSourceConfiguration token="VideoSourceToken"><tt:Name>VideoSourceConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>VideoSourceToken</tt:SourceToken><tt:Bounds x="0" y="0" width="$width" height="$height"/></tt:VideoSourceConfiguration>
<tt:AudioSourceConfiguration token="AudioSourceToken"><tt:Name>AudioSourceConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>AudioSourceToken</tt:SourceToken></tt:AudioSourceConfiguration>
${videoEncoderConfigurationXml("VideoEncoderToken", "VideoEncoderConfig", width, height, fps, mainBitrate)}
${audioEncoderConfigurationXml("AudioEncoderToken")}
</trt:Profiles>"""
        val subProfile = if (subStreamEnabled && subWidth > 0 && subHeight > 0) {
            """
<trt:Profiles token="$SUB_PROFILE_TOKEN" fixed="true">
<tt:Name>SubProfile</tt:Name>
<tt:VideoSourceConfiguration token="VideoSourceToken"><tt:Name>VideoSourceConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>VideoSourceToken</tt:SourceToken><tt:Bounds x="0" y="0" width="$width" height="$height"/></tt:VideoSourceConfiguration>
<tt:AudioSourceConfiguration token="AudioSourceToken"><tt:Name>AudioSourceConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>AudioSourceToken</tt:SourceToken></tt:AudioSourceConfiguration>
${videoEncoderConfigurationXml(SUB_VIDEO_ENCODER_TOKEN, "SubVideoEncoderConfig", subWidth, subHeight, subFps, subBitrate)}
${audioEncoderConfigurationXml("AudioEncoderToken")}
</trt:Profiles>"""
        } else {
            ""
        }
        return envelope(
            """<trt:GetProfilesResponse>
$mainProfile$subProfile
</trt:GetProfilesResponse>"""
        )
    }

    private fun videoEncoderConfigurationXml(token: String, name: String, w: Int, h: Int, rate: Int, bitrate: Int): String =
        """<tt:VideoEncoderConfiguration token="$token"><tt:Name>$name</tt:Name><tt:UseCount>1</tt:UseCount>${videoEncoderFields(w, h, rate, bitrate)}</tt:VideoEncoderConfiguration>"""

    private fun videoEncoderFields(w: Int, h: Int, rate: Int, bitrate: Int): String =
        """<tt:Encoding>H264</tt:Encoding><tt:Resolution><tt:Width>$w</tt:Width><tt:Height>$h</tt:Height></tt:Resolution><tt:Quality>4</tt:Quality><tt:RateControl><tt:FrameRateLimit>$rate</tt:FrameRateLimit><tt:EncodingInterval>1</tt:EncodingInterval><tt:BitrateLimit>$bitrate</tt:BitrateLimit></tt:RateControl><tt:Multicast><tt:Address><tt:Type>IPv4</tt:Type><tt:IPv4Address>0.0.0.0</tt:IPv4Address></tt:Address><tt:Port>0</tt:Port><tt:TTL>0</tt:TTL><tt:AutoStart>false</tt:AutoStart></tt:Multicast><tt:SessionTimeout>PT0S</tt:SessionTimeout>"""

    private fun audioEncoderConfigurationXml(token: String): String =
        """<tt:AudioEncoderConfiguration token="$token"><tt:Name>AudioEncoderConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:Encoding>AAC</tt:Encoding><tt:Bitrate>64000</tt:Bitrate><tt:SampleRate>16000</tt:SampleRate><tt:Multicast><tt:Address><tt:Type>IPv4</tt:Type><tt:IPv4Address>0.0.0.0</tt:IPv4Address></tt:Address><tt:Port>0</tt:Port><tt:TTL>0</tt:TTL><tt:AutoStart>false</tt:AutoStart></tt:Multicast><tt:SessionTimeout>PT0S</tt:SessionTimeout></tt:AudioEncoderConfiguration>"""

    private fun streamUriResponse(body: String): String {
        val token = extractTag(body, "ProfileToken")
        if (token == SUB_PROFILE_TOKEN && !subStreamEnabled) return faultResponse("Profile not found")
        val uri = if (token == SUB_PROFILE_TOKEN) subRtspUrl() else rtspUrl()
        return envelope(
            """<trt:GetStreamUriResponse>
<trt:MediaUri><tt:Uri>$uri</tt:Uri><tt:InvalidAfterConnect>false</tt:InvalidAfterConnect><tt:InvalidAfterReboot>false</tt:InvalidAfterReboot><tt:Timeout>PT0S</tt:Timeout></trt:MediaUri>
</trt:GetStreamUriResponse>"""
        )
    }

    private fun snapshotUriResponse(): String = envelope(
        """<trt:GetSnapshotUriResponse>
<trt:MediaUri><tt:Uri>${httpBase()}/snapshot.jpg</tt:Uri><tt:InvalidAfterConnect>false</tt:InvalidAfterConnect><tt:InvalidAfterReboot>false</tt:InvalidAfterReboot><tt:Timeout>PT0S</tt:Timeout></trt:MediaUri>
</trt:GetSnapshotUriResponse>"""
    )

    private fun videoSourcesResponse(): String = envelope(
        """<trt:GetVideoSourcesResponse>
<trt:VideoSources token="VideoSourceToken"><tt:Framerate>$fps</tt:Framerate><tt:Resolution><tt:Width>$width</tt:Width><tt:Height>$height</tt:Height></tt:Resolution></trt:VideoSources>
</trt:GetVideoSourcesResponse>"""
    )

    private fun videoEncoderOptionsResponse(): String = envelope(
        """<trt:GetVideoEncoderConfigurationOptionsResponse>
<trt:Options>
<tt:QualityRange><tt:Min>1</tt:Min><tt:Max>5</tt:Max></tt:QualityRange>
<tt:H264>
<tt:ResolutionsAvailable><tt:Width>$width</tt:Width><tt:Height>$height</tt:Height></tt:ResolutionsAvailable>
${if (subStreamEnabled && subWidth > 0 && subHeight > 0) "<tt:ResolutionsAvailable><tt:Width>$subWidth</tt:Width><tt:Height>$subHeight</tt:Height></tt:ResolutionsAvailable>" else ""}
<tt:GovLengthRange><tt:Min>10</tt:Min><tt:Max>60</tt:Max></tt:GovLengthRange>
<tt:FrameRateRange><tt:Min>15</tt:Min><tt:Max>30</tt:Max></tt:FrameRateRange>
<tt:EncodingIntervalRange><tt:Min>1</tt:Min><tt:Max>1</tt:Max></tt:EncodingIntervalRange>
<tt:H264ProfilesSupported>Baseline</tt:H264ProfilesSupported>
<tt:H264ProfilesSupported>Main</tt:H264ProfilesSupported>
<tt:H264ProfilesSupported>High</tt:H264ProfilesSupported>
</tt:H264>
</trt:Options>
</trt:GetVideoEncoderConfigurationOptionsResponse>"""
    )

    private fun videoSourceConfigurationResponse(): String = envelope(
        """<trt:GetVideoSourceConfigurationResponse>
<trt:Configuration token="VideoSourceToken"><tt:Name>VideoSourceConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>VideoSourceToken</tt:SourceToken><tt:Bounds x="0" y="0" width="$width" height="$height"/></trt:Configuration>
</trt:GetVideoSourceConfigurationResponse>"""
    )

    private fun videoSourceConfigurationsResponse(): String = envelope(
        """<trt:GetVideoSourceConfigurationsResponse>
<trt:Configurations token="VideoSourceToken"><tt:Name>VideoSourceConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>VideoSourceToken</tt:SourceToken><tt:Bounds x="0" y="0" width="$width" height="$height"/></trt:Configurations>
</trt:GetVideoSourceConfigurationsResponse>"""
    )

    private fun videoEncoderConfigurationResponse(body: String): String {
        val isSub = subStreamEnabled && extractTag(body, "ConfigurationToken") == SUB_VIDEO_ENCODER_TOKEN
        val token = if (isSub) SUB_VIDEO_ENCODER_TOKEN else "VideoEncoderToken"
        val name = if (isSub) "SubVideoEncoderConfig" else "VideoEncoderConfig"
        val w = if (isSub) subWidth else width
        val h = if (isSub) subHeight else height
        val rate = if (isSub) subFps else fps
        val bitrate = if (isSub) subBitrate else mainBitrate
        return envelope(
            """<trt:GetVideoEncoderConfigurationResponse>
<trt:Configuration token="$token"><tt:Name>$name</tt:Name><tt:UseCount>1</tt:UseCount>${videoEncoderFields(w, h, rate, bitrate)}</trt:Configuration>
</trt:GetVideoEncoderConfigurationResponse>"""
        )
    }

    private fun videoEncoderConfigurationsResponse(): String {
        val main = """<trt:Configurations token="VideoEncoderToken"><tt:Name>VideoEncoderConfig</tt:Name><tt:UseCount>1</tt:UseCount>${videoEncoderFields(width, height, fps, mainBitrate)}</trt:Configurations>"""
        val sub = if (subStreamEnabled && subWidth > 0 && subHeight > 0) {
            """<trt:Configurations token="$SUB_VIDEO_ENCODER_TOKEN"><tt:Name>SubVideoEncoderConfig</tt:Name><tt:UseCount>1</tt:UseCount>${videoEncoderFields(subWidth, subHeight, subFps, subBitrate)}</trt:Configurations>"""
        } else {
            ""
        }
        return envelope(
            """<trt:GetVideoEncoderConfigurationsResponse>
$main$sub
</trt:GetVideoEncoderConfigurationsResponse>"""
        )
    }

    private fun audioSourceConfigurationResponse(): String = envelope(
        """<trt:GetAudioSourceConfigurationResponse>
<trt:Configuration token="AudioSourceToken"><tt:Name>AudioSourceConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>AudioSourceToken</tt:SourceToken></trt:Configuration>
</trt:GetAudioSourceConfigurationResponse>"""
    )

    private fun audioSourceConfigurationsResponse(): String = envelope(
        """<trt:GetAudioSourceConfigurationsResponse>
<trt:Configurations token="AudioSourceToken"><tt:Name>AudioSourceConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:SourceToken>AudioSourceToken</tt:SourceToken></trt:Configurations>
</trt:GetAudioSourceConfigurationsResponse>"""
    )

    private fun audioEncoderConfigurationResponse(): String = envelope(
        """<trt:GetAudioEncoderConfigurationResponse>
<trt:Configuration token="AudioEncoderToken"><tt:Name>AudioEncoderConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:Encoding>AAC</tt:Encoding><tt:Bitrate>64000</tt:Bitrate><tt:SampleRate>16000</tt:SampleRate><tt:Multicast><tt:Address><tt:Type>IPv4</tt:Type><tt:IPv4Address>0.0.0.0</tt:IPv4Address></tt:Address><tt:Port>0</tt:Port><tt:TTL>0</tt:TTL><tt:AutoStart>false</tt:AutoStart></tt:Multicast><tt:SessionTimeout>PT0S</tt:SessionTimeout></trt:Configuration>
</trt:GetAudioEncoderConfigurationResponse>"""
    )

    private fun audioEncoderConfigurationsResponse(): String = envelope(
        """<trt:GetAudioEncoderConfigurationsResponse>
<trt:Configurations token="AudioEncoderToken"><tt:Name>AudioEncoderConfig</tt:Name><tt:UseCount>1</tt:UseCount><tt:Encoding>AAC</tt:Encoding><tt:Bitrate>64000</tt:Bitrate><tt:SampleRate>16000</tt:SampleRate><tt:Multicast><tt:Address><tt:Type>IPv4</tt:Type><tt:IPv4Address>0.0.0.0</tt:IPv4Address></tt:Address><tt:Port>0</tt:Port><tt:TTL>0</tt:TTL><tt:AutoStart>false</tt:AutoStart></tt:Multicast><tt:SessionTimeout>PT0S</tt:SessionTimeout></trt:Configurations>
</trt:GetAudioEncoderConfigurationsResponse>"""
    )

    private fun faultResponse(reason: String): String = envelope(
        """<env:Fault><env:Code><env:Value>env:Sender</env:Value></env:Code><env:Reason><env:Text xml:lang="en">$reason</env:Text></env:Reason></env:Fault>"""
    )

    private fun envelope(bodyXml: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl" xmlns:trt="http://www.onvif.org/ver10/media/wsdl" xmlns:tt="http://www.onvif.org/ver10/schema" xmlns:tptz="http://www.onvif.org/ver20/ptz/wsdl">
<env:Body>
$bodyXml
</env:Body>
</env:Envelope>"""

    private fun ip(): String = NetworkUtil.getLocalIpv4Address(context) ?: "0.0.0.0"
    private fun httpBase(): String = "http://${ip()}:$port"
    private fun deviceUrl(): String = "${httpBase()}/onvif/device_service"
    private fun mediaUrl(): String = "${httpBase()}/onvif/media_service"
    private fun ptzUrl(): String = "${httpBase()}/onvif/ptz_service"
    private fun rtspUrl(): String = "rtsp://${ip()}:$rtspPort/live"
    private fun subRtspUrl(): String = "rtsp://${ip()}:$subRtspPort/live_sub"

    companion object {
        private const val TAG = "OnvifServer"
        private const val MAX_HTTP_HEADER_BYTES = 64 * 1024
        private const val MAX_HTTP_BODY_BYTES = 1024 * 1024
        private const val CREATED_TOLERANCE_MS = 10 * 60 * 1000L
        private const val SUB_PROFILE_TOKEN = "SubProfile"
        private const val SUB_VIDEO_ENCODER_TOKEN = "SubVideoEncoderToken"
        private val ISO_TIME = Regex("""^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,9}))?(Z|[+-]\d{2}:?\d{2})?$""")
    }
}
