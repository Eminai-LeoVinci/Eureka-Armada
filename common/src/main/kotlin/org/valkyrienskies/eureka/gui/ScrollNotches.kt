package org.valkyrienskies.eureka.gui

/**
 * (0.1.4) Whole wheel notches out of a stream of scroll deltas, for a list that moves a row (or a fixed step) a notch.
 *
 * A mouse wheel sends whole notches, 1.0 a click at the default sensitivity. A controller's right stick under
 * Controlify's cursor sends fractions every frame instead (about 0.05 to 0.4), and so do trackpads and a wheel
 * sensitivity under 1. Truncated one at a time those are all 0, and the list never moves. Carried, they add up to rows:
 * about one a tick with the stick pushed all the way. A change of direction drops the old carry, so a list never keeps
 * drifting the way it was going. A notched wheel scrolls exactly as it did.
 */
class ScrollNotches {

    private var carry = 0.0

    /** The whole notches in [delta] (positive = up, as the wheel reports it). The fraction is kept for the next call. */
    fun take(delta: Double): Int {
        if (delta == 0.0 || delta.isNaN()) return 0
        if (carry != 0.0 && (carry > 0.0) != (delta > 0.0)) carry = 0.0
        carry += delta
        val whole = carry.toInt()
        carry -= whole
        return whole
    }
}
