package com.sameerasw.airsync.utils

import com.sameerasw.airsync.domain.model.ConnectedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectedMacRecordTest {

    private val mini = ConnectedDevice(
        name = "Mac mini", ipAddress = "192.168.1.22", port = "6996",
        lastConnected = 1L, isPlus = true, symmetricKey = "key-mini"
    )

    @Test
    fun anotherMacGetsItsOwnAddressAndKey() {
        val endpoint = WebSocketUtil.Endpoint("192.168.1.78", 6996, "key-book")
        val record = ConnectedMacRecord.of(mini, endpoint, "MacBook", now = 5L)!!
        assertEquals("MacBook", record.name)
        assertEquals("192.168.1.78", record.ipAddress)
        assertEquals("key-book", record.symmetricKey)
        assertEquals(5L, record.lastConnected)
    }

    @Test
    fun sameMacKeepsItsAddressListAndTakesTheWorkingKey() {
        val saved = mini.copy(ipAddress = "192.168.1.22, 100.64.0.6")
        val endpoint = WebSocketUtil.Endpoint("100.64.0.6", 6996, "key-new")
        val record = ConnectedMacRecord.of(saved, endpoint, "Mac mini", now = 5L)!!
        assertEquals("192.168.1.22, 100.64.0.6", record.ipAddress)
        assertEquals("key-new", record.symmetricKey)
        assertEquals(true, record.isPlus)
    }

    @Test
    fun sameMacOnAnotherNetworkTakesTheNewAddress() {
        val endpoint = WebSocketUtil.Endpoint("10.0.0.5", 6997, null)
        val record = ConnectedMacRecord.of(mini, endpoint, "Mac mini", now = 5L)!!
        assertEquals("10.0.0.5", record.ipAddress)
        assertEquals("6997", record.port)
        assertEquals("key-mini", record.symmetricKey)
    }

    @Test
    fun anotherMacOnAnAddressFromTheSavedListIsANewRecord() {
        val saved = mini.copy(ipAddress = "192.168.1.22, 100.64.0.6")
        val endpoint = WebSocketUtil.Endpoint("192.168.1.22", 6996, "key-book")
        val record = ConnectedMacRecord.of(saved, endpoint, "MacBook", now = 5L)!!
        assertEquals("MacBook", record.name)
        assertEquals("192.168.1.22", record.ipAddress)
        assertEquals("key-book", record.symmetricKey)
    }

    @Test
    fun withoutANameTheAddressDecides() {
        val endpoint = WebSocketUtil.Endpoint("192.168.1.22", 6996, "key-new")
        val record = ConnectedMacRecord.of(mini, endpoint, "", now = 5L)!!
        assertEquals("Mac mini", record.name)
        assertEquals("key-new", record.symmetricKey)
    }

    @Test
    fun withoutAnOpenSocketTheSavedRecordStays() {
        assertEquals(mini, ConnectedMacRecord.of(mini, null, "MacBook", now = 5L))
        assertNull(ConnectedMacRecord.of(null, null, "MacBook", now = 5L))
    }
}
