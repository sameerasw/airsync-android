package com.sameerasw.airsync

import com.google.gson.JsonParser
import com.sameerasw.airsync.data.ble.BleGattServer.BleConnectionState
import com.sameerasw.airsync.data.ble.BleLink
import com.sameerasw.airsync.data.ble.BleServiceRefresh
import com.sameerasw.airsync.utils.CryptoUtil
import com.sameerasw.airsync.utils.JsonUtil
import com.sameerasw.airsync.utils.PairingLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkAndPairingTest {

    private val key = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
    private val keyWithSymbols = "+/+/+/+/+/+/+/+/+/+/+/+/+/+/+/+/+/+/+/+/+/8="

    @Test
    fun bluetoothOffIsStale() {
        assertEquals("bluetooth off", BleLink.staleReason(false, true, true, 0, 0))
    }

    @Test
    fun lostLinkIsStale() {
        assertEquals("link lost", BleLink.staleReason(true, false, false, 0, 0))
    }

    @Test
    fun silentEncryptedPeerIsStaleAfterTimeout() {
        assertNull(BleLink.staleReason(true, true, true, 0, BleLink.LIVENESS_TIMEOUT_MS))
        assertEquals("no traffic from Mac", BleLink.staleReason(true, true, true, 0, BleLink.LIVENESS_TIMEOUT_MS + 1))
    }

    @Test
    fun plainPeerHasNoLivenessRule() {
        assertNull(BleLink.staleReason(true, true, false, 0, 10 * BleLink.LIVENESS_TIMEOUT_MS))
    }

    @Test
    fun keyMustBeThirtyTwoBytes() {
        assertNotNull(CryptoUtil.parseKey(key))
        assertNotNull(CryptoUtil.parseKey(keyWithSymbols))
        assertNull(CryptoUtil.parseKey(null))
        assertNull(CryptoUtil.parseKey(""))
        assertNull(CryptoUtil.parseKey("not base64!"))
        assertNull(CryptoUtil.parseKey("AAECAwQFBgcICQoLDA0ODw=="))
    }

    @Test
    fun parsesLegacyQr() {
        val link = PairingLink.parse("airsync://192.168.1.5:6996?name=My%20Mac?plus=true?key=$keyWithSymbols")!!
        assertEquals(listOf("192.168.1.5"), link.ips)
        assertEquals(6996, link.port)
        assertEquals("My Mac", link.name)
        assertTrue(link.isPlus)
        assertEquals(keyWithSymbols, link.key)
    }

    @Test
    fun parsesLegacyQrWithSeveralIpsAndPlusInName() {
        val link = PairingLink.parse("airsync://192.168.1.5,10.0.0.2:6996?name=My+Mac?plus=false?key=$key")!!
        assertEquals(listOf("192.168.1.5", "10.0.0.2"), link.ips)
        assertEquals("My Mac", link.name)
        assertEquals(false, link.isPlus)
    }

    @Test
    fun parsesV2QrWithUnicodeAndEncodedKey() {
        val name = "සමීරගේ Mac 🎉"
        val text = "airsync://pair?v=2&ip=192.168.1.5%2C10.0.0.2&port=6996&name=${PairingLink.encode(name)}&plus=true&key=${PairingLink.encode(keyWithSymbols)}"
        val link = PairingLink.parse(text)!!
        assertEquals(listOf("192.168.1.5", "10.0.0.2"), link.ips)
        assertEquals(name, link.name)
        assertEquals(keyWithSymbols, link.key)
        assertTrue(link.isPlus)
    }

    @Test
    fun v2RoundTrips() {
        val link = PairingLink(listOf("192.168.1.5", "fe80::1"), 7000, "Mac ✨ \"quoted\"", false, keyWithSymbols)
        assertEquals(link, PairingLink.parse(PairingLink.toV2(link)))
    }

    @Test
    fun rejectsMalformedQr() {
        listOf(
            null,
            "",
            "https://example.com",
            "airsync://192.168.1.5:6996?name=x?plus=true",
            "airsync://192.168.1.5:6996?key=short",
            "airsync://192.168.1.5?key=$key",
            "airsync://:6996?key=$key",
            "airsync://192.168.1.5:99999?key=$key",
            "airsync://pair?v=3&ip=1.2.3.4&port=6996&key=$key",
            "airsync://pair?v=2&ip=1.2.3.4&port=6996&key=%ZZ",
            "airsync://pair?v=2&port=6996&key=$key"
        ).forEach { assertNull(it, PairingLink.parse(it)) }
    }

    @Test
    fun notificationJsonEscapesOutsideText() {
        val json = JsonUtil.createNotificationJson(
            id = "id\"1\n",
            title = "ආයුබෝවන් 🎉",
            body = "line\nnext\t\u0001",
            app = "App",
            packageName = "com.example",
            priority = "alert\"ing",
            actions = listOf("Re\"ply" to "reply")
        )
        val data = JsonParser.parseString(json).asJsonObject.getAsJsonObject("data")
        assertEquals("id\"1\n", data.get("id").asString)
        assertEquals("ආයුබෝවන් 🎉", data.get("title").asString)
        assertEquals("line\nnext\t\u0001", data.get("body").asString)
        assertEquals("alert\"ing", data.get("priority").asString)
        assertEquals("Re\"ply", data.getAsJsonArray("actions")[0].asJsonObject.get("name").asString)
    }

    @Test
    fun normalNotificationJsonIsUnchanged() {
        val json = JsonUtil.createNotificationJson(
            id = "abc", title = "t", body = "b", app = "a", packageName = "p", actions = emptyList()
        )
        assertEquals(
            """{"type":"notification","data":{"id":"abc","title":"t","body":"b","app":"a","package":"p","priority":"alerting"}}""",
            json
        )
    }

    @Test
    fun otherBuildersEscapeIdsAndActions() {
        listOf(
            JsonUtil.createNotificationUpdateJson("a\"b", true),
            JsonUtil.createNotificationDismissalResponse("a\"b", true, "m\"x"),
            JsonUtil.createNotificationActionResponse("a\"b", "act\"ion", false),
            JsonUtil.createMediaControlResponse("pl\"ay", true),
            JsonUtil.createVolumeControlResponse("vol\"up", true),
            JsonUtil.createToggleAppNotificationResponse("com.\"x", true, true),
            JsonUtil.createDeviceInfoJson("i\"d", "n", "1.2.3.4", 6996, "1", listOf("5\"5"), "1.2.3.4\"", false)
        ).forEach { assertTrue(it, JsonParser.parseString(it).isJsonObject) }
    }

    @Test
    fun bluetoothOffPublishesDisconnectedEvenWithDevicesListed() {
        assertEquals(BleConnectionState.DISCONNECTED, BleLink.state(false, true, true, true, false))
    }

    @Test
    fun macLeavingWhileAnotherLeDeviceStaysIsNotAuthenticated() {
        assertEquals(BleConnectionState.AUTHENTICATED, BleLink.state(true, true, true, false, false))
        assertEquals(BleConnectionState.CONNECTED, BleLink.state(true, false, true, true, false))
    }

    @Test
    fun otherDeviceConnectingDoesNotHideAuthentication() {
        assertEquals(BleConnectionState.AUTHENTICATED, BleLink.state(true, true, true, true, false))
    }

    @Test
    fun idleServerStates() {
        assertEquals(BleConnectionState.ADVERTISING, BleLink.state(true, false, false, true, false))
        assertEquals(BleConnectionState.CONNECTED, BleLink.state(true, false, false, false, true))
        assertEquals(BleConnectionState.DISCONNECTED, BleLink.state(true, false, false, false, false))
    }

    @Test
    fun refreshesEachConnectionUntilLoggedIn() {
        val refresh = BleServiceRefresh()
        assertTrue(refresh.shouldRefresh("mac", bonded = true, servicesReady = true))
        assertEquals(false, refresh.shouldRefresh("mac", bonded = true, servicesReady = true))
        refresh.disconnected("mac")
        assertTrue(refresh.shouldRefresh("mac", bonded = true, servicesReady = true))
        refresh.authenticated("mac")
        refresh.disconnected("mac")
        assertEquals(false, refresh.shouldRefresh("mac", bonded = true, servicesReady = true))
    }

    @Test
    fun noRefreshForUnbondedOrBeforeServicesAreReady() {
        val refresh = BleServiceRefresh()
        assertEquals(false, refresh.shouldRefresh("mac", bonded = false, servicesReady = true))
        assertEquals(false, refresh.shouldRefresh("mac", bonded = true, servicesReady = false))
    }

    @Test
    fun devicesConnectedWhileRegisteringAreNotRefreshedAgain() {
        val refresh = BleServiceRefresh()
        refresh.servicesRegistered(listOf("mac"))
        assertEquals(false, refresh.shouldRefresh("mac", bonded = true, servicesReady = true))
        refresh.disconnected("mac")
        assertTrue(refresh.shouldRefresh("mac", bonded = true, servicesReady = true))
    }

    @Test
    fun rebuildForgetsLogins() {
        val refresh = BleServiceRefresh()
        refresh.authenticated("mac")
        refresh.reset()
        assertTrue(refresh.shouldRefresh("mac", bonded = true, servicesReady = true))
    }
}
