package org.fcitx.fcitx5.android.clipboardsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerTransportPolicyTest {

    @Test
    fun httpsToPublicHostDoesNotWarn() {
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("https://sync.example.com"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("HTTPS://Sync.Example.com:443/x"))
    }

    @Test
    fun httpToPublicHostWarns() {
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("http://sync.example.com"))
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("HTTP://sync.example.com:8080/path?q=1"))
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("http://8.8.8.8:5033"))
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("http://172.32.0.1"))
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("http://172.15.255.255"))
    }

    @Test
    fun schemelessPublicHostWarnsBecauseSyncClientUsesHttp() {
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("sync.example.com:443"))
    }

    @Test
    fun schemelessLanHostDoesNotWarn() {
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("192.168.10.45:5033"))
    }

    @Test
    fun privateAndLoopbackIpv4DoNotWarn() {
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://10.1.2.3:5033"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://172.16.0.1"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://172.31.255.255"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://192.168.0.1"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://127.0.0.1:8080"))
    }

    @Test
    fun loopbackNamesAndMdnsDoNotWarn() {
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://localhost:5033"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://nas.local:8080"))
    }

    @Test
    fun ipv6LocalRangesDoNotWarn() {
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://[::1]:8080"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://[fd00::5]:8080"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://[fc12:3456::1]"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://[fe80::1%25eth0]:5033"))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://[::ffff:192.168.1.9]:5033"))
    }

    @Test
    fun ipv6PublicRangesWarn() {
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("http://[2001:db8::1]:80"))
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("http://[::ffff:8.8.8.8]:80"))
    }

    @Test
    fun userinfoIsIgnoredWhenClassifyingHost() {
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("http://user:pw@192.168.1.2:5033/x@y"))
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("http://user:pw@sync.example.com/x"))
    }

    @Test
    fun blankAddressDoesNotWarn() {
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext(""))
        assertFalse(ServerTransportPolicy.shouldWarnAboutCleartext("   "))
    }

    @Test
    fun ambiguousLeadingZeroIpv4IsNotTreatedAsLan() {
        assertTrue(ServerTransportPolicy.shouldWarnAboutCleartext("http://192.168.01.1"))
    }

    @Test
    fun extractHostHandlesSchemePortPathAndBrackets() {
        assertEquals("sync.example.com", ServerTransportPolicy.extractHost("https://sync.example.com:443/a/b"))
        assertEquals("192.168.10.45", ServerTransportPolicy.extractHost("192.168.10.45:5033"))
        assertEquals("::1", ServerTransportPolicy.extractHost("http://[::1]:8080"))
        assertEquals("", ServerTransportPolicy.extractHost("http://"))
    }

    @Test
    fun legacyPlaceholderAddressesAreTreatedAsBlank() {
        assertEquals("", ServerTransportPolicy.effectiveAddress("http://192.168.10.45:5033"))
        assertEquals("", ServerTransportPolicy.effectiveAddress("  http://192.168.10.45:8899/  "))
        assertEquals("", ServerTransportPolicy.effectiveAddress("http://192.168.10.45:8080"))
        assertEquals("", ServerTransportPolicy.effectiveAddress(null))
        assertEquals("", ServerTransportPolicy.effectiveAddress("   "))
    }

    @Test
    fun userEnteredAddressesAreKept() {
        assertEquals("http://192.168.10.46:5033", ServerTransportPolicy.effectiveAddress(" http://192.168.10.46:5033 "))
        assertEquals("https://sync.example.com", ServerTransportPolicy.effectiveAddress("https://sync.example.com"))
    }
}
