package top.ispace.wiseeye

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.ispace.wiseeye.onvif.OnvifServer
import java.util.Base64

/**
 * Regression tests for the structural errors that can make ONVIF NVRs (e.g. EasyNVR)
 * show a device online but 0 channels: schema order and required configuration fields.
 */
class OnvifSchemaShapeTest {

    private fun resp(server: OnvifServer, name: String): String {
        val m = server.javaClass.getDeclaredMethod(name)
        m.isAccessible = true
        return m.invoke(server) as String
    }

    private fun call(server: OnvifServer, name: String, vararg args: Any?): Any? {
        val types = args.map { it!!::class.javaPrimitiveType ?: it.javaClass }.toTypedArray()
        val m = server.javaClass.getDeclaredMethod(name, *types)
        m.isAccessible = true
        return m.invoke(server, *args)
    }

    @Test
    fun getProfilesFollowsOnvifProfileSequenceAndRequiredFields() {
        val server = OnvifServer(rtspPort = 8554, width = 1280, height = 720, fps = 25)
        val xml = resp(server, "profilesResponse")
        val videoSource = xml.indexOf("<tt:VideoSourceConfiguration")
        val audioSource = xml.indexOf("<tt:AudioSourceConfiguration")
        val videoEncoder = xml.indexOf("<tt:VideoEncoderConfiguration")
        val audioEncoder = xml.indexOf("<tt:AudioEncoderConfiguration")
        assertTrue(videoSource > 0 && audioSource > videoSource && videoEncoder > audioSource && audioEncoder > videoEncoder)
        // VideoEncoderConfiguration / AudioEncoderConfiguration require Multicast + SessionTimeout.
        assertTrue(xml.split("<tt:Multicast>").size - 1 >= 2)
        assertTrue(xml.split("<tt:SessionTimeout>").size - 1 >= 2)
    }

    @Test
    fun encoderOptionsFollowOnvifH264OptionsSequence() {
        val server = OnvifServer(rtspPort = 8554, width = 1280, height = 720, fps = 25)
        val xml = resp(server, "videoEncoderOptionsResponse")
        val resolutions = xml.indexOf("<tt:ResolutionsAvailable>")
        val gov = xml.indexOf("<tt:GovLengthRange>")
        val fps = xml.indexOf("<tt:FrameRateRange>")
        val interval = xml.indexOf("<tt:EncodingIntervalRange>")
        val profiles = xml.indexOf("<tt:H264ProfilesSupported>")
        assertTrue(resolutions in 0 until gov && gov < fps && fps < interval && interval < profiles)
        // BitrateRange belongs to H264Options2 (inside Extension), not to H264Options directly.
        assertFalse(xml.contains("<tt:H264>\n<tt:ResolutionsAvailable>") && xml.indexOf("<tt:BitrateRange>") in (resolutions..profiles))
    }

    @Test
    fun capabilitiesSystemBlockHasAllRequiredFields() {
        val server = OnvifServer(rtspPort = 8554, width = 1280, height = 720, fps = 25)
        val xml = resp(server, "capabilitiesResponse")
        for (tag in listOf("DiscoveryResolve", "DiscoveryBye", "RemoteDiscovery", "SystemBackup", "SystemLogging", "FirmwareUpgrade", "SupportedVersions")) {
            assertTrue("missing tt:$tag", xml.contains("<tt:$tag>"))
        }
    }

    @Test
    fun systemDateAndTimeIsPreAuthAndImplemented() {
        val server = OnvifServer(rtspPort = 8554, width = 1280, height = 720, fps = 25)
        assertTrue(call(server, "isPreAuthAction", "<tds:GetSystemDateAndTime/>") == true)
        assertTrue(call(server, "isPreAuthAction", "<trt:GetProfiles/>") == false)
        val xml = call(server, "dispatch", "<tds:GetSystemDateAndTime/>") as String
        assertTrue(xml.contains("GetSystemDateAndTimeResponse"))
        assertTrue(xml.contains("<tt:UTCDateTime>"))
        assertTrue(xml.contains("<tt:LocalDateTime>"))
    }

    @Test
    fun scopesAndPtzResponsesHaveRequiredSchemaFields() {
        val server = OnvifServer(rtspPort = 8554, width = 1280, height = 720, fps = 25)
        val scopes = resp(server, "scopesResponse")
        // Scopes is a repeating tt:Scope element (one wrapper each), not a list container.
        assertTrue(scopes.split("<tds:Scopes>").size - 1 == 3)
        assertTrue(scopes.split("<tt:ScopeDef>").size - 1 == 3)
        assertTrue(resp(server, "ptzNodesResponse").contains("<tt:MaximumNumberOfPresets>"))
        assertTrue(resp(server, "ptzNodesResponse").contains("<tt:HomeSupported>"))
        assertTrue(resp(server, "ptzConfigurationsResponse").contains("<tt:UseCount>"))
        assertTrue(resp(server, "ptzConfigOptionsResponse").contains("<tt:PTZTimeout>"))
        assertTrue(resp(server, "ptzStatusResponse").contains("<tt:UtcTime>"))
    }


