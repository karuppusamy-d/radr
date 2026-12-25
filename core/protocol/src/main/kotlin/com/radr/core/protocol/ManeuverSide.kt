package com.radr.core.protocol

// Forks and merges name their side only in the modifier, so arrows, words and vibrations have to ask for it. Without a side they stay as they are.
fun ManeuverType.withSide(modifier: ManeuverModifier): ManeuverType = when {
    this != ManeuverType.FORK && this != ManeuverType.MERGE -> this
    modifier in LEFT_SIDE -> ManeuverType.SLIGHT_LEFT
    modifier in RIGHT_SIDE -> ManeuverType.SLIGHT_RIGHT
    else -> this
}

private val LEFT_SIDE = setOf(ManeuverModifier.SLIGHT_LEFT, ManeuverModifier.LEFT, ManeuverModifier.SHARP_LEFT)
private val RIGHT_SIDE = setOf(ManeuverModifier.SLIGHT_RIGHT, ManeuverModifier.RIGHT, ManeuverModifier.SHARP_RIGHT)
