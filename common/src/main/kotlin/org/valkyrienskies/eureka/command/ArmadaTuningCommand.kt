package org.valkyrienskies.eureka.command

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import net.minecraft.ChatFormatting
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands.argument
import net.minecraft.commands.Commands.literal
import net.minecraft.network.chat.Component
import net.minecraft.server.permissions.Permissions
import org.valkyrienskies.eureka.EurekaConfig
import org.valkyrienskies.eureka.EurekaConfigLoader
import org.valkyrienskies.eureka.item.ChanceSpec
import org.valkyrienskies.eureka.ship.KelpMowerMode
import org.valkyrienskies.eureka.ship.ShipPlantMower
import org.valkyrienskies.mod.common.config.VSGameConfig
import org.valkyrienskies.mod.util.logger
import kotlin.reflect.KMutableProperty0

/**
 * "/armada cannons ...", "/armada cannonballs ..." and "/armada waves ..." -- live gunnery and ocean-swell tuning
 * from chat. Also "/armada shipwright ...", "/armada bottles ..." and (0.1.4) "/armada kelp-mower ...".
 *
 * Every leaf is a GET when bare and a SET with a value. A SET writes the live [EurekaConfig.SERVER]
 * singleton -- each firing site reads the config per shot, so the next shot obeys -- and then persists it
 * with [EurekaConfigLoader.save], so a tuned battle survives a restart. No clamps beyond type sanity on
 * purpose: a one-hour reload and a per-tick reload are both legitimate answers here (the runtime already
 * floors reload at one tick), and the damage ladders take whatever ladder the operator writes.
 *
 * Gated at gamemaster level on the `cannons`/`cannonballs` literals rather than the root: these rewrite
 * the server's config file, where the root's bind/list/route siblings stay open to everyone.
 *
 * Registered as its own "armada" literal; Brigadier merges it with
 * [org.valkyrienskies.eureka.armada.ArmadaCommand]'s and PathCommand's roots. It must never gain a
 * CLIENT-side "armada" root -- see the registration note in EurekaModFabric.
 */
