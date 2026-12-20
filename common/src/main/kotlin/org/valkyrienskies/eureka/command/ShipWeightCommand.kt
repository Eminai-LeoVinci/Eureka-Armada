package org.valkyrienskies.eureka.command

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.context.CommandContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import net.minecraft.ChatFormatting
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands.argument
import net.minecraft.commands.Commands.literal
import net.minecraft.network.chat.Component
import org.valkyrienskies.core.api.ships.LoadedServerShip
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.ship.EurekaShipControl
import org.valkyrienskies.eureka.util.BuoyancyMath
import org.valkyrienskies.mod.common.command.arguments.ShipArgument

/**
 * "/vs get-ship-weight <ship> <floater|balloon>" -- prints the ship's mass and how many floaters
 * (to float on water) or balloons (to lift off the ground) the ship needs, next to how many are
 * currently placed on it. Thresholds are computed from the LIVE EurekaConfig values, so packs that
 * rebalance massPerBalloon / floaterBuoyantFactorPerKg get matching numbers.
 *
 * Registered from the platform initializer onto the server dispatcher; Brigadier merges the "vs"
 * literal into VS2's existing /vs root, and VS2's vs_command_passthrough mixin forwards this
 * server-only subcommand from the client. Lives in Eureka rather than VSCommands because the math
 * reads EurekaConfig.
 *
 * The balloon count is sized for a real ASCEND, not just neutral hover: hovering needs
 * balloons * (massPerBalloon * g * balloonLiftMultiplier) >= mass * g, but climbing needs surplus lift
 * over that, so the count is the hover count scaled by (1 + assemblerBalloonAscendRate / g) -- matching
 * what EurekaAssembler builds. The floater thresholds come
 * from how EurekaShipControl.physTick feeds floaters into the core buoyantFactor, which scales the water her
 * solid blocks displace -- so wood, at half the density of water, floats her on its own, and (0.1.4) once an
 * assembly has measured her blocks (BuoyancyMath.FloatPlan) the counts below are only what they fall short of.
 * Before that, the old mass-only counts: each unpowered floater ADDS min(floaterBuoyantFactorPerKg / mass,
 * 15 * maxFloaterBuoyantFactor). The ship settles where the still-submerged hull fraction balances
 * its weight, so the FACTOR sets the RIDE HEIGHT: added factor 1.0 (= mass /
 * floaterBuoyantFactorPerKg floaters, Eureka's per-kg design point) only STOPS THE SINKING -- the
 * ship rides awash with a flooded interior. Riding high and dry takes several times that, so the
 * command reports both counts (see AFLOAT_ADDED_FACTOR / DRY_ADDED_FACTOR).
 *
 * Placed counts are read off the EurekaShipControl attachment -- the exact counters the physics
 * consumes -- rather than rescanning blocks. The floater counter is stored as unpowered-equivalent
 * fifteenths (a redstone-powered floater counts for less), so a fractional readout means some
 * floaters are weakened.
 *
 * Both counts include the server's floater and balloon boosts (12-08 request): every few floaters or balloons
 * aboard add a share to what all of them lift, so a big hull needs fewer than her weight alone says. BuoyancyMath
 * finds the fewest that reach each target against the very lift the physics applies, and a gray line under the
 * count says what the boost gives this ship.
 */
object ShipWeightCommand {

