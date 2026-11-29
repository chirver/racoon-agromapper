package com.racoonair.mapper

import android.content.Context

/** App «Racoon AgroMapper ArduPilot»: ArduCopter / ArduPlane por MAVLink (radio de telemetría USB). */
object Flavor {
    const val TITLE = "ArduPilot"
    val platforms = setOf(Platform.ARDUPILOT)
    /** Multirrotor (ArduCopter) y ala fija (ArduPlane). */
    const val FIXED_WING = true
    const val ARDUPILOT = true
    fun supports(p: Platform) = p in platforms
    fun newLink(p: Platform, ctx: Context, l: DroneLink.Listener): Link = ArduLink(ctx, l)
}
