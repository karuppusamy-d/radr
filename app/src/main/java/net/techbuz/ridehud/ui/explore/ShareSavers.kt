package net.techbuz.ridehud.ui.explore

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.core.protocol.RiderProfile

// Turning the phone must not close the window a rider is saving or sharing from.
internal val SavingSaver: Saver<RouteStop?, Any> = listSaver(
    save = { stop -> stop?.let { listOf<Any>(it.point.latitude, it.point.longitude, it.label) }.orEmpty() },
    restore = { saved -> if (saved.isEmpty()) null else RouteStop(GeoPoint(saved[0] as Double, saved[1] as Double), saved[2] as String) },
)

// A trip is its vehicle, its start or null, its stops and its destination. A place has no vehicle.
internal val SharingSaver: Saver<OutgoingShare?, Any> = listSaver<OutgoingShare?, Any?>(
    save = { share ->
        when (share) {
            null -> emptyList()
            is OutgoingShare.Place -> listOf(null) + share.place.saved()
            is OutgoingShare.Trip -> listOf(share.profile.name, share.from?.latitude, share.from?.longitude) + (share.stops + share.destination).flatMap { it.saved() }
        }
    },
    restore = { saved ->
        when {
            saved.isEmpty() -> null
            saved[0] == null -> OutgoingShare.Place(saved.drop(1).toPoints().single())
            else -> {
                val points = saved.drop(3).toPoints()
                val from = saved[1]?.let { GeoPoint(it as Double, saved[2] as Double) }
                OutgoingShare.Trip(points.last(), points.dropLast(1), RiderProfile.valueOf(saved[0] as String), from)
            }
        }
    },
)

private fun SharedPoint.saved(): List<Any?> = listOf(point.latitude, point.longitude, label)

private fun List<Any?>.toPoints(): List<SharedPoint> = chunked(3) { (lat, lon, label) -> SharedPoint(GeoPoint(lat as Double, lon as Double), label as String?) }
