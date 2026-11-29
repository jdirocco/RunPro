package com.runpro.wear.ambient

/**
 * What the system told RunPro about the always-on screen (#26). [updates] counts the system's ambient updates
 * (about one a minute): each one redraws and, with [burnInProtection], moves the content a little.
 */
data class AmbientDisplay(
    val burnInProtection: Boolean = false,
    val lowBit: Boolean = false,
    val updates: Int = 0
)
