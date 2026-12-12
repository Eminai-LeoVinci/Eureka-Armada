package org.valkyrienskies.eureka.follow

/**
 * Where a follower keeps station, as picked on the SHIFT+F wheel. Declared in the wheel's own order, clockwise
 * from the top, so an ordinal is also the option number the wheel sends back.
 *
 * [CIRCLE] is the pursuit as it always was for a pirate: come alongside on whichever beam is nearer, and lap the
 * leader once it slows. Given by a captain it falls in astern of a leader under way instead, and laps her once she
 * has stopped (12-08 request). The other three hold the one station they name and nothing else -- no change of
 * beam, no laps -- because a station the captain picked is the whole point of picking it. A station across the
 * leader's hull is reached the long way round, astern of her: see [ShipFollower].
 */
enum class FollowMode(val label: String) {
    CIRCLE("Circling"),
    STARBOARD("Starboard"),
    BEHIND("Behind"),
    PORT("Port")
}
