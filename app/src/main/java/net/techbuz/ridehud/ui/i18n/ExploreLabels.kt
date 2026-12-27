package net.techbuz.ridehud.ui.i18n

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.pins.SavedPlaceList
import net.techbuz.ridehud.offline.valhalla.RideStyle

@StringRes
fun NearbyPlace.labelRes(): Int = when (this) {
    NearbyPlace.FUEL -> R.string.nearby_label_fuel
    NearbyPlace.CHARGING -> R.string.nearby_label_charging
    NearbyPlace.HOSPITAL -> R.string.nearby_label_hospital
    NearbyPlace.POLICE -> R.string.nearby_label_police
    NearbyPlace.TOILETS -> R.string.nearby_label_toilets
    NearbyPlace.WATER -> R.string.nearby_label_water
    NearbyPlace.BIKE_REPAIR -> R.string.nearby_label_bike_repair
    NearbyPlace.MOTO_WORKSHOP -> R.string.nearby_label_moto_workshop
}

@StringRes
fun NearbyPlace.pluralRes(): Int = when (this) {
    NearbyPlace.FUEL -> R.string.nearby_plural_fuel
    NearbyPlace.CHARGING -> R.string.nearby_plural_charging
    NearbyPlace.HOSPITAL -> R.string.nearby_plural_hospital
    NearbyPlace.POLICE -> R.string.nearby_plural_police
    NearbyPlace.TOILETS -> R.string.nearby_plural_toilets
    NearbyPlace.WATER -> R.string.nearby_plural_water
    NearbyPlace.BIKE_REPAIR -> R.string.nearby_plural_bike_repair
    NearbyPlace.MOTO_WORKSHOP -> R.string.nearby_plural_moto_workshop
}

@StringRes
fun NearbyPlace.titleNearYouRes(): Int = when (this) {
    NearbyPlace.FUEL -> R.string.nearby_title_near_you_fuel
    NearbyPlace.CHARGING -> R.string.nearby_title_near_you_charging
    NearbyPlace.HOSPITAL -> R.string.nearby_title_near_you_hospital
    NearbyPlace.POLICE -> R.string.nearby_title_near_you_police
    NearbyPlace.TOILETS -> R.string.nearby_title_near_you_toilets
    NearbyPlace.WATER -> R.string.nearby_title_near_you_water
    NearbyPlace.BIKE_REPAIR -> R.string.nearby_title_near_you_bike_repair
    NearbyPlace.MOTO_WORKSHOP -> R.string.nearby_title_near_you_moto_workshop
}

@StringRes
fun NearbyPlace.titleAlongRouteRes(): Int = when (this) {
    NearbyPlace.FUEL -> R.string.nearby_title_along_route_fuel
    NearbyPlace.CHARGING -> R.string.nearby_title_along_route_charging
    NearbyPlace.HOSPITAL -> R.string.nearby_title_along_route_hospital
    NearbyPlace.POLICE -> R.string.nearby_title_along_route_police
    NearbyPlace.TOILETS -> R.string.nearby_title_along_route_toilets
    NearbyPlace.WATER -> R.string.nearby_title_along_route_water
    NearbyPlace.BIKE_REPAIR -> R.string.nearby_title_along_route_bike_repair
    NearbyPlace.MOTO_WORKSHOP -> R.string.nearby_title_along_route_moto_workshop
}

@StringRes
fun NearbyPlace.emptyNearYouRes(): Int = when (this) {
    NearbyPlace.FUEL -> R.string.nearby_empty_near_you_fuel
    NearbyPlace.CHARGING -> R.string.nearby_empty_near_you_charging
    NearbyPlace.HOSPITAL -> R.string.nearby_empty_near_you_hospital
    NearbyPlace.POLICE -> R.string.nearby_empty_near_you_police
    NearbyPlace.TOILETS -> R.string.nearby_empty_near_you_toilets
    NearbyPlace.WATER -> R.string.nearby_empty_near_you_water
    NearbyPlace.BIKE_REPAIR -> R.string.nearby_empty_near_you_bike_repair
    NearbyPlace.MOTO_WORKSHOP -> R.string.nearby_empty_near_you_moto_workshop
}

@StringRes
fun NearbyPlace.emptyAlongRouteRes(): Int = when (this) {
    NearbyPlace.FUEL -> R.string.nearby_empty_along_route_fuel
    NearbyPlace.CHARGING -> R.string.nearby_empty_along_route_charging
    NearbyPlace.HOSPITAL -> R.string.nearby_empty_along_route_hospital
    NearbyPlace.POLICE -> R.string.nearby_empty_along_route_police
    NearbyPlace.TOILETS -> R.string.nearby_empty_along_route_toilets
    NearbyPlace.WATER -> R.string.nearby_empty_along_route_water
    NearbyPlace.BIKE_REPAIR -> R.string.nearby_empty_along_route_bike_repair
    NearbyPlace.MOTO_WORKSHOP -> R.string.nearby_empty_along_route_moto_workshop
}

@StringRes
fun RideStyle.labelRes(): Int = when (this) {
    RideStyle.BALANCED -> R.string.trip_style_balanced
    RideStyle.FASTEST -> R.string.trip_style_fastest
    RideStyle.CURVY -> R.string.trip_style_curvy
    RideStyle.SCENIC -> R.string.trip_style_scenic
}

@StringRes
fun RideStyle.descriptionRes(): Int? = when (this) {
    RideStyle.CURVY -> R.string.trip_style_hint_curvy
    RideStyle.SCENIC -> R.string.trip_style_hint_scenic
    RideStyle.FASTEST -> R.string.trip_style_hint_fastest
    RideStyle.BALANCED -> null
}

@StringRes
fun builtInListNameRes(listId: String): Int? = when (listId) {
    SavedPlaceList.FAVORITES_ID -> R.string.explore_list_favorites
    SavedPlaceList.WEEKEND_RIDES_ID -> R.string.explore_list_weekend_rides
    SavedPlaceList.PIT_STOPS_ID -> R.string.explore_list_pit_stops
    else -> null
}

@Composable
fun SavedPlaceList.displayName(): String =
    builtInListNameRes(id)?.let { stringResource(it) } ?: name

// Joins localized noun phrases with conjunction patterns so list separators follow the active locale.
internal fun joinWithAnd(context: android.content.Context, items: List<String>): String = when (items.size) {
    0 -> ""
    1 -> items[0]
    2 -> context.getString(R.string.explore_list_two_and, items[0], items[1])
    else -> {
        val head = items.dropLast(1).reduce { acc, item -> context.getString(R.string.explore_list_comma, acc, item) }
        context.getString(R.string.explore_list_last_and, head, items.last())
    }
}
