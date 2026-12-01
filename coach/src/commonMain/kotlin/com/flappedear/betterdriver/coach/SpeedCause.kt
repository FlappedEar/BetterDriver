package com.flappedear.betterdriver.coach

import com.flappedear.betterdriver.timing.gear.Gearbox
import com.flappedear.betterdriver.timing.steering.SteerAdvice

/**
 * What to change for more apex speed at [corner] ([Advice.CarrySpeed]) on a straight too short for
 * the km/h (FBBD-502, Arek 1 Dec 2026: "more speed" alone is no cue; the speed comes from the exit and
 * the gear): what [pass] did differently from [target], as data shows it. First a lower gear: the line
 * plan's ([gearChange]) or the one [target] was in at its slowest point ([targetGear]); then the
 * throttle back on earlier ([pickupChange]); then straightening earlier ([steerChange]). Null when
 * none of them shows.
 */
fun speedCause(
    pass: CornerPass,
    target: CornerPass,
    corner: Corner,
    plannedGear: Int? = null,
    gearbox: Gearbox? = null,
): Advice? {
    if (pass.timeMicros - target.timeMicros < MinLossMicros) return null
    val gear = gearChange(pass, plannedGear, gearbox) ?: targetGear(pass, target, gearbox)
    val pickup = pickupChange(pass, target)?.takeIf { it > 0 }
    val open = steerChange(pass, target, corner).firstOrNull { it is SteerAdvice.OpenEarlier }
    return gear?.let { Advice.Gear(it) }
        ?: pickup?.let { Advice.Throttle(it, afterApex = pickupAfterApex(target)) }
        ?: open?.let { Advice.Steer(it) }
}

/**
 * The gear [target] was in at its slowest point by [gearbox], when lower than [pass]'s there (Arek,
 * 1 Dec 2026: "a może niższy bieg?"); null without the engine speed on both.
 */
fun targetGear(pass: CornerPass, target: CornerPass, gearbox: Gearbox?): Int? {
    fun gearOf(p: CornerPass) = p.apexRpm?.let { gearbox?.gearAt(it, p.minKmh / KmhPerMps) }
    val now = gearOf(pass) ?: return null
    return gearOf(target)?.takeIf { it < now }
}

private const val KmhPerMps = 3.6
