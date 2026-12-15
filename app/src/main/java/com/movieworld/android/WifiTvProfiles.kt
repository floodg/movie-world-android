package com.movieworld.android

import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class WifiTvNetwork(val token: Long? = null, val name: String? = null)

internal fun wifiName(raw: String?): String? {
    val name = raw?.removeSurrounding("\"") ?: return null
    return name.takeUnless { it.isEmpty() || it.equals("<unknown ssid>", true) || it == "0x" }
}

/** One durable last-selected TV for each exact SSID, shared across its access points. */
internal class WifiTvProfiles(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
) {
    private fun key(name: String) = "ssid-" + MessageDigest.getInstance("SHA-256")
        .digest(name.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun decode(value: String?): SavedTv? = value?.let {
        runCatching { Json.decodeFromString<SavedTv>(it) }.getOrNull()
    }?.takeIf { it.id.isNotBlank() && it.description.isNotBlank() }

    fun saved(name: String?): SavedTv? = name?.let { decode(read(key(it))) }
    fun save(name: String, tv: SavedTv) { write(key(name), Json.encodeToString(tv)) }
    fun legacy(): SavedTv? = decode(read("legacy-tv"))
    fun importLegacy(tv: SavedTv?) {
        if (read("legacy-imported") != null) return
        if (tv != null) write("legacy-tv", Json.encodeToString(tv))
        write("legacy-imported", "true")
    }
    fun clearLegacy() { write("legacy-tv", null) }
}

internal data class WifiTvAttempt(val network: WifiTvNetwork, val revision: Long, val saved: SavedTv)

/** Pure selection rules; callers serialize access with the connection monitor's lock. */
internal class WifiTvSelection(private val profiles: WifiTvProfiles) {
    var network = WifiTvNetwork()
        private set
    private var revision = 0L
    private var manual: SavedTv? = null

    fun switch(next: WifiTvNetwork): Boolean {
        if (network == next) return false
        if (network.token != next.token || (network.name != null && network.name != next.name)) manual = null
        network = next
        invalidate()
        return true
    }

    fun invalidate() { revision++ }
    fun selected(): SavedTv? = if (network.token == null) null else manual ?: profiles.saved(network.name)

    fun choose(tv: SavedTv) {
        check(network.token != null) { "Connect to Wi-Fi before selecting a TV." }
        manual = tv
        network.name?.let { profiles.save(it, tv) }
        invalidate()
    }

    fun attempt(): WifiTvAttempt? {
        if (network.token == null) return null
        // An old global TV is assigned to a network only after that exact TV responds there.
        val saved = selected() ?: network.name?.let { profiles.legacy() } ?: return null
        return WifiTvAttempt(network, revision, saved)
    }

    fun complete(attempt: WifiTvAttempt, tv: SavedTv?): Boolean {
        if (attempt.network != network || attempt.revision != revision) return false
        if (tv != null) {
            if (tv.id != attempt.saved.id) return false
            manual = tv
            network.name?.let {
                profiles.save(it, tv)
                if (profiles.legacy()?.id == tv.id) profiles.clearLegacy()
            }
        }
        return true
    }
}
