package com.movieworld.android.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.framework.CastContext
import com.movieworld.android.castContext
import com.movieworld.android.formatTime
import com.movieworld.android.logCast
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal data class CastReceiver(val id: String, val name: String, val deviceId: String? = null, val endpoint: String? = null)

internal fun distinctCastReceivers(receivers: List<CastReceiver>): List<CastReceiver> {
    val deviceIds = mutableSetOf<String>()
    val endpoints = mutableSetOf<String>()
    return receivers.filter { receiver ->
        val duplicate = receiver.deviceId in deviceIds || receiver.endpoint in endpoints
        receiver.deviceId?.let(deviceIds::add)
        receiver.endpoint?.let(endpoints::add)
        !duplicate
    }.sortedBy { it.name }
}

@Composable
internal fun CastPicker(
    resume: Long,
    onDismiss: () -> Unit,
    onFindOtherTvs: (() -> Unit)?,
    onSelect: (String, Boolean, String, String?) -> Unit,
) {
    val context = LocalContext.current
    var sdk by remember { mutableStateOf<CastContext?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    var restart by remember { mutableStateOf(false) }
    var receivers by remember { mutableStateOf(emptyList<CastReceiver>()) }
    var handoff by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(context) {
        try {
            sdk = castContext(context)
            delay(3_000)
            searched = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "Google Cast is unavailable."
        }
    }
    DisposableEffect(context, sdk) {
        val selector = sdk?.mergedSelector
        if (selector == null) return@DisposableEffect onDispose {}
        val router = MediaRouter.getInstance(context)
        fun refresh() {
            receivers = distinctCastReceivers(router.routes.filter { route ->
                route.isEnabled && route.matchesSelector(selector) &&
                    route.deviceType != MediaRouter.RouteInfo.DEVICE_TYPE_REMOTE_SPEAKER
            }.map { route ->
                val device = route.extras?.let(CastDevice::getFromBundle)
                val endpoint = device?.let { cast ->
                    cast.inetAddress?.hostAddress?.let { "$it:${cast.servicePort}" }
                }
                CastReceiver(route.id, route.name, device?.deviceId?.takeIf { it.isNotBlank() }, endpoint)
            })
        }
        val callback = object : MediaRouter.Callback() {
            override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
            override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
            override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refresh()
        }
        router.addCallback(selector, callback, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        refresh()
        onDispose {
            router.removeCallback(callback)
            handoff?.let { (routeId, attempt) ->
                logCast(context, attempt, "Picker scan stopped present=${router.routes.any { it.id == routeId }}")
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cast to TV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    error != null -> Text(error.orEmpty())
                    receivers.isEmpty() -> Text(if (searched)
                        "No Cast devices found. Make sure your phone and TV or Chromecast are on the same Wi-Fi."
                        else "Looking for Cast devices…")
                    else -> {
                        if (resume >= 15) {
                            Row(
                                Modifier.fillMaxWidth().toggleable(restart, role = Role.Checkbox) { restart = it }
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = restart, onCheckedChange = null)
                                Text("Start over instead of resuming at ${formatTime(resume)}")
                            }
                        }
                        LazyColumn(Modifier.heightIn(max = 250.dp)) {
                            items(receivers, key = { it.id }) { receiver ->
                                TextButton(onClick = {
                                    val attempt = UUID.randomUUID().toString().take(8)
                                    val routes = MediaRouter.getInstance(context).routes
                                    val route = routes.firstOrNull { it.id == receiver.id }
                                    val matches = sdk?.mergedSelector?.let { route?.matchesSelector(it) }
                                    handoff = receiver.id to attempt
                                    logCast(context, attempt, "Picker selected ${receiver.name} " +
                                        "present=${route != null} enabled=${route?.isEnabled} matchesSelector=$matches routes=${routes.size}")
                                    onSelect(receiver.id, restart, attempt, receiver.deviceId)
                                }) { Text(receiver.name) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = onFindOtherTvs?.let { find ->
            { TextButton(onClick = find) { Text("Find TVs in settings") } }
        },
    )
}
