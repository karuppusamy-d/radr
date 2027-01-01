package net.techbuz.ridehud.data.group

// The route package has its own key, kept in the roster, so a key change does not mean another upload.
// Every package gets a new key, so a route opens only with the roster that goes with it. An older roster still opens the older route.
internal class SealedRoute private constructor(val key: RideSecret, val bytes: ByteArray) {
    companion object {
        fun seal(rideId: RideId, routePackage: ByteArray): SealedRoute? {
            if (routePackage.size + RideCrypto.AEAD_OVERHEAD > RideServerLimits.ROUTE_BYTES) return null
            val key = RideSecret.randomKey()
            return SealedRoute(key, RideCrypto.seal(key, RideContext(rideId, RidePurpose.ROUTE), routePackage))
        }

        fun open(rideId: RideId, key: RideSecret, sealed: ByteArray): ByteArray? {
            if (sealed.size > RideServerLimits.ROUTE_BYTES) return null
            return RideCrypto.open(key, RideContext(rideId, RidePurpose.ROUTE), sealed)
        }
    }
}
