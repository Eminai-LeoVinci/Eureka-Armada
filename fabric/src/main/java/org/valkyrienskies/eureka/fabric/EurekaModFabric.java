package org.valkyrienskies.eureka.fabric;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.registry.FabricBrewingRecipeRegistryBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.client.renderer.entity.EntityRenderers;
import net.minecraft.client.renderer.entity.ThrownItemRenderer;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.valkyrienskies.eureka.EurekaBlockEntities;
import org.valkyrienskies.eureka.EurekaBlocks;
import org.valkyrienskies.eureka.EurekaConfig;
import org.valkyrienskies.eureka.fabric.mixin.client.MixinItemBlockRenderTypes;
import org.valkyrienskies.eureka.EurekaConfigLoader;
import org.valkyrienskies.eureka.EurekaEntities;
import org.valkyrienskies.eureka.ship.ShipCombat;
import org.valkyrienskies.eureka.bottle.BottleAnchors;
import org.valkyrienskies.eureka.bottle.ThrownShipBottle;
import org.valkyrienskies.eureka.crew.CrewOverboard;
import org.valkyrienskies.eureka.EurekaItems;
import org.valkyrienskies.eureka.EurekaMod;
import org.valkyrienskies.eureka.EurekaPotions;
import org.valkyrienskies.eureka.armada.ArmadaBindings;
import org.valkyrienskies.eureka.armada.ArmadaCommand;
import org.valkyrienskies.eureka.blockentity.renderer.CannonBlockEntityRenderer;
import org.valkyrienskies.eureka.blockentity.renderer.ShipHelmBlockEntityRenderer;
import org.valkyrienskies.eureka.blueprint.BlueprintPages;
import org.valkyrienskies.eureka.cannon.CannonShot;
import org.valkyrienskies.eureka.crew.CrewDuties;
import org.valkyrienskies.eureka.crew.FireAtWill;
import org.valkyrienskies.eureka.crew.FireBrigade;
import org.valkyrienskies.eureka.crew.GunStations;
import org.valkyrienskies.eureka.shipwright.ShipwrightTalk;
import org.valkyrienskies.eureka.crew.GunnerMounts;
import org.valkyrienskies.eureka.fabric.client.blueprint.BlueprintScreen;
import org.valkyrienskies.eureka.fabric.client.shipwright.ShipwrightScreen;
import org.valkyrienskies.eureka.shipwright.ShipwrightMenu;
import org.valkyrienskies.eureka.fabric.client.ArmadaPocketOccluder;
import org.valkyrienskies.eureka.fabric.client.SubAirWindowHook;
import org.valkyrienskies.eureka.fabric.client.PathHud;
import org.valkyrienskies.eureka.fabric.client.PathKeybinds;
import org.valkyrienskies.eureka.fabric.client.PathRenderer;
import org.valkyrienskies.eureka.follow.ShipFollows;
import org.valkyrienskies.eureka.path.ClientPathState;
import org.valkyrienskies.eureka.path.PathCommand;
import org.valkyrienskies.eureka.path.ShipPaths;
import org.valkyrienskies.eureka.client.EurekaSpeedHud;
import org.valkyrienskies.eureka.command.ArmadaTuningCommand;
import org.valkyrienskies.eureka.command.EurekaAssemblerCommand;
import org.valkyrienskies.eureka.command.PirateCommand;
import org.valkyrienskies.eureka.pirate.PirateGunnery;
import org.valkyrienskies.eureka.pirate.PirateShips;
import org.valkyrienskies.eureka.ship.ShipFoundering;
import org.valkyrienskies.eureka.ship.ShipMarine;
import org.valkyrienskies.eureka.ship.ShipPlantMower;
import org.valkyrienskies.eureka.ship.ShipWreck;
import org.valkyrienskies.eureka.command.ShipTemplateCommand;
import org.valkyrienskies.eureka.command.ShipWeightCommand;
import org.valkyrienskies.eureka.fabric.registry.FuelRegistryImpl;
import org.valkyrienskies.eureka.registry.CreativeTabs;
import org.valkyrienskies.mod.fabric.common.ValkyrienSkiesModFabric;

