package com.movieworld.android

internal data class CastRouteIdentity(val routeId: String, val deviceId: String? = null)

internal fun CastRouteIdentity.resolve(available: List<CastRouteIdentity>): String? {
    val original = available.firstOrNull { route ->
        route.routeId == routeId && (deviceId == null || route.deviceId == null || route.deviceId == deviceId)
    }
    return original?.routeId ?: deviceId?.let { id -> available.firstOrNull { it.deviceId == id }?.routeId }
}
