package com.radr.core.protocol

// A fork names its side only in the modifier, so arrows, words and vibrations have to ask for it. Without a side it stays a fork.
fun ManeuverType.withForkSide(modifier: ManeuverModifier): ManeuverType = when {
    this != ManeuverType.FORK -> this
    modifier in LEFT_SIDE -> ManeuverType.SLIGHT_LEFT
    modifier in RIGHT_SIDE -> ManeuverType.SLIGHT_RIGHT
    else -> this
}

private val LEFT_SIDE = setOf(ManeuverModifier.SLIGHT_LEFT, ManeuverModifier.LEFT, ManeuverModifier.SHARP_LEFT)
private val RIGHT_SIDE = setOf(ManeuverModifier.SLIGHT_RIGHT, ManeuverModifier.RIGHT, ManeuverModifier.SHARP_RIGHT)