public class EurekaModFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        // force VS2 to load before eureka
        new ValkyrienSkiesModFabric().onInitialize();

        new FuelRegistryImpl();

        EurekaMod.init();

        // The Marine Potion's brew, a water bottle and a Heart of the Sea. The Ship Bottle's brew is no
        // potion-to-potion mix and is answered in MixinPotionBrewingShipBottle instead.
        // (0.1.4) And the ship potions brewed up from it: Magma Cream makes Marine Fire Resistance, a Fermented Spider
        // Eye corrupts it into the Marine Thawing Potion (long into long, as vanilla corrupts), and Redstone makes the
        // long ones. Gunpowder and Dragon's Breath need no line: vanilla's container mixes take any potion.
        FabricBrewingRecipeRegistryBuilder.BUILD.register(builder -> {
            builder.addMix(Potions.WATER, Items.HEART_OF_THE_SEA, EurekaPotions.marineHolder());
            builder.addMix(EurekaPotions.marineHolder(), Items.MAGMA_CREAM, EurekaPotions.fireResistanceHolder(false));
            builder.addMix(EurekaPotions.fireResistanceHolder(false), Items.REDSTONE, EurekaPotions.fireResistanceHolder(true));
            builder.addMix(EurekaPotions.fireResistanceHolder(false), Items.FERMENTED_SPIDER_EYE, EurekaPotions.thawingHolder(false));
            builder.addMix(EurekaPotions.fireResistanceHolder(true), Items.FERMENTED_SPIDER_EYE, EurekaPotions.thawingHolder(true));
            builder.addMix(EurekaPotions.thawingHolder(false), Items.REDSTONE, EurekaPotions.thawingHolder(true));
            // (0.1.4, owner 12-18) Marine Defense: a Turtle Scute, then Redstone for 8:00 and Glowstone for level II.
            // Unlike vanilla, a long potion still takes Glowstone (and level II Redstone): a long level II lasts 4:00.
            builder.addMix(EurekaPotions.marineHolder(), Items.TURTLE_SCUTE, EurekaPotions.defenseHolder(false, false));
            builder.addMix(EurekaPotions.defenseHolder(false, false), Items.REDSTONE, EurekaPotions.defenseHolder(true, false));
            builder.addMix(EurekaPotions.defenseHolder(false, false), Items.GLOWSTONE_DUST, EurekaPotions.defenseHolder(false, true));
            builder.addMix(EurekaPotions.defenseHolder(false, true), Items.REDSTONE, EurekaPotions.defenseHolder(true, true));
            builder.addMix(EurekaPotions.defenseHolder(true, false), Items.GLOWSTONE_DUST, EurekaPotions.defenseHolder(true, true));
        });

        // Sneak + right-click a wheel with an empty Ship Bottle to take the ship. Registered BEFORE the crew
        // hooks on purpose: both want crouch+right-click on a helm, and whichever registers first gets to
        // decide. This one only claims the click when the hand holds a bottle, so the Heart of the Sea
        // offering still sees everything else.
        BottleRegistrationsFabric.INSTANCE.register();

        // The Crewman's job site and its trades. Must follow EurekaMod.init(): the POI walks each helm block's
        // state definition, and its ticket count is read from the config that init() loads.
        CrewRegistrationsFabric.register();

        // Sneak + right-click a cannon with a torch to fire it. Does not compete with the two above -- they
        // want a helm, this wants a cannon -- but it has to exist for the same reason they do: vanilla skips
        // the block entirely when a crouching player has a full hand.
        CannonRegistrationsFabric.INSTANCE.register();

        // "/vs get-ship-weight <ship> <floater|balloon>" + "/vs eureka-assembler <floater|balloon> <bool>"
        // -- SERVER commands; Brigadier merges these "vs" literals into VS2's root, and VS2's
        // vs_command_passthrough mixin lets the client send them.
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            ShipWeightCommand.INSTANCE.register(dispatcher);
            EurekaAssemblerCommand.INSTANCE.register(dispatcher);
            // "/vs template save|load|list" -- DEV ONLY, remove before release. Proves the ship
            // serialization round trip that blueprints, bottled ships and pirate worldgen all rest on.
            ShipTemplateCommand.INSTANCE.register(dispatcher);
            // "/vs pirate set-mark ..." -- DEV ONLY, remove before release. The pirate machinery's harness.
            PirateCommand.INSTANCE.register(dispatcher);
            // "/armada bind|unbind|list" -- its own root literal, not under /vs.
            ArmadaCommand.INSTANCE.register(dispatcher);
            // "/armada route list|info|rename|delete|stop" -- merges onto the same "armada" literal.
            PathCommand.INSTANCE.register(dispatcher);
            // "/armada cannons|cannonballs ..." -- live gunnery tuning; merges onto the same "armada" literal.
            ArmadaTuningCommand.INSTANCE.register(dispatcher);
        });

        // Register the S2C armada-bond snapshot payload (both sides need the codec).
        ArmadaNetworkingFabric.INSTANCE.registerCommon();
        // (0.1.4) Players manning cannons: the gun controls, the gunner's HUD line and the ammo menu.
        CannonNetworkingFabric.INSTANCE.registerCommon();
        // (0.1.4) The server's kelp mower mode, for clients that hide kelp inside a ship's dry air (OCCLUDE).
        KelpMowerNetworkingFabric.INSTANCE.registerCommon();
        // (0.1.4) The lingering ship potions' clouds: one small snapshot per level for the client to draw.
        MarineNetworkingFabric.INSTANCE.registerCommon();

        // The shipwright's screen: a shelf out, an action back. Also claims the right-click on a shipwright,
        // which must not reach vanilla's trade screen -- the profession sells nothing, and an unclaimed click
        // is what makes the villager shake its head.
        ShipwrightNetworkingFabric.INSTANCE.registerCommon();
        ShipwrightNetworkingFabric.INSTANCE.registerServer();

        // Ship paths: the C2S hotkey action packet and the two S2C snapshots, plus the server-side handler.
        PathNetworkingFabric.INSTANCE.registerCommon();
        PathNetworkingFabric.INSTANCE.registerServer();
        CannonNetworkingFabric.INSTANCE.registerServer();
        // (0.1.4) Players manning cannons: seats that ended, guns that broke, and the gunners' HUD lines.
        ServerTickEvents.END_SERVER_TICK.register(server -> org.valkyrienskies.eureka.cannon.CannonMounts.INSTANCE.tick(server));
        // (0.1.5) And after them, which guns are simulated and which are plain blocks.
        ServerTickEvents.END_SERVER_TICK.register(server -> org.valkyrienskies.eureka.cannon.CannonSimulation.INSTANCE.tick(server));
        // (0.1.4) Moving ships cut the kelp, cactus and sugar cane their hulls pass through (kelpMower). Once per server
        // tick, over every loaded ship in every dimension; VS2's own mower is switched off (SERVER_STARTED below).
        ServerTickEvents.END_SERVER_TICK.register(ShipPlantMower::tick);

        // Per server-world tick: (1) re-establish persisted armada bonds after a world reload -- the child-side
        // bind is saved on the ArmadaShipControl attachment, but the runtime weld that holds each child isn't, so
        // reconcile re-welds it once the parent is loaded (skips already-welded children in O(1)); (2) broadcast
        // the current bonds to clients (self-throttles, and only sends while a dimension actually has bonds).
        // The armada collides with the world through the weld itself, so there is no per-tick collision solver here.
        ServerTickEvents.END_WORLD_TICK.register(level -> {
            ArmadaBindings.INSTANCE.reconcile(level);
            // Crewman overboard in peacetime: put him back on his deck (see CrewOverboard).
            CrewOverboard.INSTANCE.tick(level);
            ArmadaNetworkingFabric.INSTANCE.broadcastBonds(level);
            // Ship paths: re-arm any ship whose saved route binding outlived its follower (a world reload, or a
            // ship that drifted out of simulation and back), then advance any recording (sampling the keel,
            // arming and closing the loop) and steer any ship following a route.
            ShipPaths.INSTANCE.tick(level);
            // Ship following (Sneak+F): hold each pursuing ship on station beside its leader. Separate from the
            // route follower above because the two are mutually exclusive on any one hull -- they'd fight over
            // the wheel -- but they share the same guidance plumbing on EurekaShipControl.
            ShipFollows.INSTANCE.tick(level);
            // Crew duties: walk any broadside in progress one gun further along. Self-silences to a map check.
            CrewDuties.INSTANCE.tick(level);
            // Fire at Will: any ship under the standing order lays her own guns on the nearest raider.
            // Self-silences to a flag check on each loaded hull.
            FireAtWill.INSTANCE.tick(level);
            org.valkyrienskies.eureka.radial.RadialMenus.tick(level);
            // The fire party: steer every firefighter already running at their flame (every tick, so arrival
            // and a moving deck are never missed), and look for new fires on a once-a-second clock.
            FireBrigade.INSTANCE.tick(level);
            // Gun stations: glue each stationed gunner to his seat (their seats sit in non-ticking shipyard
            // chunks, so nothing else will), and once a second reconcile the seats against the crew ledger.
            GunStations.INSTANCE.tick(level);
            // Mob gun crews: once a second, make every tagged mob's mount agree with its papers -- the
            // re-seat after a relog or a template placement, and the release after a disassembly.
            GunnerMounts.INSTANCE.tick(level);
            // Shipwrights serving a captain: hold each one at his counter while the book is open, so he
            // cannot stroll out of reach mid-sale. Self-silences to a map check.
            ShipwrightTalk.INSTANCE.tick(level);
            // Pirate ships: proximity zones around dormant hulls, the 20-second warning, wake-up and the
            // hand-off into ShipFollows. Self-silences to a map check while no pirate wheel is loaded.
            PirateShips.INSTANCE.tick(level);
            // Helm-less ships foundering -- every ship's, not just the pirates': the water probes physTick
            // cannot make, the settle watch, and the seabed/ground breakup.
            ShipFoundering.INSTANCE.tick(level);
            // (0.1.4) Marine potions on ships: once a second, which ships are thawing or fire resistant; every 5 ticks,
            // the ice melting around each thawing ship. Self-silences to an empty set while no ship is under one.
            ShipMarine.INSTANCE.tick(level);
            // (0.1.5) Enchanted cannonballs: ships held in the ice, and storms still falling on the ships they were
            // called down on. Each self-silences to an empty list.
            org.valkyrienskies.eureka.ship.ShipFreeze.INSTANCE.tick(level);
            org.valkyrienskies.eureka.cannon.StormCaller.INSTANCE.tick(level);
            // (0.1.5) Whoever a Boarding round brings, the tick after it hit, and the gunners it has taken from their guns.
            org.valkyrienskies.eureka.cannon.Boarding.INSTANCE.tick(level);
            PathNetworkingFabric.INSTANCE.broadcast(level);
        });

        // Pirate rarity and the hull mix are worldgen DATA, which a config cannot normally reach. This
        // writes the configured values over the loaded registries while the registries exist and no level
        // does, which is the one moment both are true. See PirateWorldgen.
        ServerLifecycleEvents.SERVER_STARTING.register(PirateWorldgen.INSTANCE::apply);

        // (0.1.4) Armada runs the plant mower now, so the VS2 port's own one is switched off for the run: once VS2's
        // server config has been read (it loads as the server starts), and again by the mower's tick after a reload.
        ServerLifecycleEvents.SERVER_STARTED.register(server -> ShipPlantMower.silenceVs2Mower());

        // A Ship Bottle still in the air when its thrower leaves goes straight into their inventory: from
        // MixinPlayerListBottlesHome for a player leaving, and from SERVER_STOPPING below for a shutdown, both on
        // the server thread and before the player is saved. Under a return cap of -1 (or for a player leaving
        // dead) the bottles stay in the world instead, noted in BottleAnchors, and wake again at login here.
        // JOIN fires from inside PlayerList.placeNewPlayer, on the server thread.
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            BottleAnchors.wake(handler.player);
            // (0.1.4) Tell the client the kelp mower mode, which decides whether it hides kelp inside dry air.
            ShipPlantMower.sendMode(handler.player);
        });

        // Crewman overboard bookkeeping lives for one server session.
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            ThrownShipBottle.sendAllHome(server);
            // (0.1.5) Before the players are saved with the seats they are in.
            org.valkyrienskies.eureka.cannon.CannonMounts.standAllDown(server);
            // (0.1.5) Ice left in a saved world would have nobody to melt it.
            org.valkyrienskies.eureka.ship.ShipFreeze.INSTANCE.releaseAll(server);
            // (0.1.5) And a gunner who went over with his ball would be saved there, with nobody to fetch him back.
            org.valkyrienskies.eureka.cannon.Boarding.INSTANCE.recallAll(server);
            CrewOverboard.clear();
            ShipCombat.clear();
        });
        // Ship paths are held in singletons, which in single player outlive the world -- quitting to the title
        // screen stops the server but leaves them standing. Dropping them here is what makes logging back in look
        // like a fresh load, which is the whole basis of the saved-binding resume. See ShipPaths.reset.
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            ShipPaths.INSTANCE.reset();
            // Pursuits are runtime-only, so this isn't just tidying -- it IS how a follow ends when you log out.
            // Without it a ship in the next world that happened to take a follower's id would set off after a
            // leader from the last one.
            ShipFollows.INSTANCE.reset();
            // Same reasoning: a volley in flight is runtime-only, and in single player this singleton outlives
            // the world it belonged to.
            CrewDuties.INSTANCE.reset();
            // Likewise a firefighter mid-run: their claims are entity uuids from the stopped server.
            FireBrigade.INSTANCE.reset();
            org.valkyrienskies.eureka.radial.RadialMenus.reset();
            // The seat map holds entity references from the stopped server; the ledger rebuilds it next world.
            GunStations.INSTANCE.reset();
            // Same shape of map, rebuilt from entity tags instead of a ledger.
            GunnerMounts.INSTANCE.reset();
            org.valkyrienskies.eureka.cannon.CannonMounts.INSTANCE.reset();
            org.valkyrienskies.eureka.cannon.CannonSimulation.INSTANCE.reset();
            // (0.1.4) And what the gunners had learned of their targets (AimMemory).
            org.valkyrienskies.eureka.cannon.AimMemory.INSTANCE.reset();
            org.valkyrienskies.eureka.crew.FireAtWill.INSTANCE.reset();
            // Reports hold block-entity references and chases hold ship ids from the stopped server; the
            // helm reports rebuild everything within a tick of the next world loading.
            PirateShips.INSTANCE.reset();
            ShipFoundering.INSTANCE.reset();
            // (0.1.4) The marine potion index is keyed by ship id too (the effects themselves are saved on the ships).
            ShipMarine.INSTANCE.reset();
            // (0.1.5) So are frozen ships, called storms, and the ships fire may spread on.
            org.valkyrienskies.eureka.ship.ShipFreeze.INSTANCE.reset();
            org.valkyrienskies.eureka.cannon.StormCaller.INSTANCE.reset();
            org.valkyrienskies.eureka.cannon.Boarding.INSTANCE.reset();
            org.valkyrienskies.eureka.util.ShipFireSpread.INSTANCE.reset();
            // (N37) Swell shares are keyed by ship id, which the next world hands out again.
            org.valkyrienskies.eureka.ship.SubWaves.reset();
            PathNetworkingFabric.INSTANCE.resetServer();
        });
    }

    /** "/vs sub-occluder ..." -- the pocket occluder's master switch and its debug view (restored pixels in green). */
    @Environment(EnvType.CLIENT)
    private static int subOccluder(final com.mojang.brigadier.context.CommandContext<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource> ctx,
        final boolean enabled, final boolean debug) {
        EurekaConfig.CLIENT.setSubmarineOccluder(enabled);
        ArmadaPocketOccluder.setDebug(debug);
        if (!enabled) {
            ArmadaPocketOccluder.clear();
        }
        EurekaConfigLoader.save();
        return subStatus(ctx);
    }

    /** "/vs sub-status" -- everything the submarine rendering is currently doing, in one line. */
    @Environment(EnvType.CLIENT)
    private static int subStatus(final com.mojang.brigadier.context.CommandContext<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource> ctx) {
        ctx.getSource().sendFeedback(Component.literal("Pocket occluder: " + ArmadaPocketOccluder.describe()));
        ctx.getSource().sendFeedback(Component.literal("Vanilla sub fog (vanilla-sub-fog): "
            + EurekaConfig.CLIENT.getSubmarineExteriorFog()
            + " (start " + EurekaConfig.CLIENT.getSubmarineFogStart() + ", end " + EurekaConfig.CLIENT.getSubmarineFogEnd()
            + ") | legacy underwater: " + EurekaConfig.CLIENT.getSubmarineShaderLegacyUnderwater()
            + " | window water: " + EurekaConfig.CLIENT.getSubmarineWindowWater()
            + " | shaderpack active: " + org.valkyrienskies.eureka.fabric.client.SubAirClient.shaderPackInUse()
            + " | camera in submerged pocket: " + org.valkyrienskies.eureka.fabric.client.SubAirClient.cameraSubmergedInPocket()));
        // (N41) The clarity sphere: its settings, and what the last fog set-up came to.
        ctx.getSource().sendFeedback(Component.literal(
            "Vanilla fog sphere (vanilla-sub-fog radius / strength): "
                + org.valkyrienskies.eureka.fabric.client.SubFogClient.describe()));
        // (N43) A swimmer's water fog, put back after Voxy wiped it.
        ctx.getSource().sendFeedback(Component.literal(
            "Swimmer fog: " + org.valkyrienskies.eureka.fabric.client.SubFogClient.describeSwimmer()));
        // (N45/N46) The aboard fogs: what the last frame came to, or why they stood down.
        ctx.getSource().sendFeedback(Component.literal(
            "Vanilla hull fog (vanilla-hull-fog): "
                + org.valkyrienskies.eureka.fabric.client.HullFogClient.describe(true)));
        ctx.getSource().sendFeedback(Component.literal(
            "Vanilla sub surface fog (vanilla-sub-fog2): "
                + org.valkyrienskies.eureka.fabric.client.HullFogClient.describe(false)));
        ctx.getSource().sendFeedback(Component.literal("Windows: " + SubAirWindowHook.describe()));
        // (0.1.5) The shader fog (under a shaderpack): what its last frame came to, and its settings as they stand.
        ctx.getSource().sendFeedback(Component.literal(
            "Shader fog (shader-fog): " + org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.describe()));
        // (0.1.5) The shader sub fog: its switch, range, sphere and strengths, and what the last dived frame drew.
        ctx.getSource().sendFeedback(Component.literal(
            "Shader sub fog (shader-sub-fog): "
                + org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.describeSubFog()));
        // (0.1.5) The shader sub fog 2 and the shader hull fog: their switches and radii, and what their last frame drew.
        ctx.getSource().sendFeedback(Component.literal(
            "Shader sub fog 2 (shader-sub-fog2): "
                + org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.describeSubFog2()));
        ctx.getSource().sendFeedback(Component.literal(
            "Shader hull fog (shader-hull-fog): "
                + org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.describeHullFog()));
        // (0.1.5) The shader fog's colour: the measurement of the pack's own underwater colour, and its table.
        ctx.getSource().sendFeedback(Component.literal(
            "Shader fog colour: " + org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.describeColour()));
        // (0.1.5) The shader fog's hull light: which dived subs are drawn with the sea's sky light, and at what level.
        ctx.getSource().sendFeedback(Component.literal(
            "Shader fog hull light: " + org.valkyrienskies.eureka.fabric.client.ShaderFogHullLight.describe()));
        ctx.getSource().sendFeedback(Component.literal("Census: " + org.valkyrienskies.eureka.fabric.client.SubAirClient.census()));
        return 1;
    }

    /** A /vs shader-sub-fog command's reply: that fog's own line alone, short enough to read ("/vs sub-status": all). */
    @Environment(EnvType.CLIENT)
    private static int shaderSubFogStatus(final com.mojang.brigadier.context.CommandContext<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource> ctx) {
        ctx.getSource().sendFeedback(Component.literal(
            "Shader sub fog (shader-sub-fog): "
                + org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.describeSubFog()));
        return 1;
    }

    /**
     * (0.1.5) /vs shader-sub-fog2 and /vs shader-hull-fog, the vanilla sub surface fog's and hull fog's commands mirrored
     * for the shader fog: "<true|false>", and "radius <chunks>" for how far the clarity sphere reaches past her hull (0:
     * the plain sea alone). Start, end and strengths are shader-sub-fog's, as vanilla-sub-fog's are the vanilla ones'.
     * Each replies with its own line alone ({@code status}).
     */
    @Environment(EnvType.CLIENT)
    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource> shaderSurfaceFog(
        final String name, final String label, final java.util.function.Consumer<Boolean> enabled,
        final java.util.function.IntConsumer radius, final java.util.function.Supplier<String> status) {
        final java.util.function.ToIntFunction<com.mojang.brigadier.context.CommandContext<net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource>> changed = ctx -> {
            org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
            EurekaConfigLoader.save();
            ctx.getSource().sendFeedback(Component.literal(label + " (" + name + "): " + status.get()));
            return 1;
        };
        return ClientCommandManager.literal(name)
            .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                .executes(ctx -> {
                    enabled.accept(BoolArgumentType.getBool(ctx, "enabled"));
                    return changed.applyAsInt(ctx);
                }))
            .then(ClientCommandManager.literal("radius")
                .then(ClientCommandManager.argument("chunks", IntegerArgumentType.integer(0, 2048))
                    .executes(ctx -> {
                        radius.accept(IntegerArgumentType.getInteger(ctx, "chunks"));
                        return changed.applyAsInt(ctx);
                    })));
    }

    @Environment(EnvType.CLIENT)
    public static class Client implements ClientModInitializer {

        @Override
        public void onInitializeClient() {
            EurekaMod.initClient();

            // (0.1.5) A round's enchantments go straight under its name, as on a sword, and its own lines below them.
            net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback.EVENT.register(
                org.valkyrienskies.eureka.fabric.client.RoundTooltip::arrange);
            // A cannonball enchantment never comes on a book, so there is no book of one to pick out in creative either.
            net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents.modifyEntriesEvent(
                net.minecraft.world.item.CreativeModeTabs.INGREDIENTS).register(entries -> {
                    entries.getDisplayStacks().removeIf(org.valkyrienskies.eureka.item.RoundEnchanting::isBookOfOurs);
                    entries.getSearchTabStacks().removeIf(org.valkyrienskies.eureka.item.RoundEnchanting::isBookOfOurs);
                });

            // Reading a blueprint is a purely client-side affair -- the page travels whole in the item's own
            // component -- but the item lives in :common, which cannot name a Screen. Same indirection as
            // PathMessages: common declares the hook, the client entrypoint fills it in.
            BlueprintPages.setOpener(page -> {
                BlueprintScreen.Companion.open(page);
                return kotlin.Unit.INSTANCE;
            });

            // Same indirection for the shipwright's book, which arrives as a packet rather than off an item.
            ShipwrightNetworkingFabric.INSTANCE.registerClient();
            ShipwrightMenu.setOpener(shelf -> {
                ShipwrightScreen.Companion.open(shelf);
                return kotlin.Unit.INSTANCE;
            });

            // Armada: receive bond snapshots so the client knows which ships share an armada (used by the
            // ship-mounted camera so the formation doesn't shove the view). Child ships are real physics bodies
            // now, so VS renders and interpolates them natively -- no client-side render-follow needed.
            ArmadaNetworkingFabric.INSTANCE.registerClient();
            CannonNetworkingFabric.INSTANCE.registerClient();
            // (0.1.4) The server's kelp mower mode, kept in KelpMowerClient.
            KelpMowerNetworkingFabric.INSTANCE.registerClient();
            // (0.1.4) The lingering ship potions' clouds, drawn by MarineCloudsClient once a client tick.
            MarineNetworkingFabric.INSTANCE.registerClient();

            // Ship paths: receive route geometry and live recording state, register the five SHIFT hotkeys,
            // and draw routes/snap markers in the world.
            PathNetworkingFabric.INSTANCE.registerClient();
            PathKeybinds.INSTANCE.register();
            PathRenderer.INSTANCE.register();
            PathHud.INSTANCE.register();
            // (N03)(halt) The helm keys: sway on the arrow keys, and H held at a helm to halt.
            org.valkyrienskies.eureka.fabric.client.HelmKeys.INSTANCE.register();
            // (0.1.4) The gunner's controls at a manned cannon.
            org.valkyrienskies.eureka.fabric.client.CannonClient.INSTANCE.register();

            // The Shipwright's Bench is built into the CUTOUT layer, not SOLID. Its model carries the
            // stonecutter's saw blade and a couple of knives, whose textures are mostly transparent -- and
            // the solid layer discards alpha, so on SOLID they render as opaque grey slabs. Every other
            // block this mod adds is opaque, which is why this is the only entry.
            //
            // Fabric API's BlockRenderLayerMap is gone in 1.21.11 and vanilla exposes no setter; see
            // MixinItemBlockRenderTypes for what is left and why it is safe.
            MixinItemBlockRenderTypes.vs$typeByBlock()
                .put(EurekaBlocks.INSTANCE.getSHIPWRIGHTS_BENCH().get(), ChunkSectionLayer.CUTOUT);
            ClientPathState.INSTANCE.setShowAll(EurekaConfig.CLIENT.getShowAllPaths());

            // The overlay is a singleton too, and every route in it belongs to the world we just left. Without
            // this, the next world draws the last one's lines until a snapshot happens to replace them -- and any
            // route hidden with SHIFT+H stays hidden into a world where that id means something else.
            ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> ClientPathState.INSTANCE.clear()
            );

            // Submarines: the pocket occluder that hides the sea inside a hull. Its frame hooks are the Sodium
            // mixin (MixinSodiumWorldRendererPocket); this only announces the config state.
            ArmadaPocketOccluder.register();
            // It keeps the level it last drew, with the meshes and scratch textures built for it, and no frame
            // runs after a disconnect to let them go. The tick still does, on the render thread.
            ClientTickEvents.END_CLIENT_TICK.register(ArmadaPocketOccluder::releaseIfWorldGone);
            // And, under a shaderpack, the hook that turns a hull's window faces into the sea's edge.
            SubAirWindowHook.register();

            BlockEntityRenderers.register(
                EurekaBlockEntities.INSTANCE.getSHIP_HELM().get(),
                ShipHelmBlockEntityRenderer::new
            );

            // Whatever part of a cannon is simulated (CannonSim), drawn the same way the helm's wheel is: the barrel, or
            // the whole gun. A gun on no assembled ship is all blocks and draws nothing here.
            BlockEntityRenderers.register(
                EurekaBlockEntities.INSTANCE.getCANNON().get(),
                CannonBlockEntityRenderer::new
            );

            // A thrown Ship Bottle draws as the item it is carrying, which ThrownShipBottle decides tick by
            // tick -- the sprite swaps from empty to full at the instant the ship goes in, and that swap is the
            // whole visual payoff. ThrownItemRenderer asks the entity for its stack every frame, so nothing
            // else has to be wired for that to happen.
            EntityRenderers.register(
                EurekaEntities.INSTANCE.getTHROWN_BOTTLE().get(),
                ThrownItemRenderer::new
            );

            // A cannonball flies as whichever grade of shot was loaded, so copper and netherite are told
            // apart in the air. Same mechanism as the bottle: the entity reports its own stack each frame.
            //
            // Culling off: Sodium culls entities by the render SECTION they stand in, and a shot past the
            // loaded-chunk line stands in no section at all -- tracked by the server
            // (MixinCannonShotTracking) yet skipped by the renderer. The distance gate stays the entity's
            // own shouldRenderAtSqrDistance, so /vs cannonball-render-distance still rules the draw.
            // (1.21.1 does the same through Entity.noCulling; that field is gone here and the switch
            // lives on the renderer.)
            EntityRenderers.register(
                EurekaEntities.INSTANCE.getCANNON_SHOT().get(),
                context -> new ThrownItemRenderer<CannonShot>(context) {
                    @Override
                    protected boolean affectedByCulling(final CannonShot entity) {
                        return false;
                    }
                }
            );

            // A shot past the loaded-chunk line stops being ticked by the client, but keeps receiving
            // the server's per-tick positions -- and the renderer draws every entity lerped from the
            // xo/yo/zo anchors, which only setOldPosAndRot() advances and only ticking calls. Frozen
            // anchor + moving position = every frame sweeping the ball between the loaded-chunk line
            // and wherever it really is: a rubber-band ghost that reads as several balls at once. So
            // after the world's own entity ticking, advance exactly the shots vanilla starved, anchor
            // first and then tick, in the same order tickNonPassenger does it -- the anchor half is
            // the whole cure, and skipping it was the difference between this working and not. Near
            // shots ticked normally this tick and are skipped, so nothing ever runs twice.
            ClientTickEvents.END_WORLD_TICK.register(clientLevel -> {
                for (final var candidate : clientLevel.entitiesForRendering()) {
                    if (!(candidate instanceof CannonShot shot)) {
                        continue;
                    }
                    if (shot.getLastClientTick() != clientLevel.getGameTime()) {
                        shot.setOldPosAndRot();
                        shot.tick();
                    }
                }
            });


            // Top-center piloted-ship speed overlay, toggled by the helm menu's "Display Speed" checkbox.
            HudRenderCallback.EVENT.register(
                (guiGraphics, deltaTracker) -> EurekaSpeedHud.INSTANCE.render(guiGraphics));

            // DEBUG/TEST TOGGLE: "/vs cruise-cancel-debug <bool>". Registered as a CLIENT command so it merges into
            // the SAME client "vs" literal as VS2's ship-shadows/ship-emissive -- the tree Fabric's client parser
            // resolves FIRST. (A server-side addChild onto VS2's "vs" node does NOT parse: the client "vs" tree is
            // checked first and lacks the child, so it fails right after "vs".) debugCruiseCancel is a static on the
            // EurekaConfig object, so this write is seen by the integrated-server cruise logic in single-player.
            // Single-player only by design (a client command can't reach a remote dedicated server); matches the
            // ship-shadows pattern. Candidate for removal at final cleanup.
            // NOTE: these MUST hang off the client "vs" literal, not "armada". Fabric resolves the CLIENT
            // command tree first, so registering a client "armada" root would shadow the server's /armada
            // tree and break bind/unbind/subair entirely.
            ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(
                    ClientCommandManager.literal("vs")
                        // "/vs cannonball-render-distance [blocks]": how far this CLIENT draws cannonballs.
                        // Genuinely client-local (a draw cull, not a server value), so unlike the toggles
                        // around it this one also works on a dedicated server. The server entity tracking
                        // still caps visibility at 1024 blocks regardless (MixinCannonShotTracking unlinks it from view distance).
                        .then(ClientCommandManager.literal("cannonball-render-distance")
                            .executes(ctx -> {
                                ctx.getSource().sendFeedback(Component.literal(
                                    "Cannonball render distance: " + EurekaConfig.CLIENT.getCannonShotRenderDistance()
                                        + " blocks (server tracking caps visibility at 1024)"));
                                return 1;
                            })
                            .then(ClientCommandManager.argument("blocks", IntegerArgumentType.integer(0))
                                .executes(ctx -> {
                                    int blocks = IntegerArgumentType.getInteger(ctx, "blocks");
                                    EurekaConfig.CLIENT.setCannonShotRenderDistance(blocks);
                                    EurekaConfigLoader.save();
                                    ctx.getSource().sendFeedback(Component.literal(
                                        "Cannonball render distance set to " + blocks
                                            + " blocks (server tracking caps visibility at 1024)"));
                                    return 1;
                                })))
                        // DEV/TEST TOGGLES for the submarine work, for A/B-ing in one session. Strip before a
                        // release, like ship-shadows. They write the client config, so a choice survives a relaunch.
                        .then(ClientCommandManager.literal("sub-occluder")
                            .then(ClientCommandManager.literal("on").executes(ctx -> subOccluder(ctx, true, false)))
                            .then(ClientCommandManager.literal("off").executes(ctx -> subOccluder(ctx, false, false)))
                            .then(ClientCommandManager.literal("debug").executes(ctx -> subOccluder(ctx, true, true)))
                            // The shaderpack path (the double draw at the waterline), experimental: on/off on its own.
                            .then(ClientCommandManager.literal("iris")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setSubmarineShaderOccluder(BoolArgumentType.getBool(ctx, "enabled"));
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            // The shaderpack depth mask (water kept out of dry air backed by solid hull): on/off.
                            .then(ClientCommandManager.literal("mask")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setSubmarineShaderMask(BoolArgumentType.getBool(ctx, "enabled"));
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    }))))
                        // (0.1.5) The vanilla fogs' commands are named for vanilla rendering (no shaderpack), apart
                        // from the shader fog's below: vanilla-sub-fog, vanilla-hull-fog, vanilla-sub-fog2. Their
                        // saved settings keep their names.
                        .then(ClientCommandManager.literal("vanilla-sub-fog")
                            .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    EurekaConfig.CLIENT.setSubmarineExteriorFog(BoolArgumentType.getBool(ctx, "enabled"));
                                    org.valkyrienskies.eureka.fabric.client.SubFogClient.settingsChanged();
                                    EurekaConfigLoader.save();
                                    return subStatus(ctx);
                                }))
                            .then(ClientCommandManager.argument("start", IntegerArgumentType.integer(0))
                                .then(ClientCommandManager.argument("end", IntegerArgumentType.integer(1))
                                    .executes(ctx -> {
                                        final int start = IntegerArgumentType.getInteger(ctx, "start");
                                        final int end = IntegerArgumentType.getInteger(ctx, "end");
                                        // As the shader sub fog's: an end at or before the start has no room.
                                        if (end <= start) {
                                            ctx.getSource().sendError(Component.literal("The end (" + end
                                                + ") must be past the start (" + start + ")"));
                                            return 0;
                                        }
                                        EurekaConfig.CLIENT.setSubmarineFogStart(start);
                                        EurekaConfig.CLIENT.setSubmarineFogEnd(end);
                                        org.valkyrienskies.eureka.fabric.client.SubFogClient.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            // (N41) The clarity sphere (vanilla rendering): "radius <chunks>" is how far it reaches
                            // past the hull (0: none, the start/end alone), "strength <center> <edge>" the sea's
                            // strength at its centre and at its edge, in percent of the plain sea.
                            .then(ClientCommandManager.literal("radius")
                                .then(ClientCommandManager.argument("chunks", IntegerArgumentType.integer(0, 2048))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setSubmarineFogClarityChunks(
                                            IntegerArgumentType.getInteger(ctx, "chunks"));
                                        org.valkyrienskies.eureka.fabric.client.SubFogClient.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("strength")
                                .then(ClientCommandManager.argument("center", IntegerArgumentType.integer(1, 100))
                                    .then(ClientCommandManager.argument("edge", IntegerArgumentType.integer(1, 100))
                                        .executes(ctx -> {
                                            final int center = IntegerArgumentType.getInteger(ctx, "center");
                                            final int edge = IntegerArgumentType.getInteger(ctx, "edge");
                                            // The sea may only thicken outwards (SubFogSphere.fit): say so.
                                            if (edge < center) {
                                                ctx.getSource().sendError(Component.literal("The edge strength ("
                                                    + edge + ") must be at least the centre's (" + center + ")"));
                                                return 0;
                                            }
                                            EurekaConfig.CLIENT.setSubmarineFogCenterStrength(center);
                                            EurekaConfig.CLIENT.setSubmarineFogEdgeStrength(edge);
                                            org.valkyrienskies.eureka.fabric.client.SubFogClient.settingsChanged();
                                            EurekaConfigLoader.save();
                                            return subStatus(ctx);
                                        })))))
                        // (N45) The hull fog (vanilla rendering): the sea past a boat's hull, seen from aboard her.
                        // "<enabled>" turns it on or off, "radius <chunks>" is how far its sphere reaches past her
                        // hull (0: the plain sea). Strengths, start and end are vanilla-sub-fog's.
                        .then(ClientCommandManager.literal("vanilla-hull-fog")
                            .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    EurekaConfig.CLIENT.setHullFog(BoolArgumentType.getBool(ctx, "enabled"));
                                    org.valkyrienskies.eureka.fabric.client.SubFogClient.settingsChanged();
                                    EurekaConfigLoader.save();
                                    return subStatus(ctx);
                                }))
                            .then(ClientCommandManager.literal("radius")
                                .then(ClientCommandManager.argument("chunks", IntegerArgumentType.integer(0, 2048))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setHullFogClarityChunks(
                                            IntegerArgumentType.getInteger(ctx, "chunks"));
                                        org.valkyrienskies.eureka.fabric.client.SubFogClient.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    }))))
                        // (N46) The sub surface fog: the hull fog's look aboard a submarine whose sub fog does not
                        // apply (the camera not under water in her air). Same two settings, its own.
                        .then(ClientCommandManager.literal("vanilla-sub-fog2")
                            .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    EurekaConfig.CLIENT.setSubmarineSurfaceFog(BoolArgumentType.getBool(ctx, "enabled"));
                                    org.valkyrienskies.eureka.fabric.client.SubFogClient.settingsChanged();
                                    EurekaConfigLoader.save();
                                    return subStatus(ctx);
                                }))
                            .then(ClientCommandManager.literal("radius")
                                .then(ClientCommandManager.argument("chunks", IntegerArgumentType.integer(0, 2048))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setSubmarineSurfaceFogClarityChunks(
                                            IntegerArgumentType.getInteger(ctx, "chunks"));
                                        org.valkyrienskies.eureka.fabric.client.SubFogClient.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    }))))
                        .then(ClientCommandManager.literal("sub-shader")
                            .then(ClientCommandManager.argument("legacyUnderwater", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    EurekaConfig.CLIENT.setSubmarineShaderLegacyUnderwater(BoolArgumentType.getBool(ctx, "legacyUnderwater"));
                                    EurekaConfigLoader.save();
                                    SubAirWindowHook.rebakeAll(); // the answer is baked into the ship meshes
                                    return subStatus(ctx);
                                })))
                        .then(ClientCommandManager.literal("sub-window")
                            .then(ClientCommandManager.argument("water", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    EurekaConfig.CLIENT.setSubmarineWindowWater(BoolArgumentType.getBool(ctx, "water"));
                                    EurekaConfigLoader.save();
                                    SubAirWindowHook.rebakeAll(); // the answer is baked into the ship meshes
                                    return subStatus(ctx);
                                })))
                        // Show/hide the baked window sheets on the spot (no re-bake, saved to the config).
                        .then(ClientCommandManager.literal("sub-sheets")
                            .then(ClientCommandManager.argument("shown", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    SubAirWindowHook.setSheetsEnabled(BoolArgumentType.getBool(ctx, "shown"));
                                    return subStatus(ctx);
                                })))
                        // (0.1.5) The shader sub fog (under a shaderpack, the camera dived in her sub air): the vanilla
                        // sub fog's command mirrored, with saved values of its own. "<true|false>" (off: that view is
                        // the pack's own look, but for the hull light, which keeps its own switch), "<start> <end>"
                        // (blocks of sea kept clear, then blocks to the full sea colour; the end must be past the
                        // start), "radius <chunks>" (her clarity sphere past the hull, 0: none) and "strength <center>
                        // <edge>" (the sea's strength at the sphere's centre and at its edge, in percent of the plain
                        // sea). Each one, and each /vs shader-fog one below, tells the status line its frame is now
                        // under old settings (ShaderFogOverlay.settingsChanged).
                        .then(ClientCommandManager.literal("shader-sub-fog")
                            .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    EurekaConfig.CLIENT.setShaderSubFog(BoolArgumentType.getBool(ctx, "enabled"));
                                    org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                    EurekaConfigLoader.save();
                                    return shaderSubFogStatus(ctx);
                                }))
                            .then(ClientCommandManager.argument("start", IntegerArgumentType.integer(0))
                                .then(ClientCommandManager.argument("end", IntegerArgumentType.integer(1))
                                    .executes(ctx -> {
                                        final int start = IntegerArgumentType.getInteger(ctx, "start");
                                        final int end = IntegerArgumentType.getInteger(ctx, "end");
                                        // The fog runs from the start to the end: an end at or before it has no room.
                                        if (end <= start) {
                                            ctx.getSource().sendError(Component.literal("The end (" + end
                                                + ") must be past the start (" + start + ")"));
                                            return 0;
                                        }
                                        EurekaConfig.CLIENT.setShaderSubFogStart(start);
                                        EurekaConfig.CLIENT.setShaderSubFogEnd(end);
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return shaderSubFogStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("radius")
                                .then(ClientCommandManager.argument("chunks", IntegerArgumentType.integer(0, 2048))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderSubFogClarityChunks(
                                            IntegerArgumentType.getInteger(ctx, "chunks"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return shaderSubFogStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("strength")
                                .then(ClientCommandManager.argument("center", IntegerArgumentType.integer(1, 100))
                                    .then(ClientCommandManager.argument("edge", IntegerArgumentType.integer(1, 100))
                                        .executes(ctx -> {
                                            final int center = IntegerArgumentType.getInteger(ctx, "center");
                                            final int edge = IntegerArgumentType.getInteger(ctx, "edge");
                                            // As the vanilla sub fog's: the sea may only thicken outwards.
                                            if (edge < center) {
                                                ctx.getSource().sendError(Component.literal("The edge strength ("
                                                    + edge + ") must be at least the centre's (" + center + ")"));
                                                return 0;
                                            }
                                            EurekaConfig.CLIENT.setShaderSubFogCenterStrength(center);
                                            EurekaConfig.CLIENT.setShaderSubFogEdgeStrength(edge);
                                            org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                            EurekaConfigLoader.save();
                                            return shaderSubFogStatus(ctx);
                                        })))))
                        // (0.1.5) The shader sub fog 2 (a sub, the camera not under water in her sub air) and the shader hull
                        // fog (a boat with hull air), aboard her or seen from outside, under a shaderpack.
                        .then(shaderSurfaceFog("shader-sub-fog2", "Shader sub fog 2",
                            EurekaConfig.CLIENT::setShaderSubFog2, EurekaConfig.CLIENT::setShaderSubFog2ClarityChunks,
                            org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay::describeSubFog2))
                        .then(shaderSurfaceFog("shader-hull-fog", "Shader hull fog",
                            EurekaConfig.CLIENT::setShaderHullFog, EurekaConfig.CLIENT::setShaderHullFogClarityChunks,
                            org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay::describeHullFog))
                        // (0.1.5) The shader fog (under a shaderpack), its switch for all of it and the settings the
                        // shader sub fog above does not hold: on/off, "color <hex>" (typed without the #, which is not
                        // a word character), "day <1..10>" (the noon brightness), "linear <bool>" (mix in linear
                        // light), "glass <bool>" (her glass drawn again over the fog, dived, and seen from outside
                        // while swimming), "glass-brightness <0..4>" (that glass's brightness), "swim-end <4..256>"
                        // (blocks of sea to the full colour for that glass seen by a swimmer), "depth-min <0..1>" (how
                        // dark the model's sea colour gets deep down), "measure <bool>" (measure the pack's own
                        // underwater colour while swimming), "measure-reset" (the measured table emptied, this
                        // session), "eye-light <0..15>" (the sky light packs are told of at an eye in a dived sub's
                        // air, so they do not take her for a cave), "hull-light <bool>" (a dived sub's sea-facing faces drawn with the sea's sky
                        // light, not her shipyard's open sky; her meshes are lit again, a few sections a frame), and
                        // "debug <0..3>", for this session only: 1 the fog amount as grey, 2 which depth said what
                        // (red: water in front, green: drawn after the world's water, blue: nothing opaque; red only
                        // with the camera above the water, and otherwise green is every translucent, the sea's surface
                        // from below included), 3 a tint by mode (green dived, yellow surface; a debug view leaves a swimmer's
                        // frame as the pack drew it).
                        .then(ClientCommandManager.literal("shader-fog")
                            .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    EurekaConfig.CLIENT.setShaderFog(BoolArgumentType.getBool(ctx, "enabled"));
                                    org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                    EurekaConfigLoader.save();
                                    return subStatus(ctx);
                                }))
                            .then(ClientCommandManager.literal("color")
                                .then(ClientCommandManager.argument("hex", StringArgumentType.word())
                                    .executes(ctx -> {
                                        final String hex = StringArgumentType.getString(ctx, "hex");
                                        final int rgb = org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.parseColour(hex);
                                        if (rgb < 0) {
                                            ctx.getSource().sendError(Component.literal("Not a hex colour: " + hex
                                                + " (six hex digits, such as 1D3554)"));
                                            return 0;
                                        }
                                        EurekaConfig.CLIENT.setShaderFogColor(String.format(java.util.Locale.ROOT, "%06X", rgb));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("day")
                                .then(ClientCommandManager.argument("brightness", DoubleArgumentType.doubleArg(1.0, 10.0))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogDayBrightness(DoubleArgumentType.getDouble(ctx, "brightness"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("linear")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogLinearBlend(BoolArgumentType.getBool(ctx, "enabled"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("glass")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogGlass(BoolArgumentType.getBool(ctx, "enabled"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("glass-brightness")
                                .then(ClientCommandManager.argument("brightness", DoubleArgumentType.doubleArg(0.0, 4.0))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogGlassBrightness(DoubleArgumentType.getDouble(ctx, "brightness"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("swim-end")
                                .then(ClientCommandManager.argument("blocks", DoubleArgumentType.doubleArg(4.0, 256.0))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogSwimEnd(DoubleArgumentType.getDouble(ctx, "blocks"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("depth-min")
                                .then(ClientCommandManager.argument("share", DoubleArgumentType.doubleArg(0.0, 1.0))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogDepthMin(DoubleArgumentType.getDouble(ctx, "share"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("measure")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogMeasure(BoolArgumentType.getBool(ctx, "enabled"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("measure-reset")
                                .executes(ctx -> {
                                    org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.resetMeasurements();
                                    return subStatus(ctx);
                                }))
                            .then(ClientCommandManager.literal("eye-light")
                                .then(ClientCommandManager.argument("level", IntegerArgumentType.integer(0, 15))
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogEyeLight(IntegerArgumentType.getInteger(ctx, "level"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("hull-light")
                                .then(ClientCommandManager.argument("enabled", BoolArgumentType.bool())
                                    .executes(ctx -> {
                                        EurekaConfig.CLIENT.setShaderFogHullLight(BoolArgumentType.getBool(ctx, "enabled"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        EurekaConfigLoader.save();
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogHullLight.settingsChanged();
                                        return subStatus(ctx);
                                    })))
                            .then(ClientCommandManager.literal("debug")
                                .then(ClientCommandManager.argument("view", IntegerArgumentType.integer(0, 3))
                                    .executes(ctx -> {
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.setDebugView(
                                            IntegerArgumentType.getInteger(ctx, "view"));
                                        org.valkyrienskies.eureka.fabric.client.ShaderFogOverlay.settingsChanged();
                                        return subStatus(ctx);
                                    }))))
                        .then(ClientCommandManager.literal("sub-status").executes(EurekaModFabric::subStatus))));

            Registry.register(
                BuiltInRegistries.CREATIVE_MODE_TAB,
                EurekaItems.INSTANCE.getTAB(),
                CreativeTabs.INSTANCE.create()
            );
        }
    }

    public static class ModMenu implements ModMenuApi {
        @Override
        public ConfigScreenFactory<?> getModConfigScreenFactory() {
            // 1.21.11: VS2 dropped its org.valkyrienskies.mod.compat.clothconfig helper.
            // No config screen until the cloth-config integration is reinstated.
            return (parent) -> null;
        }
    }
}
