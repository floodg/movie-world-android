package com.movieworld.android

import org.junit.Assert.*
import org.junit.Test

class WifiTvProfilesTest {
    private val disk = mutableMapOf<String, String>()
    private fun profiles() = WifiTvProfiles({ disk[it] }, { key, value -> if (value == null) disk.remove(key) else disk[key] = value; Unit })
    private val home = WifiTvNetwork(1, "Home")
    private val mums = WifiTvNetwork(2, "Mum’s Wi-Fi")
    private val homeTv = SavedTv("uuid:home", "http://192.168.0.8/tv.xml", "Home TV")
    private val mumsTv = SavedTv("uuid:mums", "http://192.168.0.8/tv.xml", "Mum’s TV")

    @Test fun switchingPlacesRestoresTheirOwnLastTvEvenWithIdenticalIpAddresses() {
        val selection = WifiTvSelection(profiles())
        selection.switch(home); selection.choose(homeTv)
        selection.switch(mums)
        assertNull(selection.selected())
        selection.choose(mumsTv)
        selection.switch(home)
        assertEquals(homeTv, selection.selected())
        selection.switch(mums)
        assertEquals(mumsTv, selection.selected())
    }

    @Test fun startupRestoresTheCurrentWifiAndChangingItsTvLeavesOtherPlaceAlone() {
        val profiles = profiles()
        profiles.save(home.name!!, homeTv); profiles.save(mums.name!!, mumsTv)
        val restarted = WifiTvSelection(profiles())
        restarted.switch(mums.copy(token = 200))
        assertEquals(mumsTv, restarted.selected())
        val bedroom = mumsTv.copy(id = "uuid:mums-bedroom", name = "Bedroom")
        restarted.choose(bedroom)
        assertEquals(homeTv, profiles.saved(home.name))
        assertEquals(bedroom, WifiTvSelection(profiles()).apply { switch(mums) }.selected())
    }

    @Test fun staleReconnectCannotOverwriteSelectionAfterWifiSwitch() {
        val profiles = profiles()
        profiles.save(home.name!!, homeTv); profiles.save(mums.name!!, mumsTv)
        val selection = WifiTvSelection(profiles)
        selection.switch(home)
        val attempt = selection.attempt()!!
        selection.switch(mums)
        assertFalse(selection.complete(attempt, homeTv.copy(description = "http://192.168.0.99/tv.xml")))
        assertEquals(mumsTv, selection.selected())
        assertEquals(homeTv, profiles.saved(home.name))
    }

    @Test fun staleResultRejectedAfterGoingAwayAndComingBackOrChoosingAnotherTv() {
        val selection = WifiTvSelection(profiles())
        selection.switch(home); selection.choose(homeTv)
        val attempt = selection.attempt()!!
        selection.switch(mums); selection.switch(home)
        assertFalse(selection.complete(attempt, homeTv))
        val second = selection.attempt()!!
        selection.choose(homeTv.copy(id = "uuid:bedroom"))
        assertFalse(selection.complete(second, homeTv))
    }

    @Test fun unknownWifiIsNeverStoredAsASharedProfile() {
        val selection = WifiTvSelection(profiles())
        selection.switch(WifiTvNetwork(1)); selection.choose(homeTv)
        assertEquals(homeTv, selection.selected())
        selection.switch(WifiTvNetwork(2))
        assertNull(selection.selected())
        selection.switch(WifiTvNetwork(1))
        assertNull(selection.selected())
        assertTrue(disk.isEmpty())
    }

    @Test fun grantingWifiPermissionAfterManualChoiceRemembersOnlyAVerifiedTv() {
        val profiles = profiles()
        val selection = WifiTvSelection(profiles)
        selection.switch(WifiTvNetwork(1)); selection.choose(homeTv)
        selection.switch(home)
        assertNull(profiles.saved(home.name))
        assertTrue(selection.complete(selection.attempt()!!, homeTv))
        assertEquals(homeTv, profiles.saved(home.name))
    }

    @Test fun latestManualChoiceWinsWhenPermissionRevealsAnAlreadyKnownWifi() {
        val profiles = profiles()
        profiles.save(home.name!!, homeTv)
        val selection = WifiTvSelection(profiles)
        selection.switch(WifiTvNetwork(home.token))
        val bedroom = homeTv.copy(id = "uuid:bedroom", name = "Bedroom TV")
        selection.choose(bedroom)
        selection.switch(home)
        assertEquals(bedroom, selection.selected())
        assertEquals(homeTv, profiles.saved(home.name))
        assertTrue(selection.complete(selection.attempt()!!, bedroom))
        assertEquals(bedroom, profiles.saved(home.name))
    }

    @Test fun legacyGlobalTvIsMigratedOnlyOnNetworkWhereItActuallyResponds() {
        val profiles = profiles()
        profiles.importLegacy(homeTv)
        val selection = WifiTvSelection(profiles)
        selection.switch(mums)
        assertNull(selection.selected())
        assertTrue(selection.complete(selection.attempt()!!, null))
        assertNull(profiles.saved(mums.name))
        assertEquals(homeTv, profiles.legacy())
        selection.switch(home)
        assertTrue(selection.complete(selection.attempt()!!, homeTv))
        assertEquals(homeTv, profiles.saved(home.name))
        assertNull(profiles.legacy())
        profiles.importLegacy(mumsTv)
        assertNull(profiles.legacy())
    }

    @Test fun sameSsidAcrossAccessPointsRestoresTvButDifferentNamesStaySeparate() {
        val profiles = profiles()
        profiles.save("Home", homeTv)
        val selection = WifiTvSelection(profiles)
        selection.switch(home.copy(token = 99))
        assertEquals(homeTv, selection.selected())
        selection.switch(WifiTvNetwork(99, "home"))
        assertNull(selection.selected())
        selection.switch(WifiTvNetwork(99, " Home "))
        assertNull(selection.selected())
    }

    @Test fun wifiNamesHandleAndroidQuotesUnknownValuesAndSignificantWhitespace() {
        assertEquals("Mum’s Wi-Fi", wifiName("\"Mum’s Wi-Fi\""))
        assertEquals(" Home ", wifiName("\" Home \""))
        assertNull(wifiName("<unknown ssid>")); assertNull(wifiName("\"<unknown ssid>\""))
        assertNull(wifiName(null)); assertNull(wifiName("")); assertNull(wifiName("\"\""))
    }

    @Test fun corruptProfileDoesNotSelectAnotherNetworksTv() {
        val profiles = profiles()
        profiles.save(home.name!!, homeTv)
        val homeKey = disk.keys.single()
        disk[homeKey] = "broken json"
        profiles.save(mums.name!!, mumsTv)
        assertNull(profiles.saved(home.name))
        assertEquals(mumsTv, profiles.saved(mums.name))
    }

    @Test fun successfulReconnectUpdatesOnlyThatWifisAddress() {
        val profiles = profiles()
        profiles.save(home.name!!, homeTv); profiles.save(mums.name!!, mumsTv)
        val selection = WifiTvSelection(profiles)
        selection.switch(home)
        val moved = homeTv.copy(description = "http://192.168.0.42/tv.xml")
        assertTrue(selection.complete(selection.attempt()!!, moved))
        assertEquals(moved, profiles.saved(home.name))
        assertEquals(mumsTv, profiles.saved(mums.name))
    }
}
