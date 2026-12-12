package com.movieworld.android

enum class PlaybackDestination { AUTO, TV, DEVICE, GOOGLE_CAST }

internal fun defaultDestination(pcAvailable: Boolean, rendererAvailable: Boolean): PlaybackDestination =
    if (pcAvailable && rendererAvailable) PlaybackDestination.TV else PlaybackDestination.DEVICE

internal fun destinationLabel(destination: PlaybackDestination) =
    when (destination) {
        PlaybackDestination.TV, PlaybackDestination.GOOGLE_CAST -> "TV"
        else -> "this device"
    }
