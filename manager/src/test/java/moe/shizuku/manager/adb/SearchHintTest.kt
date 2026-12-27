package moe.shizuku.manager.adb

import moe.shizuku.manager.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchHintTest {

    @Test
    fun aVpnIsNamedOnlyWhenNothingElseIsMissing() {
        assertEquals(R.string.search_hint_vpn, searchHint(onWifi = true, localNetworkMissing = false, vpn = true))
        assertEquals(R.string.home_check_local_network, searchHint(onWifi = true, localNetworkMissing = true, vpn = true))
        assertEquals(R.string.home_check_no_wifi_summary, searchHint(onWifi = false, localNetworkMissing = true, vpn = true))
        assertNull(searchHint(onWifi = true, localNetworkMissing = false, vpn = false))
    }
}