    // The thresholds themselves live in BuoyancyMath, shared with the Auto-Shipwright that does the fitting
    // and the helm's "now +N%" readout. They used to be duplicated here, which meant a change to one could
    // leave this command confidently reporting a number the fill would never actually place.

    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            literal("vs").then(
                literal("get-ship-weight").then(
                    argument("ship", ShipArgument.ships())
                        .then(literal("floater").executes { getShipWeight(it, floater = true) })
                        .then(literal("balloon").executes { getShipWeight(it, floater = false) })
                )
            )
        )
    }

    private fun getShipWeight(ctx: CommandContext<CommandSourceStack>, floater: Boolean): Int {
        val ship = ShipArgument.getShip(ctx, "ship")
        if (ship !is LoadedServerShip) {
            ctx.source.sendFailure(
                Component.literal("Ship '${ship.slug}' is not loaded -- get closer to it and try again.")
            )
            return 0
        }

        val mass = ship.inertiaData.mass
        val cfg = EurekaConfig.SERVER
        val control = ship.getAttachment(EurekaShipControl::class.java)
        val slug = ship.slug ?: "unnamed ship"

        val msg = Component.literal("Ship '$slug' weighs ${fmtKg(mass)}").withStyle(ChatFormatting.WHITE)
        if (floater) {
            // Per unpowered floater BLOCK (the attachment counter stores fifteenths of this).
            val perFloater = BuoyancyMath.perFloater(mass)
            if (perFloater <= 0.0) {
                ctx.source.sendFailure(
                    Component.literal(
                        "Floaters provide no buoyancy with the current config " +
                            "(floaterBuoyantFactorPerKg = ${cfg.floaterBuoyantFactorPerKg})."
                    )
                )
                return 0
            }
            // (0.1.4) Once a 0.1.4 assembly has measured her blocks, what they float her on is counted first
            // (BuoyancyMath.FloatPlan): afloat is what keeps her deck dry, dry what sets her at the Auto-Shipwright's waterline.
            val floatVolume = control?.floatVolume ?: -1.0
            val floodVolume = control?.floodVolume ?: -1.0
            val afloat = if (floodVolume > 0.0) BuoyancyMath.floatersToStayAfloat(mass, floodVolume)
            else BuoyancyMath.afloatFloaters(mass)
            val dry = if (floatVolume > 0.0) maxOf(1, BuoyancyMath.floatersForVolume(mass, floatVolume), afloat)
            else maxOf(BuoyancyMath.recommendedFloaters(mass), afloat)
            val units = control?.floaters ?: 0
            val effective = units / 15.0 // placed floaters in unpowered-equivalents

            msg.append(newline())
            msg.append(
                Component.literal(
                    if (floodVolume > 0.0) "Floaters to keep her deck dry: ${fmtInt(afloat)} -- her own blocks carry the rest"
                    else "Floaters to stay afloat: ${fmtInt(afloat)} -- rides low, interior may flood"
                )
                    .withStyle(ChatFormatting.AQUA)
            )
            msg.append(newline())
            msg.append(
                Component.literal(
                    if (floatVolume > 0.0) "Floaters for the Auto-Shipwright's waterline: ${fmtInt(dry)}"
                    else "Floaters to ride high and dry: ${fmtInt(dry)}"
                )
                    .withStyle(ChatFormatting.AQUA)
            )

            val placed = StringBuilder("Floaters on ship: ")
            if (units % 15 == 0) {
                placed.append(fmtInt(units / 15))
            } else {
                placed.append("%.1f".format(effective)).append(" (some are redstone-weakened)")
            }
            val color = when {
                effective >= dry -> {
                    placed.append(" -- enough to ride dry!")
                    ChatFormatting.GREEN
                }
                effective >= afloat -> {
                    placed.append(
                        " -- stays afloat but rides low; " +
                            "${fmtInt(ceil(dry - effective).toInt())} more to ride dry"
                    )
                    ChatFormatting.YELLOW
                }
                else -> {
                    placed.append(
                        " -- will sink! need ${fmtInt(ceil(afloat - effective).toInt())} more to stay afloat"
                    )
                    ChatFormatting.RED
                }
            }
            msg.append(newline())
            msg.append(Component.literal(placed.toString()).withStyle(color))
            val floaterBoost = BuoyancyMath.floaterBoost(units)
            boostNote("Floater", "floaters", cfg.floatersPerBoostStep, cfg.floaterBoostPerStep, floaterBoost)?.let {
                msg.append(newline()).append(it)
            }
            // (CP5 review) A hybrid whose balloons can carry her, boost included, rides at her dry draft once she
            // has landed on the water however few her floaters: with her flight off the balloons make up what they
            // fall short of it (BuoyancyMath.balloonFloat). The counts above are still her floaters' alone, so the
            // hint says that, rather than to add floaters to sit higher. An engine cap is only flagged.
            val balloons = control?.balloons ?: 0
            val carried = units > 0 && balloons > 0 && BuoyancyMath.balloonLift(balloons) >= mass
            val hint = if (carried) {
                "Hybrid: her balloons can carry her" +
                    (if (cfg.maxBalloonsPerEngine > 0) " (engine power permitting)" else "") +
                    ", so once she lands on the water they make up any floater shortfall and she rides dry. " +
                    "The counts above are for her floaters alone."
            } else {
                "Ride height scales with floater count -- add more to sit higher."
            }
            msg.append(newline())
            msg.append(Component.literal(hint).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC))
        } else {
            val liftPerBalloon = BuoyancyMath.liftPerBalloon() // kg of ship per balloon
            if (liftPerBalloon <= 0.0) {
                ctx.source.sendFailure(
                    Component.literal(
                        "Balloons provide no lift with the current config (massPerBalloon = " +
                            "${cfg.massPerBalloon}, balloonLiftMultiplier = ${cfg.balloonLiftMultiplier})."
                    )
                )
                return 0
            }
            // Sized for a target climb speed, not neutral hover, so this count is what the Auto-Shipwright
            // would fit and "enough" means the ship can actually ascend rather than merely hover.
            val needed = BuoyancyMath.recommendedBalloons(mass)
            val balloons = control?.balloons ?: 0

            msg.append(newline())
            msg.append(
                Component.literal("Balloons needed to ascend: ${fmtInt(needed)} (each lifts ${fmtKg(liftPerBalloon)})")
                    .withStyle(ChatFormatting.AQUA)
            )
            val enough = balloons >= needed
            msg.append(newline())
            msg.append(
                Component.literal(
                    "Balloons on ship: ${fmtInt(balloons)}" +
                        if (enough) " -- enough to ascend!" else " -- need ${fmtInt(needed - balloons)} more"
                ).withStyle(if (enough) ChatFormatting.GREEN else ChatFormatting.YELLOW)
            )
            val balloonBoost = BuoyancyMath.balloonBoost(balloons)
            boostNote("Balloon", "balloons", cfg.balloonsPerBoostStep, cfg.balloonBoostPerStep, balloonBoost)?.let {
                msg.append(newline()).append(it)
            }
            if (cfg.maxBalloonsPerEngine > 0) {
                msg.append(newline())
                msg.append(
                    Component.literal(
                        "Note: maxBalloonsPerEngine = ${cfg.maxBalloonsPerEngine} -- lift is also limited by engine power."
                    ).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
                )
            }
        }

        // Floaters/balloons only act in EurekaShipControl.physTick, which bails without a helm.
        if (control == null || control.helms < 1) {
            msg.append(newline())
            msg.append(
                Component.literal("Note: this ship has no helm -- floaters and balloons only work on helm-assembled ships.")
                    .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
            )
        }

        ctx.source.sendSuccess({ msg }, false)
        return 1
    }

    private fun newline() = Component.literal("\n")
    private fun fmtInt(v: Int) = String.format("%,d", v)
    private fun fmtKg(v: Double) = String.format("%,.0f kg", v)

    /**
     * A gray line on the server's floater or balloon boost (12-08 request), or null while it is off: how it steps,
     * and what it adds to this ship's own [plural] at [now], her boost multiplier. The counts above include it. Its
     * percentages print through BuoyancyMath.fmtPct, as the Auto-Shipwright's summary does, so the two readouts always
     * agree (12-08 review).
     */
    private fun boostNote(label: String, plural: String, perStep: Int, gain: Double, now: Double): Component? {
        if (perStep <= 0 || gain <= 0.0) return null
        val here = if (now > 1.0) "+" + BuoyancyMath.fmtPct(now - 1.0) + " on this ship" else "none yet on this ship"
        return Component.literal(
            label + " boost (in the counts above): every " + fmtInt(perStep) + " " + plural + " add " +
                BuoyancyMath.fmtPct(gain) + " to all their lift; " + here
        ).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
    }
}
