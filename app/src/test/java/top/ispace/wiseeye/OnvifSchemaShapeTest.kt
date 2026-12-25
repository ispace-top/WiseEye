package top.ispace.wiseeye

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.ispace.wiseeye.onvif.OnvifServer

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
}
