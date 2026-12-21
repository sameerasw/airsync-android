package com.sameerasw.airsync

import com.sameerasw.airsync.domain.model.mergeClientIps
import com.sameerasw.airsync.domain.model.withoutTailscaleIps
import org.junit.Assert.assertEquals
import org.junit.Test

class MergeClientIpsTest {

    @Test
    fun keepsSavedTailscaleIpWhenReconnectKnowsOnlyLan() {
        assertEquals(
            "192.168.1.20,100.97.225.11",
            mergeClientIps("192.168.1.10,100.97.225.11", "192.168.1.20")
        )
    }

    @Test
    fun latestTailscaleIpReplacesSavedOne() {
        assertEquals("192.168.1.20,100.101.2.3", mergeClientIps("100.97.225.11", "192.168.1.20,100.101.2.3"))
    }

    @Test
    fun withoutTailscaleIpsKeepsOnlyOtherIps() {
        assertEquals("192.168.1.20", withoutTailscaleIps("192.168.1.20,100.97.225.11"))
        assertEquals("", withoutTailscaleIps("100.97.225.11"))
    }

    @Test
    fun dropsStaleLanIpsAndHandlesNothingSaved() {
        assertEquals("192.168.1.20", mergeClientIps("192.168.1.10", "192.168.1.20"))
        assertEquals("192.168.1.20", mergeClientIps(null, " 192.168.1.20 "))
    }
}