    @Test
    fun createdTimestampIsParsedWithoutAndroidDatatypeFactory() {
        val server = OnvifServer(rtspPort = 8554, width = 1280, height = 720, fps = 25)
        val now = System.currentTimeMillis()
        val utc = java.time.Instant.ofEpochMilli(now).toString()
        assertTrue(call(server, "isFreshCreated", utc) == true)
        val older = java.time.Instant.ofEpochMilli(now - 60 * 60 * 1000).toString()
        assertTrue(call(server, "isFreshCreated", older) == false)
        // +08:00 local form of "now" must be accepted as the same instant.
        val offset = java.time.OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), java.time.ZoneOffset.ofHours(8)).toString()
        assertTrue(call(server, "isFreshCreated", offset) == true)
        // Unparseable timestamps must not break compat.
        assertTrue(call(server, "isFreshCreated", "not-a-date") == true)
    }

    @Test
    fun passwordDigestAuthenticationWorks() {
        val server = OnvifServer(rtspPort = 8554, width = 1280, height = 720, fps = 25)
        val created = java.time.Instant.now().toString()
        val nonce = ByteArray(16) { (it * 7 + 3).toByte() }
        val nonceB64 = Base64.getEncoder().encodeToString(nonce)
        val digest = Base64.getEncoder().encodeToString(
            java.security.MessageDigest.getInstance("SHA-1")
                .digest(nonce + created.toByteArray() + "admin123".toByteArray())
        )
        val body = """<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope">
<s:Header><wsse:Security xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd" xmlns:wsu="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd">
<wsse:UsernameToken><wsse:Username>admin</wsse:Username><wsse:Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">$digest</wsse:Password><wsse:Nonce>$nonceB64</wsse:Nonce><wsu:Created>$created</wsu:Created></wsse:UsernameToken>
</wsse:Security></s:Header><s:Body><tds:GetDeviceInformation xmlns:tds="http://www.onvif.org/ver10/device/wsdl"/></s:Body></s:Envelope>"""
        assertTrue(call(server, "verifyWsSecurity", body) == true)
        val wrong = body.replace("PasswordDigest", "PasswordDigest").replace(digest, digest.reversed())
        assertTrue(call(server, "verifyWsSecurity", wrong) == false)
    }

    @Test
    fun subStreamAddsSubProfileWithItsOwnEncoderAndStreamUri() {
        val server = OnvifServer(
            rtspPort = 8554, width = 1920, height = 1080, fps = 25,
            mainBitrate = 2_000_000,
            subStreamEnabled = true, subRtspPort = 8555,
            subWidth = 640, subHeight = 360, subFps = 15, subBitrate = 512_000
        )
        val profiles = resp(server, "profilesResponse")
        assertTrue(profiles.contains("token=\"MainProfile\""))
        assertTrue(profiles.contains("token=\"SubProfile\""))
        assertTrue(profiles.contains("<tt:Width>640</tt:Width><tt:Height>360</tt:Height>"))
        assertTrue(profiles.contains("<tt:FrameRateLimit>15</tt:FrameRateLimit>"))
        assertTrue(profiles.contains("<tt:BitrateLimit>512000</tt:BitrateLimit>"))
        assertTrue(profiles.contains("<tt:BitrateLimit>2000000</tt:BitrateLimit>"))
        // 两个 profile 都保持 ONVIF 规定的元素顺序。
        val subIndex = profiles.indexOf("token=\"SubProfile\"")
        assertTrue(subIndex > 0)
        val subPart = profiles.substring(subIndex)
        assertTrue(subPart.indexOf("<tt:Name>") < subPart.indexOf("<tt:VideoSourceConfiguration"))
        assertTrue(subPart.indexOf("<tt:AudioSourceConfiguration") < subPart.indexOf("<tt:VideoEncoderConfiguration"))
        assertTrue(subPart.indexOf("<tt:VideoEncoderConfiguration") < subPart.indexOf("<tt:AudioEncoderConfiguration"))

        val subUri = call(
            server, "dispatch",
            "<trt:GetStreamUri><trt:ProfileToken>SubProfile</trt:ProfileToken></trt:GetStreamUri>"
        ) as String
        assertTrue(subUri.contains(":8555/live_sub"))
        val mainUri = call(
            server, "dispatch",
            "<trt:GetStreamUri><trt:ProfileToken>MainProfile</trt:ProfileToken></trt:GetStreamUri>"
        ) as String
        assertTrue(mainUri.contains(":8554/live<"))

        val configs = call(server, "dispatch", "<trt:GetVideoEncoderConfigurations/>") as String
        assertTrue(configs.contains("token=\"SubVideoEncoderToken\""))
        assertTrue(configs.contains("<tt:BitrateLimit>512000</tt:BitrateLimit>"))
        val subConfig = call(
            server, "dispatch",
            "<trt:GetVideoEncoderConfiguration><trt:ConfigurationToken>SubVideoEncoderToken</trt:ConfigurationToken></trt:GetVideoEncoderConfiguration>"
        ) as String
        assertTrue(subConfig.contains("<tt:Width>640</tt:Width><tt:Height>360</tt:Height>"))
    }

    @Test
    fun disabledSubStreamIsNotAdvertisedAndSubUriFaults() {
        val server = OnvifServer(rtspPort = 8554, width = 1280, height = 720, fps = 25)
        assertFalse(resp(server, "profilesResponse").contains("SubProfile"))
        assertFalse(resp(server, "videoEncoderConfigurationsResponse").contains("SubVideoEncoderToken"))
        val subUri = call(
            server, "dispatch",
            "<trt:GetStreamUri><trt:ProfileToken>SubProfile</trt:ProfileToken></trt:GetStreamUri>"
        ) as String
        assertTrue(subUri.contains("Fault"))
        val mainUri = call(
            server, "dispatch",
            "<trt:GetStreamUri><trt:ProfileToken>MainProfile</trt:ProfileToken></trt:GetStreamUri>"
        ) as String
        assertTrue(mainUri.contains(":8554/live<"))
    }
}