object ArmadaTuningCommand {

    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        dispatcher.register(
            literal("armada")
                .then(cannons())
                .then(cannonballs())
                .then(waves())
                .then(shipwright())
                .then(bottles())
                .then(kelpMower())
        )
    }

    /**
     * (0.1.4) /armada kelp-mower [on|off|occlude]: what a moving ship does to the plants her hull passes through
     * ([ShipPlantMower], the kelpMower setting). on cuts kelp, cactus and sugar cane, off cuts nothing, occlude cuts
     * cactus and sugar cane and leaves kelp and seagrass for clients to hide inside her dry air. Saved to the config,
     * read by the mower on its next tick, and sent to every player at once, since clients draw the occlude mode.
     */
    private fun kelpMower(): LiteralArgumentBuilder<CommandSourceStack> {
        val cfg = EurekaConfig.SERVER
        fun shown(mode: KelpMowerMode) = when (mode) {
            KelpMowerMode.ON -> "on (ships cut kelp, cactus and sugar cane)"
            KelpMowerMode.OFF -> "off (ships cut no plants)"
            KelpMowerMode.OCCLUDE -> "occlude (kelp and seagrass are hidden inside a ship's dry air, cactus and sugar cane are cut)"
        }
        val node = literal("kelp-mower")
            .requires { gate(it) }
            .executes { show(it, "kelp-mower", shown(cfg.kelpMower)) }
        for (mode in KelpMowerMode.entries) {
            node.then(
                literal(mode.word).executes { ctx ->
                    val result = store(ctx, "kelp-mower", { cfg.kelpMower = mode }, shown(mode))
                    ShipPlantMower.broadcastMode(ctx.source.server)
                    result
                }
            )
        }
        return node
    }

    /**
     * /armada bottles return-seconds [seconds]: how long a thrown Ship Bottle has to get home before it appears in
     * its thrower's inventory. -1 never runs out, 0 is at once. Saved to the config, and read by every bottle in
     * the air on its next tick.
     */
    private fun bottles(): LiteralArgumentBuilder<CommandSourceStack> {
        val cfg = EurekaConfig.SERVER
        fun shown(seconds: Int) = when {
            seconds < 0 -> "-1 (never runs out)"
            seconds == 0 -> "0 (straight to the inventory)"
            else -> "$seconds s"
        }
        return literal("bottles")
            .requires { gate(it) }
            .then(
                literal("return-seconds")
                    .executes { show(it, "bottle return-seconds", shown(cfg.shipBottleReturnSeconds)) }
                    .then(
                        argument("seconds", IntegerArgumentType.integer(-1)).executes { ctx ->
                            val value = IntegerArgumentType.getInteger(ctx, "seconds")
                            store(ctx, "bottle return-seconds", { cfg.shipBottleReturnSeconds = value }, shown(value))
                        }
                    )
            )
    }

    /**
     * (12-13) /armada shipwright bench menu|blueprint [on|off] and /armada shipwright villager [on|off]: whether a
     * Shipwright's Bench opens the plans by itself (menu), whether it takes blueprints and Hearts of the Sea by
     * itself (blueprint), and whether a shipwright villager answers at all. Saved to the config.
     */
    private fun shipwright(): LiteralArgumentBuilder<CommandSourceStack> {
        val cfg = EurekaConfig.SERVER
        fun onOff(v: Boolean) = if (v) "on" else "off"
        return literal("shipwright")
            .requires { gate(it) }
            .then(
                literal("bench")
                    .executes {
                        show(it, "shipwright bench menu", onOff(cfg.shipwrightBenchAccess))
                        show(it, "shipwright bench blueprint", onOff(cfg.shipwrightBenchOffering))
                    }
                    .then(
                        literal("menu")
                            .executes { show(it, "shipwright bench menu", onOff(cfg.shipwrightBenchAccess)) }
                            .then(literal("on").executes { store(it, "shipwright bench menu", { cfg.shipwrightBenchAccess = true }, "on") })
                            .then(literal("off").executes { store(it, "shipwright bench menu", { cfg.shipwrightBenchAccess = false }, "off") })
                    )
                    .then(
                        literal("blueprint")
                            .executes { show(it, "shipwright bench blueprint", onOff(cfg.shipwrightBenchOffering)) }
                            .then(literal("on").executes { store(it, "shipwright bench blueprint", { cfg.shipwrightBenchOffering = true }, "on") })
                            .then(literal("off").executes { store(it, "shipwright bench blueprint", { cfg.shipwrightBenchOffering = false }, "off") })
                    )
            )
            .then(
                literal("villager")
                    .executes { show(it, "shipwright villager", onOff(cfg.shipwrightVillagerAccess)) }
                    .then(literal("on").executes { store(it, "shipwright villager", { cfg.shipwrightVillagerAccess = true }, "on") })
                    .then(literal("off").executes { store(it, "shipwright villager", { cfg.shipwrightVillagerAccess = false }, "off") })
            )
    }

    /** The one line that differs between the 1.21.11 and 1.21.1 trees. */
    private fun gate(src: CommandSourceStack): Boolean =
        src.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)

    // region Node builders -- GET when bare, SET-and-save with a value

    private fun store(ctx: CommandContext<CommandSourceStack>, label: String, write: () -> Unit, shown: String): Int {
        write()
        EurekaConfigLoader.save()
        ctx.source.sendSuccess({ Component.literal("$label = $shown").withStyle(ChatFormatting.GREEN) }, true)
        return 1
    }

    private fun show(ctx: CommandContext<CommandSourceStack>, label: String, shown: String): Int {
        ctx.source.sendSuccess({ Component.literal("$label = $shown").withStyle(ChatFormatting.AQUA) }, false)
        return 1
    }

    private fun doubleNode(word: String, label: String, unit: String, prop: KMutableProperty0<Double>):
        LiteralArgumentBuilder<CommandSourceStack> =
        literal(word)
            .executes { show(it, label, "${prop.get()} $unit") }
            .then(
                argument("value", DoubleArgumentType.doubleArg(0.0)).executes { ctx ->
                    val value = DoubleArgumentType.getDouble(ctx, "value")
                    store(ctx, label, { prop.set(value) }, "$value $unit")
                }
            )

    private fun intNode(word: String, label: String, unit: String, prop: KMutableProperty0<Int>):
        LiteralArgumentBuilder<CommandSourceStack> =
        literal(word)
            .executes { show(it, label, "${prop.get()} $unit") }
            .then(
                argument("value", IntegerArgumentType.integer(0)).executes { ctx ->
                    val value = IntegerArgumentType.getInteger(ctx, "value")
                    store(ctx, label, { prop.set(value) }, "$value $unit")
                }
            )

    /**
     * A percent-ladder field ("80,70,50"). greedyString so no quoting is needed. [ChanceSpec.parse] cannot
     * reject -- it drops what it cannot read -- so a malformed entry is stored as written and WARNED about,
     * matching the config file's own lenient philosophy.
     */
    private fun chancesNode(word: String, label: String, meaning: String, prop: KMutableProperty0<String>):
        LiteralArgumentBuilder<CommandSourceStack> =
        literal(word)
            .executes { show(it, label, "\"${prop.get()}\" -> ${ChanceSpec.parse(prop.get()).size} $meaning") }
            .then(
                argument("spec", StringArgumentType.greedyString()).executes { ctx ->
                    val spec = StringArgumentType.getString(ctx, "spec")
                    val result = store(
                        ctx, label, { prop.set(spec) },
                        "\"$spec\" -> ${ChanceSpec.parse(spec).size} $meaning"
                    )
                    val tokens = spec.split(',', ';').count { it.isNotBlank() }
                    val parsed = ChanceSpec.parse(spec).size
                    if (parsed < tokens) {
                        ctx.source.sendSuccess({
                            Component.literal("${tokens - parsed} of $tokens entries were not numbers and will be ignored.")
                                .withStyle(ChatFormatting.YELLOW)
                        }, false)
                    }
                    result
                }
            )

    /** (0.1.5) A per-level list of plain numbers ("6,11,16"), level I first. Stored as written, warned about like [chancesNode]. */
    private fun levelsNode(word: String, label: String, unit: String, prop: KMutableProperty0<String>):
        LiteralArgumentBuilder<CommandSourceStack> =
        literal(word)
            .executes { show(it, label, "\"${prop.get()}\" $unit, level I first") }
            .then(
                argument("spec", StringArgumentType.greedyString()).executes { ctx ->
                    val spec = StringArgumentType.getString(ctx, "spec")
                    val result = store(ctx, label, { prop.set(spec) }, "\"$spec\" $unit, level I first")
                    val bad = spec.split(',', ';').count { it.isNotBlank() && it.trim().toDoubleOrNull() == null }
                    if (bad > 0) {
                        ctx.source.sendSuccess({
                            Component.literal("$bad of the entries were not numbers and will be ignored.")
                                .withStyle(ChatFormatting.YELLOW)
                        }, false)
                    }
                    result
                }
            )

    /** One node covering a per-powder-charge triple, plus "all" to sweep the three at once. */
    private fun chargeNode(name: String, unit: String, charges: List<Pair<String, KMutableProperty0<Double>>>):
        LiteralArgumentBuilder<CommandSourceStack> {
        val node = literal(name)
        for ((chargeLabel, prop) in charges) {
            node.then(doubleNode(chargeLabel, "$name $chargeLabel", unit, prop))
        }
        node.then(
            literal("all")
                .executes { ctx ->
                    show(ctx, name, charges.joinToString("  ") { "${it.first}=${it.second.get()}" } + " $unit")
                }
                .then(
                    argument("value", DoubleArgumentType.doubleArg(0.0)).executes { ctx ->
                        val value = DoubleArgumentType.getDouble(ctx, "value")
                        store(ctx, "$name 1x/2x/3x", { charges.forEach { it.second.set(value) } }, "$value $unit")
                    }
                )
        )
        return node
    }

    // endregion

    // region /armada cannons

    private fun cannons(): LiteralArgumentBuilder<CommandSourceStack> {
        val cfg = EurekaConfig.SERVER
        return literal("cannons")
            .requires { gate(it) }
            .executes { cannonsInfo(it) }
            .then(literal("info").executes { cannonsInfo(it) })
            .then(
                chargeNode(
                    "reload", "s",
                    listOf(
                        "1x" to cfg::cannonReloadSeconds1x,
                        "2x" to cfg::cannonReloadSeconds2x,
                        "3x" to cfg::cannonReloadSeconds3x
                    )
                )
            )
            .then(
                chargeNode(
                    "speed", "blocks/tick",
                    listOf(
                        "1x" to cfg::cannonShotSpeed1x,
                        "2x" to cfg::cannonShotSpeed2x,
                        "3x" to cfg::cannonShotSpeed3x
                    )
                )
            )
            .then(
                chargeNode(
                    "gravity", "blocks/tick^2",
                    listOf(
                        "1x" to cfg::cannonShotGravity1x,
                        "2x" to cfg::cannonShotGravity2x,
                        "3x" to cfg::cannonShotGravity3x
                    )
                )
            )
            .then(
                chargeNode(
                    "drag", "kept/tick",
                    listOf(
                        "1x" to cfg::cannonShotDrag1x,
                        "2x" to cfg::cannonShotDrag2x,
                        "3x" to cfg::cannonShotDrag3x
                    )
                )
            )
            .then(
                literal("fire-at-will")
                    .then(doubleNode("crew", "fire-at-will crew", "s", cfg::cannonFireAtWillFireRateSeconds))
                    .then(doubleNode("pirate", "fire-at-will pirate", "s", cfg::pirateFireAtWillFireRateSeconds))
            )
            .then(doubleNode("max-flight-seconds", "max-flight-seconds", "s", cfg::cannonShotMaxFlightSeconds))
            .then(
                literal("voxy-lod")
                    .executes { show(it, "voxy-lod", if (cfg.cannonballVoxyLodUpdates) "on" else "off") }
                    .then(literal("on").executes { store(it, "voxy-lod", { cfg.cannonballVoxyLodUpdates = true }, "on") })
                    .then(literal("off").executes { store(it, "voxy-lod", { cfg.cannonballVoxyLodUpdates = false }, "off") })
            )
            .then(
                literal("chunk-loading")
                    .executes { show(it, "chunk-loading", if (cfg.cannonballChunkLoading) "on" else "off") }
                    .then(literal("on").executes { store(it, "chunk-loading", { cfg.cannonballChunkLoading = true }, "on") })
                    .then(literal("off").executes { store(it, "chunk-loading", { cfg.cannonballChunkLoading = false }, "off") })
            )
    }

    private fun cannonsInfo(ctx: CommandContext<CommandSourceStack>): Int {
        val cfg = EurekaConfig.SERVER
        val src = ctx.source
        src.sendSuccess({ Component.literal("Cannon tuning:").withStyle(ChatFormatting.GOLD) }, false)
        val lines = listOf(
            "reload 1x/2x/3x = ${cfg.cannonReloadSeconds1x}/${cfg.cannonReloadSeconds2x}/${cfg.cannonReloadSeconds3x} s",
            "speed 1x/2x/3x = ${cfg.cannonShotSpeed1x}/${cfg.cannonShotSpeed2x}/${cfg.cannonShotSpeed3x} blocks/tick",
            "gravity 1x/2x/3x = ${cfg.cannonShotGravity1x}/${cfg.cannonShotGravity2x}/${cfg.cannonShotGravity3x} blocks/tick^2",
            "drag 1x/2x/3x = ${cfg.cannonShotDrag1x}/${cfg.cannonShotDrag2x}/${cfg.cannonShotDrag3x} kept/tick",
            "fire-at-will crew = ${cfg.cannonFireAtWillFireRateSeconds} s, pirate = ${cfg.pirateFireAtWillFireRateSeconds} s",
            "max-flight-seconds = ${cfg.cannonShotMaxFlightSeconds} s",
            "voxy-lod = " + (if (cfg.cannonballVoxyLodUpdates) "on" else "off"),
            "chunk-loading = " + (if (cfg.cannonballChunkLoading) "on" else "off"),
            "render distance is client-side -- each player sets it with /vs cannonball-render-distance"
        )
        for (line in lines) src.sendSuccess({ Component.literal("  $line").withStyle(ChatFormatting.AQUA) }, false)
        return 1
    }

    // endregion

    // region /armada cannonballs

    private class Metal(
        val name: String,
        val guaranteed: KMutableProperty0<Int>,
        val chances: KMutableProperty0<String>,
        val incendiary: KMutableProperty0<Int>
    )

    private fun metals(): List<Metal> {
        val cfg = EurekaConfig.SERVER
        return listOf(
            Metal("copper", cfg::cannonballCopperGuaranteed, cfg::cannonballCopperExtraChances, cfg::cannonballCopperIncendiary),
            Metal("iron", cfg::cannonballIronGuaranteed, cfg::cannonballIronExtraChances, cfg::cannonballIronIncendiary),
            Metal("steel", cfg::cannonballSteelGuaranteed, cfg::cannonballSteelExtraChances, cfg::cannonballSteelIncendiary),
            Metal("gold", cfg::cannonballGoldGuaranteed, cfg::cannonballGoldExtraChances, cfg::cannonballGoldIncendiary),
            Metal("netherite", cfg::cannonballNetheriteGuaranteed, cfg::cannonballNetheriteExtraChances, cfg::cannonballNetheriteIncendiary)
        )
    }

    private fun cannonballs(): LiteralArgumentBuilder<CommandSourceStack> {
        val cfg = EurekaConfig.SERVER
        val root = literal("cannonballs")
            .requires { gate(it) }
            .executes { cannonballsInfo(it) }
            .then(literal("info").executes { cannonballsInfo(it) })
        for (metal in metals()) {
            root.then(
                literal(metal.name)
                    .then(intNode("guaranteed", "${metal.name} guaranteed", "blocks", metal.guaranteed))
                    .then(chancesNode("extra-chances", "${metal.name} extra-chances", "extra-block chances", metal.chances))
                    .then(intNode("incendiary", "${metal.name} incendiary", "fires", metal.incendiary))
            )
        }
        root.then(
            literal("explosive")
                .then(intNode("guaranteed", "explosive bonus guaranteed", "blocks", cfg::cannonExplosiveBonusGuaranteed))
                .then(chancesNode("chances", "explosive bonus chances", "bonus chances", cfg::cannonExplosiveBonusChances))
                .then(
                    literal("sphere")
                        .executes { show(it, "explosive sphere", if (cfg.cannonExplosiveBlastSphere) "on" else "off") }
                        .then(
                            literal("on")
                                .executes { store(it, "explosive sphere", { cfg.cannonExplosiveBlastSphere = true }, "on") }
                        )
                        .then(
                            literal("off")
                                .executes { store(it, "explosive sphere", { cfg.cannonExplosiveBlastSphere = false }, "off") }
                        )
                )
                .then(doubleNode("radius", "explosive blast radius", "blocks (0 = from the roll)", cfg::cannonExplosiveBlastRadius))
                .then(doubleNode("max-radius", "explosive max blast radius", "blocks", cfg::cannonExplosiveMaxBlastRadius))
        )
        root.then(
            literal("armor-piercing")
                .then(
                    chancesNode(
                        "strikes", "armor-piercing strikes", "strikes (list length = impacts)",
                        cfg::cannonArmorPiercingStrikePercents
                    )
                )
        )
        // (0.1.5) Emerald rounds and what their enchantments do. The per-level lists are plain numbers, level I first.
        root.then(
            literal("emerald")
                .then(intNode("guaranteed", "emerald guaranteed", "rungs made certain", cfg::cannonEmeraldBonusGuaranteed))
                .then(intNode("max-enchantments", "emerald max-enchantments", "per ball", cfg::emeraldCannonballMaxEnchantments))
                .then(intNode("homing-strength", "homing strength", "of 100", cfg::cannonEnchantHomingStrength))
                .then(doubleNode("homing-range", "homing range", "blocks", cfg::cannonEnchantHomingRange))
                .then(doubleNode("homing-high-angle", "homing high angle", "degrees up", cfg::cannonEnchantHomingHighAngle))
                .then(levelsNode("velocity-speed", "velocity speed", "% faster", cfg::cannonEnchantVelocitySpeedPercents))
                .then(levelsNode("velocity-drop", "velocity drop", "% of gravity and drag", cfg::cannonEnchantVelocityDropPercents))
                .then(doubleNode("velocity-range", "velocity range", "blocks", cfg::cannonEnchantVelocityRange))
                .then(levelsNode("incendiary-blocks", "incendiary blocks", "blocks lit", cfg::cannonEnchantIncendiaryBlocks))
                .then(levelsNode("incendiary-spread", "incendiary spread", "s", cfg::cannonEnchantIncendiarySpreadSeconds))
                .then(levelsNode("storm-strikes", "storm strikes", "bolts", cfg::cannonEnchantStormStrikes))
                .then(intNode("storm-fires", "storm fires", "blocks at most per bolt", cfg::cannonEnchantStormFires))
                .then(doubleNode("storm-damage", "storm damage", "points per bolt", cfg::cannonEnchantStormDamage))
                .then(doubleNode("freeze-seconds", "freeze", "s", cfg::cannonEnchantFreezeSeconds))
                .then(intNode("breach-bonus", "breach bonus", "blocks over explosive", cfg::cannonEnchantBreachBonusBlocks))
                .then(levelsNode("bomb-radius", "bomb radius", "blocks over explosive", cfg::cannonEnchantBombRadius))
                .then(doubleNode("boarding-damage", "boarding damage", "points", cfg::cannonEnchantBoardingDamage))
                .then(doubleNode("boarding-shield", "boarding shield", "s", cfg::cannonEnchantBoardingShieldSeconds))
                .then(doubleNode("boarding-gunner", "boarding gunner's stay", "s", cfg::cannonEnchantBoardingGunnerSeconds))
                .then(levelsNode("windburst-range", "windburst range", "blocks", cfg::cannonEnchantWindburstRange))
                .then(levelsNode("windburst-lift", "windburst lift", "blocks up", cfg::cannonEnchantWindburstLift))
                .then(levelsNode("windburst-throw", "windburst throw", "blocks away", cfg::cannonEnchantWindburstThrow))
                .then(doubleNode("windburst-edge", "windburst edge", "% left at the edge", cfg::cannonEnchantWindburstEdgePercent))
        )
        root.then(
            literal("fire")
                .then(
                    literal("spreads")
                        .executes { show(it, "fire spreads", "${cfg.shipFireSpreads}") }
                        .then(
                            argument("value", BoolArgumentType.bool()).executes { ctx ->
                                val value = BoolArgumentType.getBool(ctx, "value")
                                val result = store(ctx, "fire spreads", { cfg.shipFireSpreads = value }, "$value")
                                if (value) {
                                    ctx.source.sendSuccess({
                                        Component.literal("While fire spreads, the fire watch stands down -- crews will not douse it.")
                                            .withStyle(ChatFormatting.YELLOW)
                                    }, false)
                                }
                                result
                            }
                        )
                )
                .then(doubleNode("burn-min", "fire burn-min", "s", cfg::shipFireBurnSecondsMin))
                .then(doubleNode("burn-max", "fire burn-max", "s", cfg::shipFireBurnSecondsMax))
                .then(doubleNode("watch-horizontal", "fire watch-horizontal", "blocks", cfg::fireWatchHorizontalBlocks))
                .then(doubleNode("watch-vertical", "fire watch-vertical", "blocks", cfg::fireWatchVerticalBlocks))
                .then(doubleNode("watch-douse", "fire watch-douse", "blocks", cfg::fireWatchDouseBlocks))
                .then(doubleNode("watch-rest", "fire watch-rest", "s", cfg::fireWatchRestSeconds))
        )
        return root
    }

    private fun cannonballsInfo(ctx: CommandContext<CommandSourceStack>): Int {
        val cfg = EurekaConfig.SERVER
        val src = ctx.source
        src.sendSuccess({ Component.literal("Cannonball tuning:").withStyle(ChatFormatting.GOLD) }, false)
        val lines = ArrayList<String>()
        for (metal in metals()) {
            lines.add(
                "${metal.name}: guaranteed ${metal.guaranteed.get()}, extra \"${metal.chances.get()}\", " +
                    "incendiary ${metal.incendiary.get()}"
            )
        }
        lines.add(
            "explosive bonus: guaranteed ${cfg.cannonExplosiveBonusGuaranteed}, " +
                "chances \"${cfg.cannonExplosiveBonusChances}\""
        )
        lines.add(
            "explosive blast: sphere ${if (cfg.cannonExplosiveBlastSphere) "on" else "off"}, " +
                "radius ${if (cfg.cannonExplosiveBlastRadius > 0.0) "${cfg.cannonExplosiveBlastRadius}" else "from the roll"}, " +
                "max ${cfg.cannonExplosiveMaxBlastRadius}"
        )
        lines.add("armor-piercing strikes: \"${cfg.cannonArmorPiercingStrikePercents}\"")
        lines.add(
            "emerald: ${cfg.cannonEmeraldBonusGuaranteed} certain, up to ${cfg.emeraldCannonballMaxEnchantments} enchantments; " +
                "homing ${cfg.cannonEnchantHomingStrength} of 100 within ${cfg.cannonEnchantHomingRange}, " +
                "over the top from ${cfg.cannonEnchantHomingHighAngle} degrees; " +
                "velocity +${cfg.cannonEnchantVelocitySpeedPercents}%, drop ${cfg.cannonEnchantVelocityDropPercents}%, " +
                "range ${cfg.cannonEnchantVelocityRange}"
        )
        lines.add(
            "emerald: incendiary ${cfg.cannonEnchantIncendiaryBlocks} blocks, spread ${cfg.cannonEnchantIncendiarySpreadSeconds} s; " +
                "storm ${cfg.cannonEnchantStormStrikes} bolts, 1-${cfg.cannonEnchantStormFires} fires, ${cfg.cannonEnchantStormDamage} damage; " +
                "freeze ${cfg.cannonEnchantFreezeSeconds} s; breach +${cfg.cannonEnchantBreachBonusBlocks} blocks; " +
                "bomb +${cfg.cannonEnchantBombRadius} radius"
        )
        lines.add(
            "emerald: boarding ${cfg.cannonEnchantBoardingDamage} damage, ${cfg.cannonEnchantBoardingShieldSeconds} s shield, " +
                "a gunner stays ${cfg.cannonEnchantBoardingGunnerSeconds} s; windburst within ${cfg.cannonEnchantWindburstRange}, " +
                "up ${cfg.cannonEnchantWindburstLift}, away ${cfg.cannonEnchantWindburstThrow}, " +
                "${cfg.cannonEnchantWindburstEdgePercent}% at the edge"
        )
        lines.add(
            "fire: spreads ${cfg.shipFireSpreads}, burn ${cfg.shipFireBurnSecondsMin}-${cfg.shipFireBurnSecondsMax} s, " +
                "watch ${cfg.fireWatchHorizontalBlocks}x${cfg.fireWatchVerticalBlocks} douse ${cfg.fireWatchDouseBlocks} " +
                "rest ${cfg.fireWatchRestSeconds} s"
        )
        for (line in lines) src.sendSuccess({ Component.literal("  $line").withStyle(ChatFormatting.AQUA) }, false)
        return 1
    }

    // endregion

    // region /armada waves

    // The wave bob lives in our VS2 build on 1.21.x, so these edit VS2's live Ocean Waves server config (the
    // physics tick reads it every tick) and write the value back to VS2's own config file.

    private fun waves(): LiteralArgumentBuilder<CommandSourceStack> {
        val cfg = VSGameConfig.SERVER.OceanWaves
        return literal("waves")
            .requires { gate(it) }
            .executes { wavesInfo(it) }
            .then(literal("info").executes { wavesInfo(it) })
            .then(literal("on").executes { storeWave(it, "waves", "enableWaveBuoyancy", true, "on") { cfg.enableWaveBuoyancy = true } })
            .then(literal("off").executes { storeWave(it, "waves", "enableWaveBuoyancy", false, "off") { cfg.enableWaveBuoyancy = false } })
            .then(waveDouble("height", "wave height", "blocks", "waveHeight", cfg::waveHeight))
            .then(waveDouble("speed", "wave speed", "x", "waveSpeed", cfg::waveSpeed))
            .then(waveDouble("scale", "wave scale", "x", "horizontalScale", cfg::horizontalScale))
            .then(waveDouble("stiffness", "wave stiffness", "", "stiffness", cfg::stiffness))
            .then(waveDouble("damping", "wave damping", "", "damping", cfg::damping))
            .then(waveInt("grid", "wave sample grid", "per side", "sampleGrid", cfg::sampleGrid))
            .then(waveInt("iterations", "wave iterations", "", "iterations", cfg::iterations))
            .then(waveDouble("phase", "wave phase", "s", "phaseOffset", cfg::phaseOffset))
    }

    private fun wavesInfo(ctx: CommandContext<CommandSourceStack>): Int {
        val cfg = VSGameConfig.SERVER.OceanWaves
        val src = ctx.source
        src.sendSuccess({ Component.literal("Ocean waves:").withStyle(ChatFormatting.GOLD) }, false)
        val lines = listOf(
            "waves = " + (if (cfg.enableWaveBuoyancy) "on" else "off"),
            "height = ${cfg.waveHeight} blocks, speed = ${cfg.waveSpeed}x, scale = ${cfg.horizontalScale}x",
            "stiffness = ${cfg.stiffness}, damping = ${cfg.damping}",
            "grid = ${cfg.sampleGrid} per side, iterations = ${cfg.iterations}, phase = ${cfg.phaseOffset} s",
            "height, speed, scale and iterations must match the shader's VS2 Ocean Swells settings"
        )
        for (line in lines) src.sendSuccess({ Component.literal("  $line").withStyle(ChatFormatting.AQUA) }, false)
        return 1
    }

    private fun waveDouble(word: String, label: String, unit: String, key: String, prop: KMutableProperty0<Double>):
        LiteralArgumentBuilder<CommandSourceStack> =
        literal(word)
            .executes { show(it, label, "${prop.get()} $unit") }
            .then(
                argument("value", DoubleArgumentType.doubleArg(0.0)).executes { ctx ->
                    val value = DoubleArgumentType.getDouble(ctx, "value")
                    storeWave(ctx, label, key, value, "$value $unit") { prop.set(value) }
                }
            )

    private fun waveInt(word: String, label: String, unit: String, key: String, prop: KMutableProperty0<Int>):
        LiteralArgumentBuilder<CommandSourceStack> =
        literal(word)
            .executes { show(it, label, "${prop.get()} $unit") }
            .then(
                argument("value", IntegerArgumentType.integer(1)).executes { ctx ->
                    val value = IntegerArgumentType.getInteger(ctx, "value")
                    storeWave(ctx, label, key, value, "$value $unit") { prop.set(value) }
                }
            )

    private fun storeWave(
        ctx: CommandContext<CommandSourceStack>, label: String, key: String, value: Any, shown: String, write: () -> Unit
    ): Int {
        write()
        saveWave(key, value)
        ctx.source.sendSuccess({ Component.literal("$label = $shown").withStyle(ChatFormatting.GREEN) }, true)
        return 1
    }

    /**
     * Writes one Ocean Waves value to VS2's server config file. VS2 keeps its config values in a name-keyed map of
     * NeoForge ConfigValues (the Forge Config API Port), which isn't on Armada's compile classpath, hence the
     * reflection. Only a value filed under "Ocean Waves" is written, so a same-named key elsewhere is never touched.
     * A failed save still leaves the live value set until the next restart.
     */
    private fun saveWave(key: String, value: Any) {
        try {
            val map = Class.forName("org.valkyrienskies.mod.common.config.VSConfigUpdater")
                .getMethod("getForgeConfigValuesMap").invoke(null) as Map<*, *>
            val entry = map[key] ?: return
            val path = entry.javaClass.getMethod("getPath").invoke(entry) as List<*>
            if (path.firstOrNull() != "Ocean Waves") return
            entry.javaClass.getMethod("set", Any::class.java).invoke(entry, value)
            entry.javaClass.getMethod("save").invoke(entry)
        } catch (e: Exception) {
            logger.warn("Couldn't save VS2 Ocean Waves '{}' to its config file", key, e)
        }
    }

    private val logger by logger()

    // endregion
}
