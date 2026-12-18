package com.sameerasw.airsync

import com.sameerasw.airsync.utils.DeviceInfoUtil
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class SameSubnetTest {
    private fun ip(s: String) = InetAddress.getByName(s) as Inet4Address

    @Test fun hotspot() = assertTrue(DeviceInfoUtil.sameSubnet(ip("10.180.155.119"), ip("10.180.155.215"), 24))
    @Test fun homeWifi() = assertTrue(DeviceInfoUtil.sameSubnet(ip("192.168.1.246"), ip("192.168.1.78"), 24))
    @Test fun otherSubnet() = assertFalse(DeviceInfoUtil.sameSubnet(ip("192.168.1.246"), ip("10.180.155.215"), 24))
    @Test fun mobileDataIsNotTheMacsNetwork() = assertFalse(DeviceInfoUtil.sameSubnet(ip("10.198.168.42"), ip("10.180.155.215"), 27))
    @Test fun vpnHostRoute() = assertFalse(DeviceInfoUtil.sameSubnet(ip("172.18.11.218"), ip("192.168.1.78"), 32))
    @Test fun wideMask() = assertTrue(DeviceInfoUtil.sameSubnet(ip("10.1.2.3"), ip("10.200.0.1"), 8))
    @Test fun highBitAddresses() = assertTrue(DeviceInfoUtil.sameSubnet(ip("200.1.2.3"), ip("200.1.2.250"), 24))
    @Test fun badPrefix() = assertFalse(DeviceInfoUtil.sameSubnet(ip("10.0.0.1"), ip("10.0.0.1"), 0))
}
