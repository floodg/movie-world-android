package com.movieworld.android

import kotlinx.coroutines.CancellationException

@kotlinx.serialization.Serializable
internal data class SavedTv(val id: String, val description: String, val name: String)

/** Resolve only the saved identity, even if DHCP gave its old address to another TV. */
internal suspend fun reconnectSavedTv(
    saved: SavedTv,
    load: suspend (String) -> Renderer,
    discover: suspend (String) -> List<Renderer>,
): Renderer? {
    try {
        load(saved.description).takeIf { it.id == saved.id }?.let { return it }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { }
    return try { discover(saved.id).firstOrNull { it.id == saved.id } }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }
}
