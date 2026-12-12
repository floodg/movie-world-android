package com.movieworld.android

enum class PlaybackDestination { AUTO, TV, DEVICE }

internal fun defaultDestination(rendererAvailable: Boolean): PlaybackDestination =
    if (rendererAvailable) PlaybackDestination.TV else PlaybackDestination.DEVICE

internal fun destinationLabel(destination: PlaybackDestination) =
    if (destination == PlaybackDestination.TV) "TV" else "this device"
