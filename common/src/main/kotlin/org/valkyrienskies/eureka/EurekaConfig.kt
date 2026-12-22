package org.valkyrienskies.eureka

import com.fasterxml.jackson.annotation.JsonFormat
import com.github.imifou.jsonschema.module.addon.annotation.JsonSchema
import org.valkyrienskies.eureka.ship.KelpMowerMode

object EurekaConfig {
    @JvmField
    val CLIENT = Client()

    // Which REPORTS this player wants on the HUD, written to the config file as "clientMessages".
    //
    // Every key is one subcategory of thing-that-happened, and every one defaults ON: these switches are
    // for a captain who has learned what their own ship sounds like, not a wall of opt-ins for somebody
    // who has just installed the mod. The case they exist for is a boarding action with a full crew,
    // where death lines alone bury everything else being said at the time.
    //
    // Nothing here can silence a REFUSAL. A line explaining why an order did not happen carries
    // PathMessages.Topic.ALWAYS and is addressed by no key below -- a captain who turned off "the guns
    // are laid" still gets told the guns would not lay, because the alternative is a dead button and no
    // way to find out why. See PathMessages.Topic, which is where a topic and its key are married.
    //
    // CLIENT-side, like the timer that governs how long they hold: a streamer quiets their own screen
    // without touching anybody else's. On a dedicated server this block is read and then never consulted
    // -- the same inert copy the "client" block above is, and for the same reason.
    @JvmField
    val MESSAGES = Messages()

    // The BASE settings block, written to the config file as "server". It holds every knob that is NOT
    // per-category, and there are three kinds of those:
    //
    //  - ASSEMBLY-TIME knobs (maxShipBlocks, blockBlacklist, terrainPocketMaxBlocks, diagonals, the
    //    Auto-Shipwright whitelists). These are consumed by ShipHelmBlockEntity while the ship is being
    //    built, when no ship -- and therefore no category -- exists yet, so they CANNOT be per-category.
    //  - BUOYANCY AND LIFT (floaterBuoyantFactorPerKg, maxFloaterBuoyantFactor, the floater and balloon boosts,
    //    massPerBalloon, balloonLiftMultiplier, maxBalloonsPerEngine, assemblerBalloonAscendRate). These are
    //    deliberately global even though they could technically be split. A hybrid ship changes category in
    //    mid-air the moment its keel touches water; if lift changed with it, the ship would sink or leap at the
    //    waterline. These same numbers are also what sizes a hull at assembly time. Categories change how a
    //    ship HANDLES, never whether it floats.
    //  - Everything shared: path/follow gains, cruise hold times, engine internals, debug toggles.
    //
    // Editing a per-category knob here does nothing once the file has been written once -- the categories
    // carry their own copies. See EurekaConfigLoader for how they are seeded.
    @JvmField
    val SERVER = Server()

    // The three SHIP CATEGORIES, written as "serverBoat" / "serverAirship" / "serverSubmarine". Each is a
    // full copy of the same field set, so any of them can be tuned independently in the config file, and a
    // ship reads its handling off exactly one of them -- picked from where she is and what she is built out of (N38):
    //
    //    a submarine under water   -> SUBMARINE (until submarineSurfaceShare of her is out of it)
    //    balloons, clear of water  -> AIRSHIP          in the water, or no balloons -> BOAT
    //
    // (N36) Balloons fly a ship on the airship's vertical numbers, a balloons-only hull on the water too (a hybrid
    // climbs on the boat's until she is clear of it, as before), and a submarine's depth hold runs on the
    // submarine's whatever her category: the defaults of her helm's Climb and Dive Handling (VerticalTuning).
    //
    // See ControlProfile and EurekaShipControl.cfg (and .engineCfg, which EngineBlockEntity reads for
    // per-category engine force and heat).
    @JvmField
    val BOAT = ShipHandling().also { boatDefaults(it) }

    @JvmField
    val AIRSHIP = ShipHandling().also { airshipDefaults(it) }

    @JvmField
    val SUBMARINE = ShipHandling().also { submarineDefaults(it) }

    // Boats & Ships are the REFERENCE tuning -- every value below is the pre-category default, restated so
    // the three presets can be read side by side. The fastest and most manoeuvrable of the three.
    @JvmStatic
    fun boatDefaults(s: ShipHandling) {
        // (N05)(N15) The boat's hard caps (A2): 25 ahead, 20 astern. A misfit afloat has them too (B2).
        s.topSpeedCap = 25.0
        s.reverseSpeedCap = 20.0
        s.maxSpeedFromEngines = 40.0
        s.maxReverseSpeedFromEngines = 40.0
        s.turnSpeed = 1.0
        s.turnAcceleration = 7.0
        s.waterThrustAssist = 8.0
        s.doFluidDrag = false
        s.enginePowerLinear = 120000f
        s.turnAccelDelay = 1.2
    }

    // Airships take BOAT HANDLING as their base and then a short list of flight deltas, below. Those deltas
    // were arrived at by hand in serverAirship over a lot of flying, and they now ship as defaults rather
    // than living only in one person's config file -- a preset nobody else receives is not a preset.
    //
    // The first cut seeded this preset from the retired Vanilla engine numbers and produced an airship that
    // crawled -- ~3 m/s piloted (i.e. baseSpeed and nothing more), ~8 under cruise. The culprit was
    // engineHeatGain 0.03f, and it is the same trap that turnSpeed 3.0 was: Vanilla's numbers were tuned
    // against a law this build no longer runs.
    //
    // An engine's force is lerp(enginePowerLinearMin, enginePowerLinear, heat/100). Heat gains
    // (100*engineHeatChangeExponent - heat*..., + 1) * engineHeatGain per tick -- 11 * gain from cold -- and
    // drains by `consumed`, which is ~0.1 per physics tick spent at throttle. Upstream had deleted that drain
    // (a2f1f7b), so under Vanilla heat only ever climbed and 0.03 was free; this build restored it. At 0.03
    // the gain from cold is 0.33/tick against a drain of ~0.3 plus cooling, so heat never leaves the floor,
    // every engine sits at enginePowerLinearMin -- 10000f, a fiftieth of the 500000f the preset advertised --
    // and enginePowerLinear being high made it worse a second time by lifting the boost threshold
    // (engineBoostOffset * enginePowerLinear) past anything a cold engine can reach.
    //
    // So: engineHeatGain is a floor, not a dial. Below roughly 0.05 an engine cannot outrun its own drain at
    // full throttle, whatever enginePowerLinear says. Raise power, not patience.
    @JvmStatic
    fun airshipDefaults(s: ShipHandling) {
        boatDefaults(s)
        // (N05)(N15) The airship's hard caps (A2): 30 ahead, 20 astern.
        s.topSpeedCap = 30.0
        s.reverseSpeedCap = 20.0
        // Power, because an airship carries its weight on engines rather than on water, and the heat floor
        // above means the way to make one move is more power and not more patience. engineHeatGain itself is
        // deliberately left at the base value -- that is the trap the note describes, not a dial.
        //
        // These numbers are sized against the heat an engine SETTLES at under load (~68 on stock heat
        // settings, see EurekaShipControl.steadyStateHeat), not against a full tank it never reaches. Sized
        // against 100 instead, a hull lands about 11% short of the figure the helm quotes.
        s.enginePowerLinear = 4900000f
        s.enginePowerLinearMin = 245000f
        // Deliberately linear past the threshold. engineBoostExponentialPower squares the surplus, which on a
        // large bank overtook every other term and made five more engines a step change rather than a gain --
        // impossible to tune a speed class around. Zero here; the offset carries the "an airship needs a real
        // bank of engines before it pays off" idea on its own.
        s.engineBoost = 1.0
        s.engineBoostOffset = 8.0
        s.engineBoostExponentialPower = 0.0
        // 40 is a CEILING, not the target: sized so a 35-50 engine hull sits at roughly twice the power ratio
        // and the throttle therefore maps onto speed nearly linearly. Pushed higher, the atan saturates and a
        // few percent of throttle commands nearly full speed -- which is what makes a launch violent and a
        // coast long, because the commanded speed hangs at the top while the throttle bleeds off.
        s.maxSpeedFromEngines = 40.0
        s.maxReverseSpeedFromEngines = 40.0
        // Doubles the stiffness of the velocity controller (acceleration is speedMassScale * velocity error),
        // which firms up stopping far more than it costs on the launch, since a launch is throttle-limited.
        // enginePowerLinear above is scaled to match -- speedMassScale divides engine power as well.
        s.speedMassScale = 2.0
        // Vertical authority: an airship climbs and dives on its own lift rather than on a waterline.
        // (N36) Balloons fly a ship on these (a hybrid on the water on the boat's): the Climb set's defaults.
        s.baseImpulseElevationRate = 15.0
        // (D07) Delivered in full now, so 7.5 keeps the airship's descent where it was (B5): the old controller halved
        // the 15. Moved for files still on 15 by DefaultsChange 6 (EurekaConfigLoader).
        s.baseImpulseDescendRate = 7.5
        s.balloonElevationMaxSpeed = 15.0
        // Quicker than a hull, well short of the engine-independent 24/r ceiling. turnAcceleration is the one
        // that decides whether a sustained hold reaches that ceiling; at 10 it got there in about two seconds,
        // which reads as a ship on a swivel.
        s.turnSpeed = 2.0
        s.turnAcceleration = 4.0
        // Coast-down. (speed) A held W or S opens the throttle in throttleRampSeconds on any hull, unless the ship
        // sets her own Ramp time in the helm's Speed Handling pop-up; what linearMassScaling still decides is her
        // default Release cut-off -- how she carries her way once the key is let go, never longer than
        // throttleCoastMaxSeconds -- and how hard Stabilize brakes: at 2e-4 a 1.5M kg ship draws 300 against
        // linearBaseMass's 70, so halving it is what lets an airship settle sooner than a boat of the same mass.
        s.linearMassScaling = 0.0001
        s.linearBaseMass = 70.0
        // A stronger brake for a hull nobody is steering.
        s.linearStabilizeMaxAntiVelocity = 8.0
        // Restored to the pre-category value: boatDefaults above now sets these for a
        // boat, and this category is built on top of it, so leaving them inherited would
        // hand a boat's tuning to a hull that is not one.
        s.turnAccelDelay = 0.6
    }

    // Submarine handling: boat handling, slowed down, with more vertical authority. Read while a submarine is under
    // water (ControlProfile.SUBMARINE; N38: until submarineSurfaceShare of her is out of it). The depth hold owns the
    // vertical axis, and (N36) runs on these vertical numbers whatever her category: the Dive set's defaults.
    @JvmStatic
    fun submarineDefaults(s: ShipHandling) {
        boatDefaults(s)
        // (N05)(N15) The submarine's hard caps (A2): 15 both ways.
        s.topSpeedCap = 15.0
        s.reverseSpeedCap = 15.0
        s.maxSpeedFromEngines = 40.0
        s.maxReverseSpeedFromEngines = 40.0
        s.turnSpeed = 0.4
        s.turnAcceleration = 6.0
        s.baseImpulseElevationRate = 3.0
        s.baseImpulseDescendRate = 6.0
        s.elevationSnappiness = 1.5
        s.doFluidDrag = true
        // Half a boat's engine power, with the water's own drag on top: a sub is slower than the same hull on
        // the surface, and gets its speed back the way anything does -- more engines. The cap is the shared 40.
        s.enginePowerLinear = 60000f
        s.turnAccelDelay = 0.6
    }

    class Client {
        @JsonSchema(description = "The piloted-ship HUD: speed, altitude and compass heading as small text at the top-center of the screen. One switch for the whole line -- toggled from the helm menu.")
        var displayHud = true

        @JsonSchema(
            description = "How far away a cannonball in flight stays visible, in blocks. Vanilla culled a " +
                "shot-sized entity at about 77 blocks, which made long shots vanish mid-arc. Visibility " +
                "no longer bends to render distance; the server stops tracking shots past 1024 blocks, " +
                "so values beyond that show nothing further. Default 1024."
        )
        var cannonShotRenderDistance = 1024

        @JsonSchema(
            description = "How fast a cannon's barrel visibly swings to a new elevation order, in degrees " +
                "per second, and (0.1.5) how fast the whole gun turns when it is swung left or right. Purely " +
                "cosmetic -- shots always fly at the ordered angle, even mid-swing. At " +
                "the default 35 a lay from level to full elevation takes about 1.3 seconds, and a full " +
                "-45 to +45 traverse about 2.6. Zero or below snaps the gun instantly."
        )
        var cannonBarrelSlewDegreesPerSecond = 35.0

        @JsonSchema(
            description = "(0.1.5) How far away the barrels of cannons on assembled ships are drawn, in blocks; the same " +
                "goes for a whole gun that is swung or manned. Before 0.1.5 it was 64, so a ship further off showed " +
                "no barrels. Guns on ships that are not assembled are ordinary blocks and are not affected: they are " +
                "seen as far as the ship is. Lower it if large fleets cost too much frame rate. Default 1024."
        )
        var cannonRenderDistance = 1024

        @JsonSchema(
            description = "Skip drawing a cannon barrel that is behind you. The barrel is a virtual block " +
                "drawn per gun per frame, and the renderer opts out of chunk-section culling so that a " +
                "long gun is never chopped in half at a section edge -- which also means every gun on " +
                "every loaded ship is drawn whichever way you are facing. On a 120-gun ship that was the " +
                "single largest cost in the frame. The test is a plane through the camera, not a cone, so " +
                "nothing that could appear on screen at any field of view is ever dropped and there is " +
                "no popping at the edge of vision. Off restores the old draw-everything behaviour. " +
                "Default true."
        )
        var cannonBarrelCullBehindCamera = true

        @JsonSchema(
            description = "Draw cannon barrels into the shader SHADOW MAP as well as the visible view. " +
                "Shaders render the world twice, and a barrel is a block entity, so every gun costs twice " +
                "over -- on a sixty-gun ship that second pass was about a fifth of the whole frame, which " +
                "is what made shaders plus a full crew halve the frame rate. Off, a gun still casts the " +
                "shadow of its carriage (ordinary block geometry); it just stops casting a separate one " +
                "for the muzzle. Costs nothing and does nothing without a shader pack."
        )
        var cannonBarrelCastsShadows = false

        @JsonSchema(
            description = "(0.1.4) When a manned cannon is swung left or right (Q / E), turn the whole gun, carriage " +
                "and all, on the block its cart stands on. Off, only the barrel swings and the carriage stays square " +
                "to the deck. Looks only: the shot flies the same either way. Either way a swung gun's carriage is " +
                "drawn like its barrel rather than baked into the chunk, which costs more frame time, so a deck of " +
                "guns left swung is heavier to draw than a straight one. Default true."
        )
        var cannonTraverseWholeGun = true

        @JsonSchema(
            description = "Show every saved ship path in this dimension as a glowing line. Toggled in-game " +
                "with SHIFT+H; a route being recorded or flown is always drawn regardless of this."
        )
        var showAllPaths = false

        @JsonSchema(
            description = "How far away, in blocks, path lines stay visible. Path lines are drawn through " +
                "their own unfogged pipeline with an extended far plane, so this can far exceed your render " +
                "distance. A few thousand line segments costs well under a millisecond. Default 4096."
        )
        var pathRenderDistance = 4096.0

        @JsonSchema(description = "Thickness of drawn path lines. Default 2.0.")
        var pathLineWidth = 2.0

        @JsonSchema(
            description = "How far away, in blocks, crew nameplates stay drawn. Nameplates are toggled with " +
                "SHIFT+C while standing on a ship and show only YOUR crew on THAT ship, so this is purely " +
                "about legibility: a full 32-strong crew seen from across the water is a wall of text. " +
                "Vanilla stops drawing its own name tags at 64. Default 48.0."
        )
        var crewNameplateRange = 48.0

        @JsonSchema(
            description = "Seconds EVERY Armada message stays on screen before fading -- crew, gunnery, " +
                "stores, pirates, the shipwright, all of it. Messages stack rather than overwriting one " +
                "another, so a burst of them is all readable. Was 6.0 and per-feature: the restock receipt " +
                "carried its own 3.5 because six seconds of chest names is clutter, and once one message " +
                "had its own answer the rest wanted one too. One number instead, at the shorter value -- " +
                "raise it if you would rather read than glance. Which messages appear at all is the " +
                "clientMessages block. Default 3.5."
        )
        var messageSeconds = 3.5

        @JsonSchema(
            description = "Unused since 0.1.3, when the Routes wheel (SHIFT+R) replaced the keys that were " +
                "held -- holding SHIFT+R to discard a recording, SHIFT+P to release a route. Kept so a " +
                "config that still has it loads. Default 2.0."
        )
        var pathHoldSeconds = 2.0

        @JsonSchema(
            description = "Whether the ship hotkeys (routes, show routes, follow, crew) require " +
                "Sneak to be held. Keep it on for a keyboard -- the Sneak chord is what stops R, H, F and " +
                "C firing ship actions during ordinary play. Turn it OFF for a controller profile: bind the " +
                "actions to spare buttons in your controller mod and each fires on a plain press, no " +
                "crouch-chord needed. With it off, pressing the bare KEYBOARD keys fires them too, so this " +
                "belongs on the machine the controller is plugged into. Broadside never needed Sneak either " +
                "way. Default true."
        )
        var hotkeysNeedSneak = true

        @JsonSchema(
            description = "Hide the sea inside a hull at the waterline. Without a shaderpack the water that " +
                "landed inside the hull's dry interior is put back per pixel right after the world's water is " +
                "drawn; under a shaderpack that water is never drawn to begin with (the layer is drawn beyond " +
                "the hull and in front of it, in two passes). (0.1.4) While the server's kelpMower is OCCLUDE " +
                "it also hides the world's kelp, seagrass and sea pickles that stand inside a ship's dry air, " +
                "but not under a shaderpack, where they stay visible. Default true."
        )
        var submarineOccluder = true

        @JsonSchema(
            description = "Underwater fog through the windows of a submerged hull (vanilla rendering). The " +
                "camera itself stays 'in air' inside the hull -- no blue overlay, no oxygen meter -- but the " +
                "fog is told the truth, so the sea past the glass goes the biome's underwater colour. Under a " +
                "shaderpack it, and its start and end below, matter only with the legacy underwater look (see " +
                "submarineShaderLegacyUnderwater), where the pack reads that start and end; otherwise the shader " +
                "sub fog (shaderSubFog) has the view. Default true."
        )
        var submarineExteriorFog = true

        @JsonSchema(
            description = "Where that underwater fog STARTS, in blocks from the camera, while inside a submerged " +
                "hull. Fog is by distance, so this is the clear zone. Under a shaderpack with the legacy underwater " +
                "look, keep it about the size of the interior so nothing inside is fogged, at the cost of the water " +
                "just outside the glass being clear for the same distance. Without one, the start is held past her " +
                "interior anyway. " +
                "Default 10."
        )
        var submarineFogStart = 10.0

        @JsonSchema(
            description = "Where that underwater fog is FULL, in blocks from the camera, while inside a submerged " +
                "hull. Smaller is murkier. Without a shaderpack these two are the plain sea around the clarity " +
                "sphere below: its look outside the sphere, and the whole look at 0 chunks. Default 48."
        )
        var submarineFogEnd = 48.0

        // (N41) The clarity sphere, vanilla rendering only: SubFogSphere has the model, fabric's SubFogClient the rest.
        @JsonSchema(
            description = "Clarity sphere of a submerged submarine (vanilla rendering, no shaderpack): how far it " +
                "reaches past her hull, in chunks. Centred on the middle of her sub air, it thins the sea inside " +
                "it, the more the nearer its centre, so the water around her reads clearer than the plain sea (the " +
                "start and end above). The fog is full no farther out than the plain fog's length (end less start " +
                "above) past its edge, or the plain end if that is farther, so what lies beyond stays hidden. " +
                "Seen from inside her sub air, and from a third-person camera swung out into the sea beside her. " +
                "With Voxy drawing its distant terrain, Armada fogs that terrain by the sphere too, so a bigger " +
                "sphere sees farther into it, as far as Voxy draws. Otherwise nothing past the render distance is " +
                "drawn with this fog, so the sphere is cut there. The same cut holds under a Voxy version Armada " +
                "cannot fog, unless Voxy's 'Enable environmental fog' is on, which moves it out to where Voxy's own " +
                "fog stops: 1.73 times the larger of the render distance and 20 chunks (about 554 blocks up to 20 " +
                "chunks). " +
                "Her own interior comes first: from inside her the fog starts past it, so in a long sub the fog " +
                "can end farther out than these limits. " +
                "0 turns the sphere off: the start and end above alone, cut the same way, the start held past her " +
                "interior. " +
                "0 to 2048. Default 16."
        )
        var submarineFogClarityChunks = 16

        @JsonSchema(
            description = "Strength of the sea at the centre of that clarity sphere, in percent of the plain sea; " +
                "it thickens in a straight line out to submarineFogEdgeStrength at the edge. Vanilla draws one fog " +
                "from a start to an end, so the two strengths shape that one fog: it starts where the plain sea's " +
                "does (held past her interior from inside her) and ends where it best follows the sea they " +
                "describe, never nearer than the plain end except where it is cut (see " +
                "submarineFogClarityChunks). Lower sees farther, up to any cut named there; 100 is the plain sea. " +
                "1 to 100. Default 10."
        )
        var submarineFogCenterStrength = 10.0

        @JsonSchema(
            description = "Strength of the sea at the edge of that clarity sphere, in percent of the plain sea. " +
                "Lower lets the one fitted fog end farther out, up to the limit past the edge named under " +
                "submarineFogClarityChunks, so there is no step at the edge: the fog runs across it. Once the end " +
                "reaches that limit, lower edges look alike: below about 80 with the default radius and centre " +
                "strength, seen from her pocket, and from higher up for a bigger sphere. Any cut named under " +
                "submarineFogClarityChunks can hide the difference too. Never below the centre's: a lower edge " +
                "counts as the centre's strength. 1 to 100. Default 100."
        )
        var submarineFogEdgeStrength = 100.0

        // (N45) The hull fog, vanilla rendering only: fabric's HullFogClient draws it, SubFogClient measures her.
        @JsonSchema(
            description = "Hull fog (vanilla rendering, no shaderpack): aboard a boat with hull air -- in her " +
                "hull air, at her wheel or a seat, or on her inside her influence border, and not in the sea -- " +
                "the sea seen past her hull is fogged as from inside a submerged submarine, with the camera in air, " +
                "below the waterline or above it, from any deck. Inside her stays clear. Its clarity sphere is " +
                "centred on the middle of her hull air and takes the start, end and strengths of the sub fog above; " +
                "only its radius is its own (hullFogClarityChunks). Leaving her into the sea gives the vanilla sea. " +
                "Default true."
        )
        var hullFog = true

        @JsonSchema(
            description = "How far the hull fog's clarity sphere reaches past her hull, in chunks, as " +
                "submarineFogClarityChunks does for a submerged submarine. 0 is the plain sea (the start and end " +
                "above alone). 0 to 2048. Default 4."
        )
        var hullFogClarityChunks = 4

        // (N46) The hull fog's look for a submarine whose own sub fog does not apply.
        @JsonSchema(
            description = "Sub surface fog (vanilla rendering, no shaderpack): the hull fog's look aboard a " +
                "submarine whose sub fog does not apply, that is with the camera not under water in her sub air: on " +
                "her deck or bridge, or in her air above the surface. Once the camera goes under in her air, her own " +
                "sub fog takes over as before. Its radius is its own (submarineSurfaceFogClarityChunks). Default true."
        )
        var submarineSurfaceFog = true

        @JsonSchema(
            description = "How far the sub surface fog's clarity sphere reaches past her hull, in chunks. 0 is " +
                "the plain sea (the start and end above alone). 0 to 2048. Default 4."
        )
        var submarineSurfaceFogClarityChunks = 4

        @JsonSchema(
            description = "With a shaderpack active, the interior of a submerged hull is shown to the pack as air " +
                "(no underwater tint or fog inside), with the ship's glass drawn through the pack's own glass " +
                "program after the world's water. Needs VS2's translucent route through the pack's water program " +
                "and a pack that maps minecraft:water; without either, or with this off, the legacy look below is " +
                "used while the shader fog (shaderFog) is off or cannot draw. Default true."
        )
        var submarineWindowWater = true

        @JsonSchema(
            description = "With window water on, also lay a sheet of the pack's water just inside each submerged " +
                "window, so the pack shades the sea past the glass as water seen from under the surface. The " +
                "sheets take the pack's full water look -- reflections, ripple, absorption -- which reads as an " +
                "aquarium wall in most packs, so they are off unless asked for. Not shown while the shader fog " +
                "(shaderFog) draws. Default false."
        )
        var submarineWindowSheets = false

        @JsonSchema(
            description = "With a shaderpack active, also run the pocket occluder for a hull at the waterline " +
                "(draws the world's water twice, beyond the hull and in front of it, so the surface never cuts " +
                "through the rooms). Experimental. Default false."
        )
        var submarineShaderOccluder = false

        @JsonSchema(
            description = "With a shaderpack active, keep the world's water out of a hull's dry interior wherever " +
                "solid hull stands behind it: the depth buffer is masked over the hull's dry air before the " +
                "world's water is drawn and put back right after, so the sea's surface does not cut through a " +
                "hold or a cabin. The surface is also hidden where it crosses the room itself, whatever stands " +
                "behind it (glass, an open hatch); waves a pack moves more than a few centimetres are not " +
                "covered. Not used while the experimental occluder above is on. Default true."
        )
        var submarineShaderMask = true

        @JsonSchema(
            description = "With a shaderpack active, let the pack believe the eye is under water while inside a " +
                "submerged hull -- the whole screen gets its underwater look, interior included. The shader fog " +
                "(shaderFog) stands down then. The same look shows while shaderFog is off or cannot draw and window " +
                "water is off or unavailable. Nothing without a shaderpack. Default false."
        )
        var submarineShaderLegacyUnderwater = false

        // (0.1.5) The shader fog, under an Iris shaderpack only: fabric's ShaderFogOverlay and ShaderFogGl. The fogs
        // above are vanilla rendering's; this one is drawn by Armada over the pack's finished frame.
        @JsonSchema(
            description = "(0.1.5) Underwater fog through the windows of a submerged hull under a shaderpack, any " +
                "pack, with nothing needed from the pack. Armada draws it over the pack's finished picture: the sea " +
                "past her glass, past an open door, and the far view fade to the sea colour below by how much sea " +
                "lies between the camera and what is seen, while her inside stays as the pack draws it. This is the " +
                "switch for all of the shader fog (and her glass seen by a swimmer); under it, shaderSubFog switches " +
                "the view from under the water in a sub's air, shaderSubFog2 the rest of a submarine, and " +
                "shaderHullFog a boat with hull air. The legacy underwater look (submarineShaderLegacyUnderwater) stands it " +
                "down under the water in a sub's air. VS2 drawing ships' glass before the world's water (its " +
                "renderShipTranslucentViaShaderpack off) stands all of it down, which leaves the pack's own look. The vanilla " +
                "fogs' settings (submarineExteriorFog and the rest above) do not drive it. Nothing without a " +
                "shaderpack. Default true."
        )
        var shaderFog = true

        // (0.1.5) The shader sub fog: the vanilla sub fog's command mirrored for shaderFog's dived fog, with values of
        // its own (fabric's ShaderFogOverlay and ShaderFogGl).
        @JsonSchema(
            description = "(0.1.5) The shader sub fog: the shader fog seen from under the water inside a submarine's " +
                "sub air, her top above the surface or not, under a shaderpack. Off, that view is left to the pack: " +
                "no fog of Armada's, her glass not drawn again, the pack's own look, but for the hull light " +
                "(shaderFogHullLight), which keeps its own switch. The rest of her, above the water, is " +
                "shaderSubFog2's. A swimmer's view of her glass goes by shaderFog alone. Default true."
        )
        var shaderSubFog = true

        @JsonSchema(
            description = "(0.1.5) Where the shader sub fog STARTS, in blocks of sea: along each line of sight, this " +
                "much of the sea outside her dry air (nearest first) stays clear before the fog begins. Her own " +
                "interior is never fogged, whatever this is. Also used by shaderSubFog2 and shaderHullFog. 0 or " +
                "more, below shaderSubFogEnd. Default 0."
        )
        var shaderSubFogStart = 0.0

        @JsonSchema(
            description = "(0.1.5) Where the shader sub fog is FULL, in blocks of sea: the view is wholly the sea " +
                "colour once this much sea in all lies along the line of sight, from her shell outwards, the clear " +
                "blocks of the start above included (start 10, end 96: clear for 10 blocks, full at 96). Smaller " +
                "is murkier: the sea's absorption per block is the approved look's (0.25 of the base 0.392389, " +
                "0.108329 and 0.0660636 per block, red, green, blue) times 96 over the end less the start, so start " +
                "0 and end 96 are that look exactly, and from halfway between the start and the end the fog also " +
                "runs on to the full colour by the end. Inside a clarity sphere (below) the sea fogs less, so the " +
                "full colour comes farther out. Where nothing more is drawn, a sea clearer than the plain one (a " +
                "start over 0, more than 96 blocks from start to end, or a clarity sphere) is wholly its colour, " +
                "fading in over the last tenth before that (4 to 64 blocks) as vanilla's own fog does: that is the " +
                "render distance, or, with Voxy and a pack it can draw in, the end of its distant terrain. Also used " +
                "by shaderSubFog2 and shaderHullFog. More than shaderSubFogStart. Default 96."
        )
        var shaderSubFogEnd = 96.0

        @JsonSchema(
            description = "(0.1.5) Clarity sphere of the shader sub fog: how far it reaches past her hull, in " +
                "chunks. It is the vanilla sub fog's sphere (submarineFogClarityChunks), with its own size: centred " +
                "on the middle of her sub air, reaching the farthest corner of her block box from there plus 16 " +
                "blocks a chunk. The sea in it is thinner than the plain sea (the start and end above), by the " +
                "strengths below, so the water around her reads clearer and the view reaches farther, as far as " +
                "anything is drawn (see shaderSubFogEnd). This is the size while she is wholly under the water; at " +
                "the surface it is shaderSubFog2ClarityChunks, and the one goes over into the other over the first " +
                "16 blocks of a dive. 0 turns it off: the start and end above alone. 0 to 2048. Default 6."
        )
        var shaderSubFogClarityChunks = 6

        @JsonSchema(
            description = "(0.1.5) Strength of the sea at the centre of the shader sub fog's clarity sphere, in " +
                "percent of the plain sea: what stands there is fogged this much of what it would be in the plain " +
                "sea at the same distance, as in the vanilla sub fog. It rises in a straight line to " +
                "shaderSubFogEdgeStrength at the sphere's edge, and past the edge the sea goes back to the plain one. " +
                "Lower sees farther; 100 is the plain sea (then the sphere changes nothing). Also used by " +
                "shaderSubFog2 and shaderHullFog. 1 to 100. Default 30."
        )
        var shaderSubFogCenterStrength = 30.0

        @JsonSchema(
            description = "(0.1.5) Strength of the sea at the edge of the shader sub fog's clarity sphere, in " +
                "percent of the plain sea. Never below the centre's: a lower edge counts as the centre's strength. " +
                "Also used by shaderSubFog2 and shaderHullFog. 1 to 100. Default 90."
        )
        var shaderSubFogEdgeStrength = 90.0

        // (0.1.5) The shader sub fog 2 and the shader hull fog: the vanilla sub surface fog's and hull fog's commands
        // mirrored for the shader fog, each with its own switch and radius (fabric's ShaderFogOverlay and ShaderFogGl).
        @JsonSchema(
            description = "(0.1.5) The shader sub fog 2: the shader fog of a submarine at the surface while the camera is not under " +
                "water in her sub air -- her rooms above the surface, her bridge, her deck, and from outside, from a dock or " +
                "the air -- under a shaderpack. The sea seen through her, past her glass or down an open hatch, is fogged as the shader sub fog fogs it, with that fog's start, " +
                "end and strengths; the sea seen over her side is left to the pack's own water. Once the camera goes under " +
                "in her sub air, the shader sub fog above takes over. Default true."
        )
        var shaderSubFog2 = true

        @JsonSchema(
            description = "(0.1.5) How far the shader sub fog 2's clarity sphere reaches past her hull, in chunks: the shader sub " +
                "fog's sphere (shaderSubFogClarityChunks) with its own size, and that one's strengths, so it changes nothing " +
                "while shaderSubFogCenterStrength is 100. It is hers on both sides of the water's level while she lies at the " +
                "surface, and goes over into shaderSubFogClarityChunks as she dives. 0 is the plain sea alone. 0 to 2048. " +
                "Default 6."
        )
        var shaderSubFog2ClarityChunks = 6

        @JsonSchema(
            description = "(0.1.5) The shader hull fog: the shader fog of a boat with hull air under a shaderpack, seen from her hold " +
                "under the waterline, her rooms above it, her deck or from outside. The sea seen through her, past her glass or " +
                "down an open hatch, is fogged as the shader sub fog fogs it, with that fog's start, end and strengths; the " +
                "sea seen over her side is left to the pack's own water. Default true."
        )
        var shaderHullFog = true

        @JsonSchema(
            description = "(0.1.5) How far the shader hull fog's clarity sphere reaches past her hull, in chunks: as " +
                "shaderSubFog2ClarityChunks, centred on the middle of her hull air. 0 is the plain sea alone. 0 to 2048. " +
                "Default 6."
        )
        var shaderHullFogClarityChunks = 6

        @JsonSchema(
            description = "(0.1.5) The shader fog's sea colour at night near the surface, as an sRGB hex colour such " +
                "as 1D3554 (a leading # is accepted). By day it is brightened by shaderFogDayBrightness, and deeper " +
                "down it darkens toward shaderFogDepthMin of itself. Where the pack's own underwater colour has " +
                "been measured (shaderFogMeasure), that is used instead. With part of her above the water (the shader " +
                "hull fog, always, and the two sub fogs) it is always this colour, brightened by day, and a dive goes over " +
                "from it into the measured one, or the darker one of the deep, within 48 blocks. Default 1D3554."
        )
        var shaderFogColor = "1D3554"

        @JsonSchema(
            description = "(0.1.5) How much brighter that sea colour is at noon near the surface, as a multiplier on " +
                "its linear brightness. It eases back toward the night colour with depth, and rain dims it as it " +
                "dims the day. A measured colour (shaderFogMeasure) is kept as at night by this same curve and " +
                "brightened by it again when used. 1 keeps the night colour all day. 1 to 10. Default 3."
        )
        var shaderFogDayBrightness = 3.0

        @JsonSchema(
            description = "(0.1.5) Mix the shader fog into the pack's picture in linear light (its sRGB colours " +
                "decoded first), the way its look was tuned. Off mixes the sRGB values as they are stored. " +
                "Default true."
        )
        var shaderFogLinearBlend = true

        @JsonSchema(
            description = "(0.1.5) Draw her glass again over that shader fog, so its frames and streaks stay visible " +
                "where the sea behind it is thick (the sky through her roof, the open sea ahead), where the fog " +
                "would otherwise paint the pack's own glass over with the sea colour. Her translucent blocks (clear " +
                "glass and panes among them), lit the way vanilla lights them; while it can, the pack is kept from " +
                "drawing her glass at all, so the glass is the same over near kelp and far sea and carries none of " +
                "the pack's sky reflections. " +
                "Where it can not (water or other blocks aboard it can not draw, a very large hull), the glass " +
                "around her dry air fades back to the pack's own where the sea behind is thin. With the camera in a " +
                "sub's air under the water, her top above the water or not, and elsewhere on or near a sub or a boat " +
                "with hull air (shaderSubFog2, shaderHullFog) where her glass looks onto the sea. " +
                "Swimming near a dived sub, her glass seen from outside is drawn again too (and kept from the " +
                "pack, so it shows none of the pack's sky reflections), fogged by shaderFogSwimEnd and lit by the " +
                "sea's light at her; where the pack's glass can not be kept out it is left as the pack draws it. " +
                "Default true."
        )
        var shaderFogGlass = true

        @JsonSchema(
            description = "(0.1.5) How bright that redrawn glass is, as a multiplier on its vanilla-lit colour. " +
                "0 to 4. Default 1."
        )
        var shaderFogGlassBrightness = 1.0

        @JsonSchema(
            description = "(0.1.5) Swimming near a dived sub under a shaderpack, how many blocks of sea it takes for " +
                "her redrawn glass to fade wholly into the sea colour, the way the pack's own underwater fog fades " +
                "what lies around her: it runs on to the full colour from half this. 4 to 256. Default 48."
        )
        var shaderFogSwimEnd = 48.0

        @JsonSchema(
            description = "(0.1.5) How dark the shader fog's sea colour gets deep down where nothing of the pack's " +
                "own underwater colour has been measured: shaderFogColor (brightened by day) times this where no " +
                "sky light reaches the water (from about 15 blocks down), easing up to the full colour at the " +
                "surface by the world's sky light at the camera. Where the pack's colour was measured only nearer " +
                "the surface (or only deeper), it also sets how much darker (or brighter) that colour is carried to " +
                "the camera's depth, so it still matters inside a deep sub once something is measured. 0 to 1. " +
                "Default 0.35."
        )
        var shaderFogDepthMin = 0.35

        @JsonSchema(
            description = "(0.1.5) Measure the shaderpack's own underwater fog colour now and then while swimming " +
                "(at least 4 blocks under the surface, looking out level to the open sea), kept for the session by " +
                "the world's sky light at the camera, so the shader fog seen from inside a dived sub, and her " +
                "redrawn glass seen while swimming, take the pack's own water colour at that depth. Off uses " +
                "shaderFogColor, shaderFogDayBrightness and shaderFogDepthMin alone. Default true."
        )
        var shaderFogMeasure = true

        @JsonSchema(
            description = "(0.1.5) The sky light a shaderpack is told there is at your eye while you are in a dived sub's " +
                "dry air (at most: never more than there is at the sea's surface above you). From about 15 blocks down " +
                "the world's own is 0, and packs then take the sub for a cave: a few seconds after a dive they lay " +
                "cave fog over the seabed, and they take the sun off it. 15 is open light, so the seabed goes on " +
                "looking as it does from the surface. 1 only keeps most of the cave fog away. 0 leaves the world's own. " +
                "0 to 15. Default 15."
        )
        var shaderFogEyeLight = 15

        @JsonSchema(
            description = "(0.1.5) Under a shaderpack only, while a sub is dived: the faces of her blocks that look " +
                "out into the sea are drawn with the sea's sky light at her (the world's, at her middle) instead of " +
                "the open sky her blocks have where they really are, so the pack stops lighting and sky-reflecting " +
                "her hull as if she lay in the open air (a hull glowing bright cyan deep down, the open sky " +
                "reflected on her sides). Faces that look into her dry air keep their light, so her cabin looks as " +
                "before. Render-only: nothing about her blocks or the world changes, only how her hull is drawn, " +
                "and nothing at all without a shaderpack or with shaderFog off. Water and lava blocks aboard her " +
                "keep their light. Changing it lights her meshes again, a few sections a frame, so a big sub takes " +
                "a moment. Default false: it changes her look in every pack, the ones that drew her well without " +
                "it included."
        )
        var shaderFogHullLight = false

        // (0.1.4) Ship lamp light on nearby mobs: fabric's MixinEntityRendererShipLampLight, after the VS2 port's
        // entity_ship_light hook (which lights only what stands inside a ship's box).
        @JsonSchema(
            description = "(0.1.4) Mobs swimming or walking near a ship take the light of her lamps: a fish, squid or " +
                "drowned beside a lit submarine, or a mob passing a lantern-hung hull, is drawn lit instead of dark. " +
                "The light is read from her own blocks, so it fades over the same up to 15 blocks a lamp's light " +
                "does, her hull shades it as it shades her deck, and her glass lets it out. Mobs, players, dropped " +
                "items and other entities take it; the seabed and plants stay dark, as does every other world " +
                "block. Looks only, on this computer: mob spawning and plant growth still see the world's own light. " +
                "Off, only what stands inside her block box takes her light, as before. Cheap: one light read per " +
                "nearby ship for each mob on screen. Default true."
        )
        var shipLampsLightMobs = true

        // (0.1.4) Ship influence. On 1.21.x the six influenceExtend faces live in VS2's valkyrienskies_client.json; this
        // switch is Armada's, read by ShipInfluence (and so by the VS2 port's carry test and border wireframe, through
        // MixinEntityDraggerDynamicInfluence and MixinShipInfluenceBorderRenderer). 1.20.1 keeps the faces here.
        @JsonSchema(
            description = "(0.1.4) Size each ship's influence border by her length: how far past her hull a moving " +
                "ship keeps carrying you while you are airborne. A raft or small boat gets 2 blocks, a medium ship " +
                "about 4 to 6, a large one 6 to 8, and the biggest up to 12, worked out from the longest side of her " +
                "block box as clamp(round(1.15 x square root of length - 3.4), 2, 12). It replaces the fixed 2 blocks " +
                "on the four sides and the top; the bottom keeps its configured value. The per-face influenceExtend " +
                "settings still shift it: a face set to 3 adds one block to that face of every ship, 0 takes two off. " +
                "The border wireframe (/vs influence-border true) draws each ship's own box. Off, every ship uses " +
                "the configured faces as they are. A dedicated server reads this from its own file (on by default), " +
                "so with the default faces both sides agree. Default true."
        )
        var dynamicInfluence = true
    }

    /**
     * Per-subcategory switches for the things the mod REPORTS. See the KDoc on [MESSAGES].
     *
     * Grouped by what the message is about, not by where in the code it comes from, because "I do not want
     * to hear about crew deaths" is a sentence about crew deaths and not about `CrewRegistrationsFabric`.
     * How long each one holds is [Client.messageSeconds]; whether it appears at all is here.
     */
    class Messages {

        // region Crew
        @JsonSchema(
            description = "Report when a hand signs on or is paid off, and what the articles then muster. " +
                "The confirmation for a deliberate act, so it is mostly worth having -- turn it off if you " +
                "recruit in batches and would rather read the crew menu once than forty lines in a row. " +
                "Default true."
        )
        var crewRecruiting = true

        @JsonSchema(
            description = "Report when a crew member is lost and their berth falls vacant. This is the one " +
                "that fires HARDEST, and it fires worst in a boarding action -- a dozen hands can go in as " +
                "many seconds, one line each, on top of everything else being said at the time. Turning it " +
                "off loses the line and never the berth: the articles are kept either way and the crew menu " +
                "still reads true. Default true."
        )
        var crewDeaths = true

        @JsonSchema(
            description = "Report a berth bought with a Heart of the Sea, and the new size of the largest " +
                "crew you can muster. Rare and deliberate -- the refusal when the articles are already " +
                "full is a separate line and always shows. Default true."
        )
        var crewBerths = true

        @JsonSchema(
            description = "Report the result of a muster: who came aboard, who was already there, who was " +
                "paid off for want of a berth. One line at the end of an assembly, a summon or a bottle " +
                "coming out, not one per hand. Default true."
        )
        var crewMuster = true

        @JsonSchema(
            description = "Report a crew member changing duty -- to the guns, to the fire watch, off duty " +
                "-- and being locked or unlocked against bulk orders. One line per villager, so a captain " +
                "re-organising a full crew from the manifest is the case for turning it off. Default true."
        )
        var crewDuties = true

        @JsonSchema(
            description = "Report the fire party putting fires out. Fires come in bursts, and this is one " +
                "line per pass to EVERYONE aboard -- so on a ship taking incendiary fire it is the second " +
                "noisiest thing after the deaths themselves. Default true."
        )
        var crewFireBrigade = true

        @JsonSchema(
            description = "Report the crew nameplates being marked on or off with the crew key. Default true."
        )
        var crewMarkers = true

        @JsonSchema(
            description = "Report a crew standing down into the articles -- which happens three different " +
                "ways: a ship disassembled, a ship bottled, or a hull broken up by a shipwright. Its own " +
                "key rather than one of the three above, because it is the same event whichever door it " +
                "came through. Default true."
        )
        var crewStandDown = true
        // endregion

        // region Gunnery
        @JsonSchema(
            description = "Report a broadside going off: how many guns spoke of how many, and how many " +
                "stood unmanned. Sent to the whole deck, so a passenger on a fighting ship hears every " +
                "volley. Default true."
        )
        var gunneryBroadside = true

        @JsonSchema(
            description = "Report the Fire at Will standing order being given or lifted. Twice a battle at " +
                "most, and it is a standing order -- worth knowing it is still standing. Default true."
        )
        var gunneryFireAtWill = true

        @JsonSchema(
            description = "Report gunners taking or leaving their stations, one line per villager. Manning " +
                "a two-decker in one order is the case for turning this off. Default true."
        )
        var gunneryStations = true

        @JsonSchema(
            description = "Report a battery being laid to an elevation or set to a powder measure. One " +
                "line per bulk order, not per gun. Default true."
        )
        var gunneryOrders = true

        @JsonSchema(
            description = "Report a gunner standing down because the gun they served is gone. Fires when a " +
                "battery is shot away, which is exactly when the HUD is busiest. Default true."
        )
        var gunneryGunLost = true
        // endregion

        // region Stores
        @JsonSchema(
            description = "Report what a restock or refuel actually moved -- how many guns were loaded " +
                "with what, or how many engines were stoked. The first line of the receipt; the second is " +
                "storesReceipts. Default true."
        )
        var storesResults = true

        @JsonSchema(
            description = "Show the second line of a restock: which numbered chests the stock came out of " +
                "and went back into. Replaces the old server-side restockMessages, which switched receipts " +
                "off for a whole world at once -- a HUD is a per-player thing, so the switch belongs where " +
                "the reading happens. A captain who knows their own hold plan is the case for turning it " +
                "off. Default true."
        )
        var storesReceipts = true
        // endregion

        // region Pirates
        @JsonSchema(
            description = "Report a pirate taking up the chase, and losing it again. Default true."
        )
        var piratesPursuit = true

        @JsonSchema(
            description = "Report the turns of a fight for a pirate hull: her crew wiped, her wheel open " +
                "to be taken, a fresh crew mustered, her wheel finally given out. Default true."
        )
        var piratesConquest = true

        @JsonSchema(
            description = "Show the countdown while your ship sits inside a sleeping pirate's water. It is " +
                "a running prompt rather than a one-shot, so it refreshes every tick you stay. Turning it " +
                "off does not stop them waking -- it stops the warning. Default true."
        )
        var piratesZones = true
        // endregion

        // region Following another ship
        @JsonSchema(
            description = "Report a ship being put into pursuit of another, or breaking off. Told to both " +
                "decks, so the ship being followed hears it too. Default true."
        )
        var followBinding = true

        @JsonSchema(
            description = "Report how a pursuit is going: coming alongside, circling a stopped leader, " +
                "falling astern, losing contact. Default true."
        )
        var followStatus = true
        // endregion

        // region Recorded routes
        @JsonSchema(
            description = "Report a route recording starting, saving or being discarded. Default true."
        )
        var routesRecording = true

        @JsonSchema(
            description = "Report a ship flying a route: engaging, holding at a recorded stop, being " +
                "released, resuming after a world reload. Default true."
        )
        var routesReplay = true

        @JsonSchema(
            description = "Report routes being shown or hidden with the route key. Default true."
        )
        var routesVisibility = true
        // endregion

        // region Cruise control
        @JsonSchema(
            description = "Report cruise control and auto-pilot being engaged and disengaged. Default true."
        )
        var cruiseStatus = true

        // (halt) The halt line (the Fabric client's HelmKeys and PathHud).
        @JsonSchema(
            description = "Show the small Halting / Halted line above the hotbar while H is held at a helm. " +
                "Default true."
        )
        var helmHalt = true

        // (0.1.4) The helm-lost countdown (ShipFoundering, PathHud's countdown slot).
        @JsonSchema(
            description = "Show the small countdown above the hotbar when a ship you are aboard or near loses her last " +
                "helm: Helm lost - sinking in 5, 4, 3, 2, 1 (falling, for an airship in the air), before she goes " +
                "down. Not shown for a hull with no ship parts at all (a hull marked as a submarine always shows " +
                "it). Default true."
        )
        var helmLost = true
        // endregion

        // region Shipwright
        @JsonSchema(
            description = "Report plans being filed, discarded, or saved beside the original. Default true."
        )
        var shipwrightPlans = true

        @JsonSchema(
            description = "Report materials handed to a shipwright, the fee taken, and how much of the " +
                "bill is settled. Fires once per handover, and a hull is paid for over many trips. " +
                "Default true."
        )
        var shipwrightMaterials = true

        @JsonSchema(
            description = "Report a commissioned ship being built beside the bench or handed over bottled. " +
                "Default true."
        )
        var shipwrightDelivery = true

        @JsonSchema(
            description = "Report plans being altered, reset, or drawn up onto a fresh page, and materials " +
                "handed back when a row is struck off. Default true."
        )
        var shipwrightAlterations = true
        // endregion

        // region Repair
        @JsonSchema(
            description = "Report materials handed over toward a repair, and how much of it they cover. " +
                "Default true."
        )
        var repairProgress = true

        @JsonSchema(
            description = "Report a hull mended, and how many blocks went back into her. Default true."
        )
        var repairComplete = true

        @JsonSchema(
            description = "Report a partial repair: what the pot covered, and how much of the hull is " +
                "still wanting. Default true."
        )
        var repairPartial = true
        // endregion

        // region Salvage
        @JsonSchema(
            description = "Report a hull broken up: how many kinds are waiting to be claimed, and what is " +
                "being kept whole rather than counted. Default true."
        )
        var salvageDismantle = true

        @JsonSchema(
            description = "Report salvage carried aboard or thrown back into the sea, one line per claim. " +
                "Clearing a long claim list is the case for turning it off. Default true."
        )
        var salvageClaims = true
        // endregion

        // region Ship bottles
        @JsonSchema(
            description = "Report a bottle being marked with a ship's wheel. Default true."
        )
        var bottleMarking = true

        @JsonSchema(
            description = "Report a ship going into the bottle, and her crew standing down with her. " +
                "Default true."
        )
        var bottleCapture = true

        @JsonSchema(
            description = "Report a ship coming back out of the bottle. Default true."
        )
        var bottleRelease = true
        // endregion

        // region Blueprints
        @JsonSchema(
            description = "Report a blueprint being drafted from a ship's wheel. Default true."
        )
        var blueprintDrafting = true
        // endregion
    }

    /**
     * The settings a ship reads its HANDLING off: engine force and heat gain, speed caps, throttle ramp,
     * turning, stabilization, vertical response and thrust assists.
     *
     * Split out from [Server] so the three category blocks in the config file carry ONLY the keys a category
     * actually governs. They used to be full copies of [Server], which wrote every global key into all three
     * -- inert copies that read like knobs, so tuning a cannon in `serverAirship` looked like it should work
     * and silently did nothing. A separate type makes that a compile error rather than a puzzle.
     *
     * [Server] extends this, so EurekaConfig.SERVER still answers for both halves: its handling half is the
     * reference tuning the three presets are seeded from, and the fallback an engine reads when it is not on
     * a ship at all.
     */
    open class ShipHandling {

        @JsonSchema(description = "Movement power per engine when heated fully")
        var enginePowerLinear: Float = 100000f

        @JsonSchema(description = "Movement power per engine with minimal heat")
        var enginePowerLinearMin: Float = 10000f

        @JsonSchema(description = "The amount of heat a gain per tick (when burning)")
        var engineHeatGain = 0.09f

        @JsonSchema(description = "Extra engine power for when having multiple engines per engine")
        var engineBoost = 4.0

        @JsonSchema(description = "At what amount of engines the boost will start taking effect")
        var engineBoostOffset = 5.0

        @JsonSchema(description = "The final linear boost will be raised to the power of 2, and the result of the delta is multiple by this value")
        var engineBoostExponentialPower = 0.000001

        // These are real m/s now. They used to be tripled by baseSpeed on the way into the physics, so the
        // old 24.0/12.0 delivered ~72/~36; the defaults are raised to match, leaving ship speeds unchanged.
        @JsonSchema(
            description = "The engine curve's own ceiling in m/s: the speed her engines approach with mass and " +
                "engine count (more engines, lighter hull: nearer it). Her hard top speed is topSpeedCap."
        )
        var maxSpeedFromEngines = 40.0

        @JsonSchema(
            description = "The engine curve's own ceiling astern in m/s. Her hard top speed astern is reverseSpeedCap."
        )
        var maxReverseSpeedFromEngines = 36.0

        // (N05)(N15) The hard caps, one table for all three versions (A2, 12-07): new keys, so they reach existing
        // files on their own. Per category in boatDefaults / airshipDefaults / submarineDefaults; this base value is
        // a misfit's on land and the fallback.
        @JsonSchema(
            description = "Hard top speed ahead in m/s: however many engines she carries, a ship goes no faster -- a " +
                "powerful one reaches it part-way through the throttle -- and the helm's Top Speed and a typed " +
                "cruise speed stop at it. Per category: airship 30, boat 25, submarine 15. In server it is the " +
                "cap of a hull with no floaters and no balloons out of the water (30); afloat such a hull counts as " +
                "a boat. A hybrid eases from one cap to the other as she crosses the waterline. Default 30."
        )
        var topSpeedCap = 30.0

        @JsonSchema(
            description = "Hard top speed astern in m/s, never above topSpeedCap. Per category: airship 20, boat 20, " +
                "submarine 15. Default 20."
        )
        var reverseSpeedCap = 20.0

        @JsonSchema(description = "The speed at which the ship stabilizes")
        var stabilizationSpeed = 10.0

        @JsonSchema(description = "how much the mass decreases the speed.")
        var speedMassScale = 1.0

        // The velocity any ship at least can move at.
        @JsonSchema(description = "The speed a ship with no engines can move at")
        var baseSpeed = 3.0

        @JsonSchema(description = "Forward/backward thrust multiplier for a ship grounded on land, to overcome ground friction. 1 = no assist")
        var landThrustAssist = 5.33

        @JsonSchema(description = "Forward/backward thrust multiplier for a ship travelling on water. 1 = no assist")
        var waterThrustAssist = 8.0

        // Sensitivity of the up/down impulse buttons.
        // TODO maybe should be moved to VS2 client-side config?
        // (D07)(N08) Delivered in full now: the controller used to halve all three. A value tuned by hand before that
        // now gives twice what it gave (only the untouched airship descent is moved, DefaultsChange 6), so each
        // description says so: halve it to keep the old feel.
        @JsonSchema(
            description = "Climb rate in m/s with Space held, before the balloons' bonus (balloonElevationMaxSpeed). " +
                "She climbs at the rate she is asked for, never faster than 10 m/s or her top speed with the " +
                "engines running now, and only as fast as her spare balloon lift can carry her. Since 0.1.3 " +
                "(12-08) it is delivered in full, where she used to make half of it: halve a value set by hand " +
                "before then to keep its old feel. Balloons fly a ship on serverAirship's (a hybrid on the water " +
                "on serverBoat's until she is clear of it), and a submarine's depth hold uses serverSubmarine's " +
                "whatever her category, unless her helm's Climb or Dive Handling sets her own."
        )
        var baseImpulseElevationRate = 5.0

        @JsonSchema(
            description = "Descent rate in m/s with V held, eased in so her balloons never let go at once, and " +
                "never faster than 10. Airships 7.5. Since 0.1.3 (12-08) it is delivered in full, where she used " +
                "to make half of it: halve a value set by hand before then to keep its old feel (an airship's " +
                "untouched 15 is moved to 7.5 for you). Balloons fly a ship on serverAirship's (a hybrid on the " +
                "water on serverBoat's until she is clear of it), and a submarine's depth hold uses " +
                "serverSubmarine's whatever her category, unless her helm's Climb or Dive Handling sets her own."
        )
        var baseImpulseDescendRate = 10.0

        @JsonSchema(
            description = "The most her balloons add to the climb rate asked for, in m/s, nearly all of it with " +
                "any balloons aboard. The climb still stops at 10 m/s or her top speed. Since 0.1.3 (12-08) it is " +
                "delivered in full, where she used to make half of it: halve a value set by hand before then to " +
                "keep its old feel. Balloons fly a ship on serverAirship's (a hybrid on the water on serverBoat's " +
                "until she is clear of it); a submarine's depth hold takes no bonus."
        )
        var balloonElevationMaxSpeed = 5.5

        // Higher numbers make the ship accelerate to max speed faster
        @JsonSchema(
            description = "Ascend and descend acceleration. Balloons fly a ship on serverAirship's (a hybrid on " +
                "the water on serverBoat's until she is clear of it), and a submarine's depth hold uses " +
                "serverSubmarine's whatever her category."
        )
        var elevationSnappiness = 1.0

        // Allow Eureka controlled ships to be affected by fluid drag
        @JsonSchema(description = "Allow Eureka controlled ships to be affected by fluid drag")
        var doFluidDrag = false

        @JsonSchema(
            description = "Stiffness of the submarine depth-hold spring -- what a pressure hull holds its depth " +
                "with through a dive. Higher pins the depth tighter and faster but can feel abrupt; lower is " +
                "softer and may sag slightly. Critically damped, so it never oscillates. Read off " +
                "serverSubmarine whatever her category. Default 9.0."
        )
        var waterAltitudeHoldStiffness = 9.0

        // The amount of speed that the ship can move at when the left/right impulse button is held down.
        @JsonSchema(
            description = "Base turn rate -- the turning speed for taps and short holds. Holding ramps the ship " +
                "up to this rate over turnAccelDelay seconds, so a TAP only reaches a small fraction of it " +
                "(fine, pixel-level steering at low values). Engines no longer affect turning, so this and " +
                "turnAcceleration fully control it. Low = slow, gentle turns; high = fast base turns."
        )
        var turnSpeed = 0.5

        @JsonSchema(
            description = "Extra turn sharpness that engages ONLY after holding a turn longer than " +
                "turnHoldTime -- then the turn rate climbs beyond the turnSpeed base, sharper the longer you " +
                "hold. Tapping never triggers it. 0 = turns stay at the turnSpeed base rate with no acceleration."
        )
        var turnAcceleration = 8.0

        @JsonSchema(
            description = "Sizes a TAP: roughly how many seconds a turn takes to reach the turnSpeed base rate, " +
                "so tap-tap-tap gives small, fine orbit adjustments. When a held turn starts to speed up is " +
                "turnHoldTime. Default 0.6."
        )
        var turnAccelDelay = 0.6

        @JsonSchema(
            description = "Hold time: how long (seconds) a turn key must be held before turnAcceleration kicks " +
                "in and the turn climbs past the turnSpeed base toward its top speed. A ship can set its own " +
                "in the helm's Turn pop-up. Default 0.8."
        )
        var turnHoldTime = 0.8

        @JsonSchema(
            description = "The release cut-off: how long (seconds) a turn takes to stop once you let go of the " +
                "turn key. The turn rate tapers straight down to zero within this time however fast the ship " +
                "was turning, so a hard held turn no longer keeps swinging. 0 = stops at once. Holding the " +
                "opposite turn key brakes at least as hard, at full strength from the start. A turn held by " +
                "cruise keeps its rate. Default 1.6."
        )
        var turnReleaseCutoff = 1.6

        @JsonSchema(
            description = "The maximum distance from center of mass to one end of the ship considered by " +
                "the turn speed. At it's default of 16, it ensures that really large ships will turn at the same " +
                "speed as a ship with a center of mass only 16 blocks away from the farthest point in the ship. " +
                "That way, large ships do not turn painfully slowly"
        )
        var maxSizeForTurnSpeedPenalty = 16.0

        // The strength used when trying to level the ship
        @JsonSchema(description = "How much torque a ship will apply to try and keep level")
        var stabilizationTorqueConstant = 15.0

        // Max anti-velocity used when trying to stop the ship
        @JsonSchema(description = "How fast a ship will stop. 1 = fast stop, 0 = slow stop")
        var linearStabilizeMaxAntiVelocity = 1.0

        // Instability scaled with mass and squared speed
        @JsonSchema(description = "Stronger stabilization with higher mass, less at higher speeds.")
        var scaledInstability = 70.0

        // Unscaled linear instability cased by speed
        @JsonSchema(description = "Less stabilization at higher speed.")
        var unscaledInstability = 0.1

        // (speed) The coast it sets is now a ship's default Release cut-off, capped at throttleCoastMaxSeconds.
        @JsonSchema(
            description = "How slowly a ship coasts down once the throttle is let go, and how gently Stabilize " +
                "brakes (higher = slower). The coast sets a ship's default Release cut-off in the helm's Speed " +
                "Handling pop-up: within throttleCoastMaxSeconds she coasts as this has her, a heavier ship stops " +
                "within the cap instead. Stabilize still reads it in full."
        )
        var linearMassScaling = 0.0002

        // Must be positive. higher value will case slower acceleration and deceleration.
        @JsonSchema(description = "Base mass for linear acceleration in Kg.")
        var linearBaseMass = 50.0

        //when value is same as linearMaxMass, actual value will be 1/3. actual value will be close to linearMaxMass when 5 times over
        @JsonSchema(description = "Max smoothing value, will smooth out before reaching max value.")
        var linearMaxMass = 10000.0

        @JsonSchema(
            description = "Throttle ramp: roughly how many seconds a held W or S takes to open the throttle, " +
                "whatever the ship's mass -- two thirds of the way in this time, nearly all of it in three times " +
                "as long -- and S held against her way to swing it from full ahead through nothing. A light ship " +
                "whose own ramp is quicker keeps it. It sets her default Ramp time and Brake time in the helm's " +
                "Speed Handling pop-up; a ship that sets her own is timed by those instead. 0 = at once. " +
                "Default 1.5."
        )
        var throttleRampSeconds = 1.5

        // (speed) The Speed Handling defaults that are not worked out from her mass and engines, and the cap on the one
        // that is: her default Release cut-off (EurekaShipControl.resolveSpeedLaw).
        @JsonSchema(
            description = "Hold time: how long (seconds) W or S is held before a ship speeds up past her base " +
                "speed. A tap shorter than this only nudges her. A ship can set her own in the helm's Speed " +
                "Handling pop-up. 0 = no crawl stage. Default 0.0."
        )
        var throttleHoldSeconds = 0.0

        @JsonSchema(
            description = "The longest a ship takes by default to coast to a stop from her top speed once W and S " +
                "are let go with no cruise holding her speed, in seconds. Her default Release cut-off (the helm's " +
                "Speed Handling pop-up) is how long her mass-based coast (linearMassScaling) took to bleed to 5% " +
                "of her top speed, capped at this: a light ship, whose coast is quicker, keeps hers, and a heavy " +
                "one stops within it. A ship can set her own in the pop-up. 0 = no cap. Default 20.0."
        )
        var throttleCoastMaxSeconds = 20.0

        @JsonSchema(
            description = "Astern delay: once S, held against her way, has braked a ship to a stop, how long " +
                "(seconds) she waits before going astern, and W the same going astern. S pressed from a standstill " +
                "backs at once. A ship can set her own in the helm's Speed Handling pop-up. 0 = she backs at once. " +
                "Default 0.0."
        )
        var throttleAsternDelay = 0.0

        @JsonSchema(description = "Max unscaled speed in m/s without engines.")
        var linearCasualSpeed = 3.0

        // Anti-velocity mass relevance when stopping the ship
        // Max 10.0 (means no mass irrelevance)
        @JsonSchema(description = "How much inertia affects Eureka ships. Max 10 = full inertia")
        var antiVelocityMassRelevance = 0.8

        // Cannons used to keep their muzzle velocity and reload here, on the rule that a gun belongs to a
        // ship and a ball does not. That rule was right and is now moot: a shot's arc is cut by POWDER
        // CHARGE instead, and how much powder is behind the ball is not a fact about the hull under it. All
        // twelve cannon numbers live on Server -- see the Cannons region there.
    }

    /**
     * Everything that is NOT per-category, plus -- by inheritance -- the handling block that is.
     *
     * Three kinds of thing live here. ASSEMBLY-TIME knobs, consumed while a ship is being built, when no
     * ship (and therefore no category) exists yet. BUOYANCY AND LIFT, deliberately global because a hybrid
     * changes category the moment its keel touches water, and a ship whose lift changed with it would sink
     * or leap at the waterline. And everything simply shared: path servo gains, cruise hold times, engine
     * internals, crew, fire, ballast, debug toggles.
     */
    class Server : ShipHandling() {

        @JsonSchema(description = "Turning power per engine when heated fully")
        var enginePowerAngular = 1.0f

        @JsonSchema(description = "Turning power per engine when minimal heat")
        var enginePowerAngularMin = 0.0f

        @JsonSchema(description = "The amount of heat a engine loses per tick")
        var engineHeatLoss = 0.01f

        @JsonSchema(description = "Increases heat gained at low heat level, and increased heat decreases when at high heat and not consuming fuel")
        var engineHeatChangeExponent = 0.1f

        @JsonSchema(description = "Pause fuel consumption and power when block is powered")
        var engineRedstoneBehaviorPause = false

        @JsonSchema(description = "Number of Balloons a single engine can power. 0 disables the feature")
        var maxBalloonsPerEngine = 0

        @JsonSchema(description = "Avoids consuming fuel when heat is 100%")
        var engineFuelSaving = false

        @JsonSchema(description = "Increasing this value will result in more items being able to converted to fuel")
        var engineMinCapacity = 2000

        @JsonSchema(description = "Fuel burn time multiplier")
        var engineFuelMultiplier = 2f

        // 50k / 1.0 again since 12-08 (125k / 2.0 from 0.1.3 until then): a big hull's extra lift now comes from the
        // floater boost below, which leaves a raft as she always was. A file still on 125k / 2.0 moves back on load
        // (EurekaConfigLoader change 5); any later change to these two goes into changedDefaults as well.
        @JsonSchema(description = "The amount extra that each floater will make the ship float, per kg mass")
        var floaterBuoyantFactorPerKg = 50_000.0

        @JsonSchema(
            description = "Caps what one fifteenth of a floater adds to the buoyant factor, whatever the ship's " +
                "mass, floater boost included. An unpowered floater is 15 fifteenths, so it adds at most 15x this " +
                "(15 at the default); the cap only binds on hulls under floaterBuoyantFactorPerKg / (15 x this) kg, " +
                "about 3.3 t at the defaults."
        )
        var maxFloaterBuoyantFactor = 1.0

        // The floater boost (12-08 request), shaped like the engine boost: past a count, each one is worth more.
        // BuoyancyMath.floaterFactor is the one formula the physics, the hold, /vs get-ship-weight and the
        // Auto-Shipwright all use. A file without them reads the defaults; (N42) floaterBoostPerStep's own move from
        // 0.05 to 0.01 (12-10) is change 8 in EurekaConfigLoader.changedDefaults.
        @JsonSchema(
            description = "Floater boost: how many floaters make one step. Every this many floaters aboard add " +
                "floaterBoostPerStep to what ALL of her floaters lift, so a big ship needs fewer floaters for her " +
                "weight, while a raft with fewer than this floats exactly as without the boost. Counted in " +
                "full-strength floaters, to the nearest whole one: one dimmed by redstone counts for the share it " +
                "still lifts, so a light trim does not cost a step, and one switched fully off counts for nothing. " +
                "Ships welded into an armada count their floaters together. 0 turns the boost off. Default 10."
        )
        var floatersPerBoostStep = 10

        @JsonSchema(
            description = "Floater boost: the extra lift each step gives, as a share of what her floaters lift " +
                "(0.01 = 1%). At the defaults 20 floaters lift 2% more than 20 plain floaters, 100 lift 10% more " +
                "and 200 lift 20% more. The Auto-Shipwright fits the fewest floaters that reach her waterline " +
                "with the boost counted in, and /vs get-ship-weight and the helm's fit readout count it too. 0 " +
                "turns the boost off. Default 0.01."
        )
        var floaterBoostPerStep = 0.01

        // Do i need to explain? the mass 1 baloon gets to float
        @JsonSchema(description = "Amount of mass in kg a balloon can lift")
        var massPerBalloon = 5000.0

        @JsonSchema(
            description = "Multiplier on balloon FLIGHT LIFT -- the anti-gravity up-force balloons apply " +
                "in air and water alike. This is NOT water buoyancy. 1 = normal lift, 0 = balloons provide " +
                "no lift (debug lever for ships hovering above the waterline). Staying afloat on water is a " +
                "separate system: see floaterBuoyantFactorPerKg / maxFloaterBuoyantFactor."
        )
        var balloonLiftMultiplier = 1.0

        // The balloon boost (12-08 request): the floater boost's shape, off by default, so balloons lift exactly as
        // they always have and the Auto-Shipwright's balloon counts stay where they were.
        @JsonSchema(
            description = "Balloon boost: how many balloons make one step. Every this many balloons aboard add " +
                "balloonBoostPerStep to what ALL of her balloons lift. Ships welded into an armada count their " +
                "balloons together. 0 turns the boost off. Default 10."
        )
        var balloonsPerBoostStep = 10

        @JsonSchema(
            description = "Balloon boost: the extra lift each step gives, as a share of what her balloons lift " +
                "(0.05 = 5%). Default 0: no boost, every balloon lifts massPerBalloon x balloonLiftMultiplier, " +
                "whatever their number. Raise it to make balloons worth more in quantity on your server; with " +
                "0.05, 100 balloons lift 50% more. The Auto-Shipwright and /vs get-ship-weight count it in. Where " +
                "maxBalloonsPerEngine limits balloons, the boost counts every balloon aboard and the engine limit " +
                "then scales the lift."
        )
        var balloonBoostPerStep = 0.0

        @JsonSchema(
            description = "How submerged the ship must be (fraction 0..1) to count as being on the water, which " +
                "is what puts a ship with balloons (a hybrid, or balloons only) on the Boats & Ships category. " +
                "Once it counts, it stays until the hull fully clears the water. Small = as soon as the keel " +
                "touches. Default 0.05."
        )
        var waterAltitudeHoldMinOverlap = 0.05

        @JsonSchema(
            description = "The buoyant factor a hull is given while it is fully under water and steering as a " +
                "submarine (VS2's own buoyancy multiplier: 1 = the water's natural lift, 0 = none). The depth " +
                "hold already cancels the hull's weight and holds it on a line, so the natural lift is only " +
                "something for it to fight; 0 lets the hold own the depth outright. Raise it toward 1 if a sub " +
                "should tend to drift up when the helm lets go. Global, like every lift key: a hull changes " +
                "category at the waterline, and lift that moved with it would launch or sink it there. Default 0."
        )
        var submarineNeutralBuoyancy = 0.0

        // (N38) A submarine stays one until a share of her is out of the water, and (N37) feels only a share of the
        // swell while dived. New settings, so no changedDefaults entry: a file without them reads the defaults.
        @JsonSchema(
            description = "How much of a submarine's height must be out of the water before she handles as a boat " +
                "again (0..1). She becomes a submarine once her whole top is under water, and stays one until " +
                "this share of her height is above the waterline (measured at the middle of her hull), so a " +
                "periscope or a low conning tower out of the water leaves her a submarine, holding her depth when " +
                "the keys are let go. Her whole height counts, a tower's included: raise it for a tall tower. " +
                "0 = a boat the moment her top clears the surface, as before. Default 0.25."
        )
        var submarineSurfaceShare = 0.25

        @JsonSchema(
            description = "How much of the ocean swell (VS2's wave bob) a dived submarine feels, 0..1, with her " +
                "top just under the surface; it fades the deeper she goes (submarineWaveFadeDepth). Dived means " +
                "her depth hold is on or she is a submarine; surfaced, she bobs as every boat does. 1 with " +
                "submarineWaveFadeDepth 0 = the whole swell at any depth, as before, though the depth hold still " +
                "makes up for its damping. Default 0.25."
        )
        var submarineWaveShare = 0.25

        @JsonSchema(
            description = "How many blocks under the water a dived submarine's top must sit for the swell she " +
                "feels to fall by a factor of e (to about 37%): at the defaults 25% just under, 9% at 4 blocks, " +
                "3% at 8 and about 1% at 12. 0 = no fade with depth. Default 4.0."
        )
        var submarineWaveFadeDepth = 4.0

        @JsonSchema(
            description = "Seconds you must hold the OPPOSITE turn (A/D) to cancel a locked orbit while cruising " +
                "(leaving horizontal/vertical cruise running). Taps/shorter holds only ADD influence and never " +
                "cancel. Canceling the last active set turns cruise off. Default 4.0."
        )
        var turnCancelHold = 4.0

        @JsonSchema(
            description = "Seconds you must hold the OPPOSITE forward/back input (W/S) to cancel the horizontal " +
                "cruise set while cruising (leaving turn/vertical running). Taps only ADD speed influence. " +
                "Canceling the last active set turns cruise off. Default 4.0."
        )
        var horizontalCancelHold = 4.0

        @JsonSchema(
            description = "Seconds you must hold the OPPOSITE ascend/descend input (Space/V) to cancel the " +
                "vertical cruise set while cruising (leaving horizontal/turn running). Taps only ADD climb " +
                "influence. Canceling the last active set turns cruise off. Default 4.0."
        )
        var verticalCancelHold = 4.0

        @JsonSchema(
            description = "Lock-in turn cruise: while CRUISING, holding a turn key spins the ship up and the " +
                "achieved turn RATE is latched when you release -- so the ship holds a constant-radius circle " +
                "hands-off instead of straightening. A brief tap = a gentle wide orbit; a longer hold = a " +
                "sharper orbit (up to turnSpeed). Steer the opposite way to widen or straighten out. false = " +
                "turning while cruising just steers live and brakes back to straight on release (legacy)."
        )
        var enableTurnCruise = true

        // (0.1.4) Dynamic handling: the helm's Dynamic mode works a ship's handling out from what she is. A ship's
        // heft runs from 0 (small: handles exactly as her category's defaults) to 1 (massive), from her mass and her
        // block count; each "Massive" key below is what that handling is multiplied by at heft 1. See DynamicHandling.

        @JsonSchema(
            description = "Dynamic handling: mass in kg at or under which a ship's mass adds no heft (heft 0 handles " +
                "exactly as her category). Default 500000."
        )
        var dynamicSmallMassKg = 500000.0

        @JsonSchema(
            description = "Dynamic handling: mass in kg at or over which a ship counts as massive (heft 1). Between " +
                "the two, heft rises on a log scale. Default 15000000."
        )
        var dynamicMassiveMassKg = 15000000.0

        @JsonSchema(
            description = "Dynamic handling: block count at or under which a ship's size adds no heft. A ship's heft " +
                "is the larger of her mass reading and her block reading. Default 1000."
        )
        var dynamicSmallBlocks = 1000

        @JsonSchema(description = "Dynamic handling: block count at or over which a ship counts as massive. Default 30000.")
        var dynamicMassiveBlocks = 30000

        @JsonSchema(
            description = "Dynamic handling: a massive ship's top turn rate, as a multiple of her category's. " +
                "Default 0.25 (a quarter as fast)."
        )
        var dynamicMassiveTurnTop = 0.25

        @JsonSchema(
            description = "Dynamic handling: how long a massive ship's turn takes to wind up and pick up speed, as " +
                "a multiple of her category's. Default 4.0."
        )
        var dynamicMassiveTurnRamp = 4.0

        @JsonSchema(
            description = "Dynamic handling: how long a massive ship keeps swinging after the turn key is let go, " +
                "as a multiple of her category's turn cut-off. Default 2.0."
        )
        var dynamicMassiveTurnCutoff = 2.0

        @JsonSchema(
            description = "Dynamic handling: how long a massive ship takes to get up to speed, as a multiple of her " +
                "category's. Default 5.0."
        )
        var dynamicMassiveSpeedRamp = 5.0

        @JsonSchema(
            description = "Dynamic handling: how long a massive ship takes to brake, as a multiple of her " +
                "category's. Default 3.0."
        )
        var dynamicMassiveBrake = 3.0

        @JsonSchema(
            description = "Dynamic handling: how long a massive ship coasts when let go, as a multiple of her " +
                "category's. Default 2.5."
        )
        var dynamicMassiveCoast = 2.5

        @JsonSchema(
            description = "Dynamic handling: how much spare (or missing) floater or balloon lift changes a ship's " +
                "heft. From heft 0.15 up, at 0.15, a hull with double the lift she needs (or more) handles 0.15 heft " +
                "lighter, and one with almost none 0.15 heavier. Below that the nudge fades with her heft, so a ship " +
                "just past small changes by next to nothing. A hull with no floaters (and, in the air, no balloons) " +
                "is not nudged. 0 to 1. Default 0.15."
        )
        var dynamicLiftInfluence = 0.15

        @JsonSchema(
            description = "Dynamic handling: how much spare (or missing) engine power changes how quickly a ship " +
                "gets up to speed. Her speed ramp is divided by (engine top speed / speed cap), taken between 0.5 " +
                "and 2, to the power of this value times her heft, so a small ship is unaffected and a massive one " +
                "feels it fully. A ship with no engines is unaffected. 0 to 2, 0 turns it off. Default 0.5."
        )
        var dynamicEngineInfluence = 0.5

        @JsonSchema(
            description = "Whether pirate ships always use Dynamic handling, so a big pirate hull turns and gets " +
                "under way slowly and a small ship can get away from her. Default true."
        )
        var pirateDynamicHandling = true

        // (Q/E sway) The description names Drop and Inventory, which sway her at a helm too.
        @JsonSchema(
            description = "Default headway in m/s under which a boat can sway -- slide sideways without " +
                "turning -- on the Sway left and Sway right keys (the arrow keys by default) or on Drop and " +
                "Inventory (Q and E by default), or from the Sway row on the helm's Boats & Ships tab. Space and " +
                "V climb and dive at any speed. Each ship can set her own in the helm's Sway Handling pop-up. " +
                "Default 0.5."
        )
        var swayGateSpeed = 0.5

        @JsonSchema(
            description = "Default top sway speed in m/s: how fast a boat slides sideways. Each ship can set " +
                "her own in the helm's Sway Handling pop-up. Never above 5. Default 2.0."
        )
        var swayMaxSpeed = 2.0

        @JsonSchema(
            description = "Default percent of her turning a boat gives up while she sways, for fine " +
                "positioning. Each ship can set her own in the helm's Sway Handling pop-up. Default 80."
        )
        var swayTurnReduction = 80.0

        @JsonSchema(
            description = "Default percent of her speed ahead and astern a boat gives up while she sways, so " +
                "the throttle can walk her into a berth. Each ship can set her own in the helm's Sway Handling " +
                "pop-up. Default 80."
        )
        var swaySpeedReduction = 80.0

        // Land mode (D04, A11): a water ship run aground crawls at 1-3 m/s by her weight, with or without engines, and
        // turns slowly. New settings, so no changedDefaults entry: a file without them reads the defaults.
        @JsonSchema(
            description = "Land speed in m/s of a light water ship run aground -- a hull with floaters that her " +
                "balloons, if any, are not carrying, out of the water for half a second with her keel on the " +
                "ground: what she crawls at on land, with or without engines, at landMassLight and under. Heavier " +
                "hulls crawl slower, down to landSpeedHeavy. Hulls with no floaters and no balloons are not water " +
                "ships and keep landThrustAssist. Ground friction takes a little off (an estimated 0.25 m/s on " +
                "grass). Default 3.0."
        )
        var landSpeedLight = 3.0

        @JsonSchema(
            description = "Land speed in m/s of a heavy water ship run aground, at landMassHeavy and over. Between " +
                "landMassLight and landMassHeavy every tenfold in mass costs the same step, so the default takes " +
                "about 0.85 m/s per tenfold. Ground friction takes a little off (an estimated 0.25 m/s on grass), " +
                "so the default keeps the heaviest hulls at about 1 m/s. Default 1.3."
        )
        var landSpeedHeavy = 1.3

        @JsonSchema(
            description = "Mass in kg at and under which a water ship run aground crawls at landSpeedLight " +
                "(a raft). Default 50000."
        )
        var landMassLight = 50_000.0

        @JsonSchema(
            description = "Mass in kg at and over which a water ship run aground crawls at landSpeedHeavy. " +
                "Default 5000000."
        )
        var landMassHeavy = 5_000_000.0

        @JsonSchema(
            description = "How fast a water ship run aground turns: her ends swing at this share of her land " +
                "speed, never faster than she turns afloat (her base turn rate, or her own Turn setting where that " +
                "is lower). Ground friction takes some of it, more on grippier ground. Raising it turns heavier " +
                "hulls faster, up to that afloat rate, which hulls under about 750 t already turn at by default. " +
                "0 gives her the turning she has afloat, which ground friction mostly stops. Default 0.5."
        )
        var landTurnFactor = 0.5

        // V on the water (N20, A6, A11): holding V lowers a hull afloat toward a depth cap set by her freeboard, and
        // letting go floats her back up. New settings, so no changedDefaults entry: a file without them reads the
        // defaults.
        @JsonSchema(
            description = "How deep V on the water can lower a hull, as a share of her freeboard: the height above " +
                "her keel where water would come aboard (the top of her gunwale, a sill or a gunport). Holding V " +
                "lowers her gently, slower the deeper she goes, until her keel is this share of her freeboard under " +
                "the water; letting go floats her back up. Never nearer her deck than waterSinkDeckGuard. Any hull " +
                "afloat and not flying takes it: a boat, a hybrid with her flight off, a ship with Flight Off " +
                "ticked; a submarine dives on V instead. 0 turns it off. Default 0.5."
        )
        var waterSinkDepthShare = 0.5

        @JsonSchema(
            description = "Blocks of freeboard V on the water always leaves a hull: her keel never goes deeper " +
                "than her freeboard less this, so her deck never floods. A raft one block thick goes at most half " +
                "a block under at the default. Default 0.5."
        )
        var waterSinkDeckGuard = 0.5

        @JsonSchema(
            // (N19/N20 review) The ceiling is EurekaShipControl.SINK_SPEED_MAX.
            description = "How fast V on the water lowers a hull near the surface, in blocks per second. She " +
                "slows as she nears her depth cap. At most 0.75, the default: any faster and she overshoots her " +
                "cap past the deck guard, so a higher value reads as 0.75. Lower it for a gentler sink. Default 0.75."
        )
        var waterSinkSpeed = 0.75

        @JsonSchema(
            description = "When true, V on the water lowers only a hull with a balloon: a hybrid with her flight " +
                "off, or a ship with Flight Off ticked. Plain boats are not lowered. Default false: every hull " +
                "afloat and not flying, except a submarine."
        )
        var waterSinkNeedsBalloons = false

        // Chance that if side will pop, its this chance per side
        @JsonSchema(description = "Chance for popped balloons to pop adjacent balloons, per side")
        var popSideBalloonChance = 0.3

        @JsonSchema(description = "Whether the ship helm assembles diagonally connected blocks or not")
        var diagonals = true

        @JsonSchema(description = "Weight of ballast when lowest redstone power")
        var ballastWeight: Double = 10000.0

        @JsonSchema(description = "Weight of ballast when highest redstone power")
        var ballastNoWeight: Double = 1000.0

        @JsonSchema(description = "Whether or not disassembly is permitted")
        var allowDisassembly = true

        @JsonSchema(description = "Maximum number of blocks allowed in a ship. Set to 0 for no limit")
        var maxShipBlocks = 50000

        @JsonSchema(description = "Blocks that never assemble, on top of the vs_eureka:assemble_blacklist block tag (fluids, portals, world-guard blocks). Absolute -- nothing overrides an entry here.")
        var blockBlacklist : Set<String> = setOf(
            "minecraft:water", "minecraft:lava", "minecraft:fire", "minecraft:bedrock"
        )

        @JsonSchema(
            description = "How large a connected patch of natural-terrain-type blocks (the " +
                "vs_eureka:assemble_terrain block tag: stone, dirt, sand, ice, vegetation...) can be and still " +
                "assemble as part of the ship. Minecraft records nothing about who placed a block, so player " +
                "builds are told apart from the landscape by extent: a grass deck is a bounded pocket, a beach " +
                "goes on past any budget. A patch that stays within this many blocks sails with the ship; a " +
                "patch that exceeds it is the world and stays. The trade-off runs both ways -- a natural islet " +
                "smaller than this reads as a build and will be taken if the hull touches it, and a deck that " +
                "physically touches the shore reads as the world and stays behind. 0 disables terrain assembly " +
                "entirely (the old behavior: these blocks never assemble)."
        )
        var terrainPocketMaxBlocks = 4096

        // region Eureka Auto-Shipwright
        // The Eureka Auto-Shipwright (enabled per-player from the helm menu, or with
        // /vs auto-shipwright <floater|balloon|balloon-replace-all> <true|false>) fits out
        // a ship at assembly time by REPLACING existing hull blocks with floaters/balloons -- never adding new volume --
        // and only if the player has the required floater/balloon items in their inventory. These two ORDERED lists are
        // the replacement whitelists (anything not listed is never replaced). Order = priority: the assembler exhausts
        // each block id in list order (bottom-up within a type) before moving to the next -- all oak planks, then spruce
        // planks, ... then logs. Two wooden slabs forming a full block are a DIFFERENT block id (*_slab) and are never
        // matched. Consumed at ASSEMBLY time (ShipHelmBlockEntity), so like maxShipBlocks/blockBlacklist these are read
        // GLOBALLY off EurekaConfig.SERVER, never per-ship.

        @JsonSchema(
            description = "Eureka Auto-Shipwright: the target ASCEND speed in m/s the 'balloon' auto-fill sizes for. " +
                "Sizing balloons for neutral hover (= 0 here, the old behavior) lets a heavy ship hold itself up but " +
                "never climb, because the ship's usable climb force is only the balloon lift SURPLUS over its weight. " +
                "This adds mass-proportional lift headroom so every assembled ship -- light hull or heavy -- can " +
                "actually ascend at about this rate. Higher = climbs faster but converts more hull blocks to balloons; " +
                "0 = neutral hover only (may not climb). /vs get-ship-weight uses the same target, so its reported " +
                "'needed' balloon count matches what the assembler places."
        )
        var assemblerBalloonAscendRate = 2.0

        @JsonSchema(
            description = "(0.1.4) Eureka Auto-Shipwright: how far up her freeboard (the height above her keel where water " +
                "would come aboard) the floater fill sets a ship's waterline, 0.05 to 1. Her own blocks' lift is counted " +
                "first -- planks, stairs and slabs float, at half the density of water -- and floaters only make up " +
                "what they fall short of, so a light wooden hull takes few or none. 0.5 puts the waterline halfway up " +
                "her side (from her keel), which is where the pirate ships were hand-tuned to sit with their hull air " +
                "showing; higher sits her deeper on fewer floaters. Hull air keeps the hold dry either way. Default 0.5."
        )
        var assemblerFloaterDraftShare = 0.5

        @JsonSchema(
            description = "(0.1.4) Eureka Auto-Shipwright: how much more lift than her waterline strictly needs the floater " +
                "fill adds, as a share of what her floaters must add: 0.1 is 10% more. The helm's + % box adds its own " +
                "share on top, for one assembly. Default 0.1."
        )
        var assemblerFloaterMargin = 0.1

        @JsonSchema(
            description = "Eureka Auto-Shipwright: ordered block ids the 'floater' auto-fill replaces, in priority order " +
                "(planks first -- oak..pale_oak -- then logs/stripped/bark). Add modded wood ids here to make them " +
                "convertible. Wooden slabs are intentionally excluded (a double slab is not a plank)."
        )
        var assemblerFloaterReplaceWhitelist: List<String> = listOf(
            "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks", "minecraft:jungle_planks",
            "minecraft:acacia_planks", "minecraft:dark_oak_planks", "minecraft:crimson_planks", "minecraft:warped_planks",
            "minecraft:mangrove_planks", "minecraft:cherry_planks", "minecraft:bamboo_planks", "minecraft:pale_oak_planks",
            "minecraft:oak_log", "minecraft:stripped_oak_log", "minecraft:oak_wood", "minecraft:stripped_oak_wood",
            "minecraft:spruce_log", "minecraft:stripped_spruce_log", "minecraft:spruce_wood", "minecraft:stripped_spruce_wood",
            "minecraft:birch_log", "minecraft:stripped_birch_log", "minecraft:birch_wood", "minecraft:stripped_birch_wood",
            "minecraft:jungle_log", "minecraft:stripped_jungle_log", "minecraft:jungle_wood", "minecraft:stripped_jungle_wood",
            "minecraft:acacia_log", "minecraft:stripped_acacia_log", "minecraft:acacia_wood", "minecraft:stripped_acacia_wood",
            "minecraft:dark_oak_log", "minecraft:stripped_dark_oak_log", "minecraft:dark_oak_wood", "minecraft:stripped_dark_oak_wood",
            "minecraft:crimson_stem", "minecraft:stripped_crimson_stem", "minecraft:crimson_hyphae", "minecraft:stripped_crimson_hyphae",
            "minecraft:warped_stem", "minecraft:stripped_warped_stem", "minecraft:warped_hyphae", "minecraft:stripped_warped_hyphae",
            "minecraft:mangrove_log", "minecraft:stripped_mangrove_log", "minecraft:mangrove_wood", "minecraft:stripped_mangrove_wood",
            "minecraft:cherry_log", "minecraft:stripped_cherry_log", "minecraft:cherry_wood", "minecraft:stripped_cherry_wood",
            "minecraft:bamboo_block", "minecraft:stripped_bamboo_block",
            "minecraft:pale_oak_log", "minecraft:stripped_pale_oak_log", "minecraft:pale_oak_wood", "minecraft:stripped_pale_oak_wood"
        )

        @JsonSchema(
            description = "Eureka Auto-Shipwright: ordered block ids the 'balloon' auto-fill replaces, in priority order. " +
                "Defaults to every wool color (first), then every concrete color. Add block ids here to expand " +
                "what balloons may be built from."
        )
        var assemblerBalloonReplaceWhitelist: List<String> = listOf(
            "minecraft:white_wool", "minecraft:orange_wool", "minecraft:magenta_wool", "minecraft:light_blue_wool",
            "minecraft:yellow_wool", "minecraft:lime_wool", "minecraft:pink_wool", "minecraft:gray_wool",
            "minecraft:light_gray_wool", "minecraft:cyan_wool", "minecraft:purple_wool", "minecraft:blue_wool",
            "minecraft:brown_wool", "minecraft:green_wool", "minecraft:red_wool", "minecraft:black_wool",
            "minecraft:white_concrete", "minecraft:orange_concrete", "minecraft:magenta_concrete",
            "minecraft:light_blue_concrete", "minecraft:yellow_concrete", "minecraft:lime_concrete",
            "minecraft:pink_concrete", "minecraft:gray_concrete", "minecraft:light_gray_concrete",
            "minecraft:cyan_concrete", "minecraft:purple_concrete", "minecraft:blue_concrete",
            "minecraft:brown_concrete", "minecraft:green_concrete", "minecraft:red_concrete", "minecraft:black_concrete"
        )
        // endregion

        // region Path recording
        // Ship paths: a pilot records a loop by flying it (Record Route on the SHIFT+R wheel), the recording
        // closes when the ship returns to its start, and any ship can then fly it. Heading always comes from the
        // recorded line's own tangent; SPEED depends on which of the wheel's two modes is used. Follow Route flies
        // the geometry alone and leaves the throttle to the pilot's cruise setting (the original behaviour);
        // Playback Route replays the whole recording, including how fast the ship was going at each point and
        // how long it sat still. See the `path` package.

        @JsonSchema(
            description = "Path recording: how far the ship must travel before another point is recorded, in " +
                "blocks. Corners are always recorded regardless. Lower = finer detail and a bigger save file; " +
                "higher = coarser. Smoothing runs after recording either way. Default 2.0."
        )
        var pathSampleSpacing = 2.0

        @JsonSchema(
            description = "Path recording: hard cap on recorded points before the recording gives up. At the " +
                "default spacing this is roughly 16 km of route. Exceeding it cancels the recording rather " +
                "than silently truncating it."
        )
        var pathMaxPoints = 8192

        @JsonSchema(
            description = "Path recording: minimum route length in blocks before the loop can close. Stops the " +
                "recording snapping shut the moment you set off, since you start inside the snap radius. " +
                "Default 48.0."
        )
        var pathMinLoopLength = 48.0

        @JsonSchema(
            description = "Path recording: radius in blocks of the glowing sphere at the route's start point, " +
                "for the SMALLEST ships. The loop closes when the ship's keel sphere touches it. Bigger = " +
                "easier to close, less exact about where. Scaled up for larger hulls by pathMarkerScaleStep. " +
                "Default 2.0."
        )
        var pathSnapRadius = 2.0

        @JsonSchema(
            description = "Path recording: how much bigger both snap spheres get per 5 blocks of the recording " +
                "ship's footprint, as a multiple of their base size. At the default 0.5 a raft up to 5 blocks " +
                "draws them at 1x, a 10-block hull at 1.5x, a 38-block one at 4.5x. This is not decoration: " +
                "the spheres ARE the distance at which a loop closes, and a big ship cannot park its keel " +
                "within two blocks of where it started. Set to 0 for the old fixed size. Default 0.5."
        )
        var pathMarkerScaleStep = 0.5

        @JsonSchema(
            description = "Path recording: also record WHEN the ship reached each point, and how long it sat " +
                "still, so the route can be replayed exactly as flown (Playback Route). Costs a little save " +
                "file per route. Turning this off does not affect Follow Route, which never used timing. " +
                "Default true."
        )
        var pathRecordTiming = true

        @JsonSchema(
            description = "Path recording: how much the recorded timing may be simplified, in seconds. A leg " +
                "flown at a steady pace collapses to two numbers; an acceleration keeps its shape. Lower = more " +
                "faithful and a bigger save file. Default 0.15."
        )
        var pathTimeEpsilon = 0.15

        @JsonSchema(
            description = "Path recording: speed in m/s below which the ship counts as STOPPED rather than " +
                "merely slow. Measured through the world, so a ship rising straight up is moving. Default 0.4."
        )
        var pathDwellSpeed = 0.4

        @JsonSchema(
            description = "Path recording: how many seconds a ship must sit still before the stop is recorded " +
                "as a deliberate pause -- loading cargo, waiting for a lock -- that playback will reproduce. " +
                "Below this it is just a hesitation and is ignored. Default 1.5."
        )
        var pathDwellMinSeconds = 1.5

        @JsonSchema(
            description = "Path recording: longest pause that can be recorded, in seconds. Stops an idle pilot " +
                "baking a twenty-minute wait into a route they then have to fly. Default 300.0."
        )
        var pathDwellMaxSeconds = 300.0

        @JsonSchema(
            description = "Path recording: how many blocks of the route's tail are replaced by a curve that " +
                "runs smoothly into the start point, so a looping ship gets no steering kick each lap. About a " +
                "chunk works well. Default 16.0."
        )
        var pathSeamBlend = 16.0

        @JsonSchema(
            description = "Path smoothing: the filter width in blocks. Wobbles shorter than about twice this " +
                "are erased; curves longer than it survive. Raise it if hand-steering correction still shows " +
                "in the flown route, lower it if deliberate curves are being rounded off. Default 8.0."
        )
        var pathSmoothWindow = 8.0

        @JsonSchema(
            description = "Path smoothing: how many filter passes to run. More passes deepen the effect " +
                "without needing a wider window. Default 3."
        )
        var pathSmoothIterations = 3

        @JsonSchema(
            description = "Path smoothing: how jagged a stretch must be, in degrees of average turn per point, " +
                "before it is fully smoothed. Stretches calmer than this are smoothed proportionally less, and " +
                "dead-straight ones not at all. Lower = smooths more of the route. Default 6.0."
        )
        var pathSmoothJagThreshold = 6.0

        @JsonSchema(
            description = "Path smoothing: the furthest, in blocks, smoothing may move any point from where it " +
                "was actually recorded. This is the guard that stops a smoothed corner cutting through the " +
                "terrain you steered around. Default 2.5."
        )
        var pathMaxSmoothDeviation = 2.5

        @JsonSchema(
            description = "Path playback: how far from a route a ship may be, in blocks, and still start " +
                "following it. Follow Route flies the line itself, and lets go of a ship that stays more than this " +
                "far off it for a second. Default 32.0."
        )
        var pathEngageRange = 32.0

        @JsonSchema(
            description = "Path playback: seconds of travel ahead the ship aims for. Higher = smoother and " +
                "wider cornering; lower = tighter tracking but twitchier. Default 1.5."
        )
        var pathLookaheadSeconds = 1.5

        @JsonSchema(description = "Path playback: shortest aim-ahead distance in blocks, used at low speed. Default 8.0.")
        var pathLookaheadMin = 8.0

        @JsonSchema(description = "Path playback: longest aim-ahead distance in blocks, used at high speed. Default 40.0.")
        var pathLookaheadMax = 40.0

        @JsonSchema(
            description = "Path playback: steering strength -- commanded turn rate per radian of heading error. " +
                "Higher = corrects back onto the line harder, but too high oscillates. Default 1.2."
        )
        var pathTurnGain = 1.2

        @JsonSchema(
            description = "Path playback: climb/dive strength -- commanded vertical speed per block of altitude " +
                "error. Note this now only corrects ERROR: the bulk of a climb or dive comes from the route's " +
                "own slope (see pathVerticalLookahead), so this no longer has to be large. Default 0.5."
        )
        var pathVerticalGain = 0.5

        @JsonSchema(
            description = "Path playback: how far ahead the ship reads the route's ELEVATION, in blocks -- kept " +
                "separate from the steering lookahead, which is ten times longer. Steering has to aim ahead " +
                "because a hull cannot turn instantly; altitude is a direct up/down command and does not. " +
                "Sharing the steering value is what made a route that dives to the ground and climbs back get " +
                "flown as an average of itself, never reaching the bottom. Raise it if the ship pitches into " +
                "dips too abruptly. Default 4.0."
        )
        var pathVerticalLookahead = 4.0

        @JsonSchema(
            description = "Path playback: vertical speed in m/s below which the ship is commanded to hold level " +
                "exactly. Small but load-bearing on a submarine: the depth hold only latches while the " +
                "commanded vertical is precisely zero, so a permanently jittering near-zero command would knock " +
                "it out of hold every tick and the sub would slowly sink. Default 0.15."
        )
        var pathVerticalDeadband = 0.15

        @JsonSchema(
            description = "Path playback: slow down for a climb or dive steeper than the hull can physically " +
                "manage, so it follows the slope instead of sailing over it. The vertical twin of " +
                "pathCornerSlowdown, and the same kind of limit: a ship that can only descend at 5 m/s cannot " +
                "hold a 45-degree dive at 20 m/s forward, whatever it is told. Default true."
        )
        var pathVerticalSlowdown = true

        @JsonSchema(
            description = "Unused since 0.1.3: Follow Route always flies the route's own line, so there is no " +
                "start-of-run offset left to bleed away. Kept so older files still load."
        )
        var pathOffsetDecay = 0.0

        @JsonSchema(
            description = "Path playback: slow into corners the hull cannot hold at its current speed, so it " +
                "tracks the line instead of running wide and converging back. Speed is still the pilot's -- " +
                "this only ever asks for LESS. Default true."
        )
        var pathCornerSlowdown = true

        @JsonSchema(
            description = "Path playback: fraction of the theoretical cornering speed to actually allow. " +
                "1.0 corners at the hull's absolute yaw limit with nothing in hand for waves or tracking " +
                "error; lower is more conservative and hugs the line harder. Default 0.8."
        )
        var pathCornerSpeedMargin = 0.8

        @JsonSchema(
            description = "Path playback: floor in m/s for the corner slowdown, so a hairpin slows a ship " +
                "down rather than stopping it dead. Default 2.0."
        )
        var pathCornerMinSpeed = 2.0

        @JsonSchema(
            description = "Playback Route: how fast the recording's own clock runs, so one " +
                "recording can be flown briskly or gently without re-recording. The SHAPE is kept either way -- " +
                "a careful take-off stays proportionally careful, and recorded stops still last as recorded. " +
                "1.0 flies it exactly as recorded. Default 1.0."
        )
        var pathReplaySpeedScale = 1.0

        @JsonSchema(
            description = "Replay playback: seconds the ship takes to ease from wherever it was onto the route " +
                "line. A replay flies the drawn route EXACTLY, with no offset, so this is the one moment it is " +
                "anywhere else. Default 3.0."
        )
        var pathReplayJoinSeconds = 3.0

        @JsonSchema(
            description = "Replay playback: how hard being off the line is turned into speed back toward it, in " +
                "1/s. The recorded velocity does most of the work; this only closes what the last tick missed. " +
                "Higher = tighter tracking and a harsher response to being knocked about. Default 2.0."
        )
        var pathServoPosGain = 2.0

        @JsonSchema(
            description = "Replay playback: how hard a velocity error is turned into force, in 1/s. This is the " +
                "one that makes a replay reproduce a recording rather than approximate it, and it is why a " +
                "replayed take-off no longer accelerates like the helm's cruise box. Default 12.0."
        )
        var pathServoVelGain = 12.0

        @JsonSchema(
            description = "Replay playback: ceiling in m/s on the speed a replay will command, however far off " +
                "its line the ship has been pushed. Default 60.0."
        )
        var pathServoMaxSpeed = 60.0

        @JsonSchema(
            description = "Replay playback: ceiling in m/s^2 on the acceleration a replay will command, so a " +
                "collision cannot turn a tracking error into a catapult. Default 40.0."
        )
        var pathServoMaxAccel = 40.0

        @JsonSchema(
            description = "Replay playback: how hard a heading or heel error is turned into a turn rate, in " +
                "1/s. Default 3.0."
        )
        var pathServoRotGain = 3.0

        @JsonSchema(
            description = "Replay playback: how hard a turn-rate error is turned into torque, in 1/s. " +
                "Default 12.0."
        )
        var pathServoOmegaGain = 12.0

        @JsonSchema(
            description = "Replay playback: ceiling in rad/s on the turn rate a replay will command. " +
                "Default 1.5."
        )
        var pathServoMaxOmega = 1.5

        @JsonSchema(
            description = "Replay playback: ceiling in rad/s^2 on the angular acceleration a replay will " +
                "command. Default 8.0."
        )
        var pathServoMaxAlpha = 8.0

        @JsonSchema(
            description = "Replay playback: how far off its line a ship may be, in blocks, before it counts as " +
                "BLOCKED -- terrain or a build that was not there when the route was recorded. Default 8.0."
        )
        var pathReplayMaxError = 8.0

        @JsonSchema(
            description = "Replay playback: how many seconds a ship must stay that far off before it gives up, " +
                "releases itself and says the route is blocked, rather than grinding against the obstruction " +
                "with nobody told. Default 4.0."
        )
        var pathReplayBlockedSeconds = 4.0

        @JsonSchema(
            description = "Path playback: seconds a manual turn or ascend/descend input must be HELD to stop " +
                "following the route. Brief inputs still steer -- the route simply re-acquires afterwards -- " +
                "so this is what separates a nudge from letting go. Default 0.6."
        )
        var pathManualCancelHold = 0.6

        @JsonSchema(
            description = "Path playback: a ship keeps following its route across a world reload, or after " +
                "drifting out of simulation and back. Note that turning this OFF does not stop a reloaded ship " +
                "-- cruise persists on its own -- it only stops it STEERING, which is how a route used to be " +
                "lost. Default true."
        )
        var pathResumeOnLoad = true
        // endregion

        // region Ship following (Sneak+F -- see the org.valkyrienskies.eureka.follow package)
        // Station-keeping on another ship. Unlike a route, this owns the THROTTLE as well as the wheel, because
        // holding position beside a moving vessel is a speed problem before it is a steering one.

        @JsonSchema(
            description = "Ship following: how far Sneak+F reaches to pick up a target, in blocks, for the " +
                "SMALLEST ships. Bigger hulls see further -- every 5 blocks of your own ship's footprint adds " +
                "followTargetRangeStep, up to followTargetRangeMax. The ray is blocked by terrain and by hulls " +
                "in the way, so you must actually be able to see what you are pointing at. May exceed " +
                "followBreakRange: a pursuit begun beyond that distance runs for as long as it is still making " +
                "ground (see followBreakSlack). Default 80.0."
        )
        var followTargetRange = 80.0

        @JsonSchema(
            description = "Ship following: blocks of reach each 5 blocks of footprint adds to followTargetRange. " +
                "Measured on YOUR ship, not the target -- the reach is how far a vessel can pick something out " +
                "and set off after it, which is a fact about the vessel giving the order. At the defaults a " +
                "5-block raft reaches 80, a 20-block hull reaches 200 and a 40-block one reaches 360. " +
                "Default 40.0."
        )
        var followTargetRangeStep = 40.0

        @JsonSchema(
            description = "Ship following: the furthest Sneak+F will ever reach, in blocks. Hit at a footprint " +
                "of 60 with the default base and step; past that the biggest hulls all see the same distance. " +
                "Default 520.0."
        )
        var followTargetRangeMax = 520.0

        @JsonSchema(
            description = "Ship following: smallest gap of clear water held alongside the leader, in blocks. " +
                "The gap is measured hull to hull, not centre to centre -- both hulls' own widths are added on " +
                "top of it -- and it is what two of the smallest possible ships would hold. The gap kept astern " +
                "of the leader starts here too (see followTrailGapStep). Default 4.0."
        )
        var followGapBase = 4.0

        @JsonSchema(
            description = "Ship following: blocks of hull footprint that buy one more block of gap. A ship's " +
                "footprint is the mean of its two horizontal spans, and the two ships' footprints are averaged, " +
                "so a 38-block ship following a 22-block one is sized as 30. The result is rounded DOWN, so " +
                "at the default 5.0 a footprint of 38 holds 11 blocks and only 40 reaches 12. Default 5.0."
        )
        var followGapStep = 5.0

        @JsonSchema(
            description = "Ship following: the widest the gap may ever open, in blocks. Reached at a footprint " +
                "of 60 with the default base and step; past that the biggest hulls hold station no further out " +
                "than each other. Default 12.0."
        )
        var followGapMax = 12.0

        @JsonSchema(
            description = "Ship following: how far from its STATION a follower may be dragged, in blocks, before " +
                "it gives up and coasts to a stop. Measured from the station rather than from the leader, so a " +
                "big hull holding a wide berth is not already half way to its limit while perfectly in formation. " +
                "This is what happens when a leader is simply faster -- the follower is never given speed it " +
                "doesn't have, so it falls behind until this trips. Default 180.0."
        )
        var followBreakRange = 180.0

        @JsonSchema(
            description = "Ship following: how far BELOW the leader a follower may be, in blocks, before the " +
                "pursuit is called off (after followBreakGrace). A submarine following a ship can dive freely " +
                "within it. Default 100.0."
        )
        var followBreakDepth = 100.0

        @JsonSchema(
            description = "Ship following: how far ABOVE the leader a follower may be, in blocks, before the " +
                "pursuit is called off (after followBreakGrace). An airship following a ship can climb freely " +
                "within it. Default 160.0."
        )
        var followBreakHeight = 160.0

        @JsonSchema(
            description = "Ship following: seconds the pilot must HOLD turn, forward/reverse, sway or halt to take " +
                "the ship off the follow. Shorter holds still steer and the follow takes over again. Space/V never " +
                "break a follow: submarines and airships climb and dive freely while following. 0 = never. " +
                "Default 4.0."
        )
        var followManualBreakHold = 4.0

        @JsonSchema(
            description = "Ship following: seconds the follower must be adrift CONTINUOUSLY before the pursuit " +
                "is called off. Anything shorter than this is a leader manoeuvring, not a leader escaping -- a " +
                "hard turn swings the station point away faster than any hull can follow, and without this the " +
                "pursuit would die on the first corner. Reset to zero the moment the ship is back inside its " +
                "limit. Default 4.0."
        )
        var followBreakGrace = 4.0

        @JsonSchema(
            description = "Ship following: blocks of ground a distant pursuit may LOSE before it counts as " +
                "adrift. Only matters while further from station than followBreakRange, which is where a " +
                "long-range order starts: there the test is against the closest that pursuit has managed rather " +
                "than the flat limit, and this is the slack in it. Without slack any tick that ended a hair " +
                "further out than the best so far would break the pursuit off. Default 20.0."
        )
        var followBreakSlack = 20.0

        @JsonSchema(
            description = "Ship following: how far ahead the follower aims, in blocks, when steering off a " +
                "sideways error. It sets how hard a ship crabs toward its station: the aim is offset by the " +
                "sideways error at this distance, so an error equal to this one is a 45-degree lean and the " +
                "angle eases off as it closes. Higher = a lazier, straighter join; lower = a sharper cut in. " +
                "Being ahead of or behind station never steers at all -- that is the throttle's job. Default 30.0."
        )
        var followLookahead = 30.0

        @JsonSchema(description = "Ship following: commanded yaw rate per radian of heading error. Default 0.8.")
        var followTurnGain = 0.8

        @JsonSchema(
            description = "Ship following: how much of the yaw the ship ALREADY has is taken back out of the " +
                "turn demand. Steering on heading error alone is a spring with no damper -- the hull is still " +
                "swinging hardest at the moment the error reaches zero, so it sails past and comes back. Raise " +
                "it if a follower wallows from side to side; lower it if it is slow to answer the wheel. Note " +
                "that it also softens the steady turn rate, by 1/(1 + this). Default 0.6."
        )
        var followTurnDamping = 0.6

        @JsonSchema(
            description = "Ship following: m/s of closing speed asked for per block of along-track error. This " +
                "is the 'gradually come alongside' knob -- lower is a more patient approach. Default 0.2."
        )
        var followClosingGain = 0.2

        @JsonSchema(
            description = "Ship following: cap in m/s on how much FASTER than the leader a follower will try to " +
                "go while closing. A cap on the closing rate rather than on absolute speed, so a follower can " +
                "still chase a fast leader -- it just doesn't rush the last stretch. Default 6.0."
        )
        var followClosingSpeed = 6.0

        @JsonSchema(
            description = "Ship following: how hard a follower may back up, in m/s, when it has overshot its " +
                "station. Small on purpose -- normally it just eases off and lets the leader draw ahead. Also " +
                "how much slower than the leader a ship goes while dropping back to change sides, where it " +
                "counts as at least 1.0, so that a change of sides always gets round. Default 2.0."
        )
        var followReverseSpeed = 2.0

        @JsonSchema(
            description = "Ship following: hold station with the two hulls' BOTTOMS level rather than their " +
                "centres, so a deep ship coming alongside a shallow one doesn't sit half its draught under " +
                "water -- and a formation in the air reads as ships on one deck. Off = the old centre-to-" +
                "centre height. Default true."
        )
        var followMatchKeel = true

        @JsonSchema(
            description = "Ship following: commanded climb/dive speed in m/s per block of altitude error, for " +
                "matching the leader's level. Default 0.5."
        )
        var followVerticalGain = 0.5

        @JsonSchema(
            description = "Ship following: altitude error in blocks below which no vertical is commanded at all. " +
                "Not just a nicety on a submarine -- the depth hold latches only while the commanded vertical " +
                "is exactly zero, so without a deadband a sub at station would flick the hold on and off every " +
                "tick. Default 1.5."
        )
        var followVerticalDeadband = 1.5

        @JsonSchema(
            description = "Ship following: how fast the commanded speed may RISE, in m/s per second. This is " +
                "the launch feel -- a follower ordered after a moving leader spools up at this rate instead of " +
                "zooming straight to the leader's speed. Slowing down is never rate-limited (braking beside " +
                "another hull must not wait on a ramp), and a huge value restores the old instant zoom. " +
                "Default 5.0."
        )
        var followAcceleration = 5.0

        @JsonSchema(
            description = "Ship following: leader speed in m/s below which she counts as stopped, for circling. " +
                "A ship ordered to Circle trails astern of a leader going faster than this, and starts circling " +
                "once the leader has stayed below it for followStopSeconds. A pirate's pursuit, which keeps " +
                "station alongside, starts its laps as soon as it has caught up with a leader below it. Two " +
                "ships following each other circle regardless of this. Default 2.0."
        )
        var followCircleBelow = 2.0

        @JsonSchema(
            description = "Ship following: orbit speed in m/s while circling a stopped leader or a mutual " +
                "follow partner. Slowish reads best -- these are laps of honour, not attack runs. Default 4.0."
        )
        var followCircleSpeed = 4.0

        @JsonSchema(
            description = "Ship following: blocks of clear water held while circling, on top of the hulls' " +
                "own sizes. The radius is the LEADER's half-diagonal (the follower passes every bearing, " +
                "so the leader's longest reach must clear) plus the FOLLOWER's half-beam (it flies " +
                "tangentially, presenting its side), plus this. May be NEGATIVE to pull an orbit tight -- " +
                "it is floored so ships can never circle through each other. Ignores followGapMax, which " +
                "governs the alongside station rather than the orbit. Default 0.0."
        )
        var followCircleGap = 0.0

        @JsonSchema(
            description = "Ship following: the widest a circle may get, in blocks ACROSS (0 = no cap). This " +
                "is the lever for keeping two big ships orbiting inside gun range instead of drifting out " +
                "to a radius neither can shoot across -- the hull sizes still set the floor, so a cap " +
                "tighter than the ships themselves is refused rather than obeyed. Default 140.0."
        )
        var followCircleMaxDiameter = 140.0

        @JsonSchema(
            description = "Ship following: how far onto the leader's OTHER side a follower must end up, as a " +
                "fraction of the standoff, before it gives up its side and takes station on that one. This is " +
                "hysteresis: a follower sitting directly astern is on neither side, and without a margin it " +
                "would flip between port and starboard every tick. Raise it to make sides stickier. Default 0.5."
        )
        var followSideFlipMargin = 0.5

        @JsonSchema(
            description = "Ship following: blocks of footprint that buy one more block of clear water ASTERN of " +
                "the leader -- for a ship following Behind, for a Circling order trailing a leader under way, " +
                "and for the point a ship changing sides crosses behind her. The same rule as the beam gap (from " +
                "followGapBase, the two ships' footprints averaged, rounded down) in finer steps, because a ship " +
                "needs more room astern of another than beside her. At the defaults two 5-block rafts trail 6 " +
                "blocks apart, two 40-block ships 20 and two 70-block galleons 32. 0 = always followGapBase. " +
                "Default 2.5."
        )
        var followTrailGapStep = 2.5

        @JsonSchema(
            description = "Ship following: the most clear water a follower ever leaves astern of her leader, in " +
                "blocks, hull to hull. Reached at a footprint of 70 with the default base and step. Default 32.0."
        )
        var followTrailGapMax = 32.0

        @JsonSchema(
            description = "Ship following: blocks a ship swings out past her station as she drops back to change " +
                "sides. A follower ordered from one beam of the leader to the other -- or anywhere else across " +
                "the leader's hull -- never cuts across her: she eases off, turns gently away by this much (out " +
                "past any ship queued astern of her on that side first), drops back astern of the leader and of " +
                "any ship keeping station there, crosses, and comes up the far side. However large this is, or " +
                "however short followLookahead, the turn away beside the leader is held to an angle her stern " +
                "can swing through clear of the hull inside her: a few degrees for a big ship. A ship already " +
                "astern crosses over at her own depth, once past any ship on the far beam there. 0 = drop " +
                "straight back along her own line. Default 3.0."
        )
        var followSwapVeer = 3.0

        @JsonSchema(
            description = "Ship following: seconds the leader must stay below followCircleBelow before a ship " +
                "ordered to Circle her counts her as stopped and starts circling; until then she trails astern. " +
                "The leader counts as under way again once she has held 0.5 m/s above followCircleBelow for a " +
                "second, and the follower falls in astern of her until she stops again. The two speeds and the " +
                "wait keep a leader drifting near the line from flipping her follower back and forth. " +
                "Default 2.0."
        )
        var followStopSeconds = 2.0
        // endregion

        // region Crew (Sneak+C -- see the org.valkyrienskies.eureka.crew package)
        // A ship helm is a villager workstation like a barrel or a fletching table, except that it employs more
        // than one villager: a ship needs a crew, not a shopkeeper. Berths are bought with Hearts of the Sea and
        // belong to the PLAYER, but are counted per ship -- so one captain's eight can crew two vessels at four
        // apiece. Nothing here is per ship category, so all of it lives on the base `server` block.

        @JsonSchema(
            description = "How many villagers one ship helm can employ at once. This is the point-of-interest " +
                "ticket count, and it is the one thing that makes a helm unlike every vanilla job site: a barrel " +
                "employs one villager, a helm employs a crew. Read ONCE at startup and baked into each helm's POI " +
                "record the first time that block is seen, so lowering it does NOT evict villagers from helms " +
                "that already exist. Beware the interaction with villages: an unemployed villager will notice a " +
                "job site 48 blocks away, so a helm docked near one can pull this many villagers off their own " +
                "workstations. Default 64."
        )
        var crewmanHelmPoiTickets = 64

        @JsonSchema(
            description = "How close, in blocks, a villager must get to a helm for it to count as having reached " +
                "its workstation. 1 is what every vanilla job site uses and is almost certainly what you want; " +
                "raising it mostly just lets crewmen work from further down the deck. Default 1."
        )
        var crewmanHelmPoiRange = 1

        @JsonSchema(
            description = "How many shipwrights one Shipwright's Bench can employ at once. Like the helm above " +
                "this is a point-of-interest ticket count, and it carries the same two warnings: it is read " +
                "ONCE at startup and baked into each bench's POI record the first time that block is seen, so " +
                "changing it needs a full restart and does NOT evict shipwrights from benches that already " +
                "exist; and an unemployed villager will notice a job site 48 blocks away, so a bench built " +
                "near a village can pull villagers off their own workstations. Only the middle block of the " +
                "bottom row is the job site, so this is the count for the whole desk and not for each of its " +
                "six blocks. Default 2."
        )
        var shipwrightsBenchPoiTickets = 2

        @JsonSchema(
            description = "How many crew a player can command on any ONE ship before offering a single Heart of " +
                "the Sea to a helm. The limit is per ship, not a global budget: with eight berths you can crew " +
                "one hull to six and another to eight. Raising this applies retroactively to anyone who has " +
                "never spent a heart. Default 4."
        )
        var crewSlotsBase = 4

        @JsonSchema(
            description = "The most berths any player can ever hold, and so the most hands any ONE crew can " +
                "muster -- a crew can never outgrow its captain's berths. Each Heart of the Sea offered to a " +
                "helm buys exactly one, so the default pair means a full crew costs 60 hearts. Default 64."
        )
        var crewSlotsMax = 64

        @JsonSchema(
            description = "Ender pearls charged per head when a crew is called to a ship they were not already " +
                "serving on. Calling the crew a wheel ALREADY keeps is free, however often -- so ordinary " +
                "sailing, reassembling a ship and letting a bottled ship out never cost anything. Paid out of " +
                "the ship's chests and barrels first, and only then out of the captain's own pockets. Set to 0 " +
                "to make swapping crews free. Default 1."
        )
        var crewPassagePearls = 1

        // (0.1.4) VillagerTemptation: the emerald lure, ticked beside Call Crewman.
        @JsonSchema(
            description = "(0.1.4) Whether villagers follow a player holding an emerald, the way cows follow wheat. An " +
                "emerald in the main hand or the off hand tempts every villager within 10 blocks: they walk to about " +
                "2.5 blocks from the player and stand looking at him while he holds it, following when he moves, and " +
                "go back to their day when he puts it away, leaves, changes dimension or gets more than 16 blocks " +
                "ahead. Hired crewmen follow too, on a ship or ashore, which is a way to lead one somewhere. Babies " +
                "and nitwits follow; wandering traders do not. A villager who is seated (a stationed gunner, a " +
                "passenger), asleep, trading, panicking or caught up in a raid is left alone, and so is a crewman " +
                "answering a call or running to a fire, or a shipwright serving a captain. With two players holding " +
                "emeralds, a villager follows the nearer one. Default true."
        )
        var villagersFollowEmeralds = true

        // region Cannons
        // The restock receipt used to be switched here, world-wide, with its own duration beside it. Both
        // moved to the client: `clientMessages.storesResults` and `.storesReceipts` for whether the two
        // lines appear, and `client.messageSeconds` for how long they hold. A HUD is a per-player thing,
        // and an operator deciding what every captain reads was the wrong shape for it.

        // A gunner picks how much powder goes behind the ball at the breech -- 1x, 2x or 3x -- and each of
        // the three carries its OWN four numbers, repeated below rather than scaled off one base arc.
        //
        // Scaling would have been less config to read, but it would also make the three levels the same
        // curve sampled at three points: steepening the light charge into a proper lob would flatten the
        // heavy one by the same act, because there would only ever be one arc. Independent sets are what
        // let 1x be a mortar and 3x a rifle, which is the entire reason a gunner is offered the choice.
        //
        // They interact within a level: speed sets the range, gravity sets how far the shot bends on the
        // way, and drag decides how quickly it stops being fast enough for gravity not to matter.
        //
        // Gravity, drag and reload ship IDENTICAL across the three so that out of the box only the muzzle
        // velocity differs -- a starting point that changes one thing rather than four. Tune from there.

        @JsonSchema(
            description = "1x charge (1 gunpowder): blocks a cannonball travels each tick. Sets the range and " +
                "how flat the shot looks. Default 3.5."
        )
        var cannonShotSpeed1x = 3.5

        @JsonSchema(
            description = "1x charge: blocks per tick squared the shot falls. The main control over the ARC -- " +
                "raise it to lob, lower it toward a straight line. Default 0.025."
        )
        var cannonShotGravity1x = 0.025

        @JsonSchema(
            description = "1x charge: fraction of its speed a shot keeps each tick. Below 1.0 it slows in " +
                "flight, which shortens the range and steepens the tail of the arc rather than changing its " +
                "start. 1.0 is no drag at all. Default 0.97."
        )
        var cannonShotDrag1x = 0.97

        @JsonSchema(
            description = "1x charge: seconds a cannon takes to reload. PER GUN -- a six-gun broadside fires " +
                "six times in this window -- so gun count, not this number, sets a ship's weight of fire. " +
                "Default 2.0."
        )
        var cannonReloadSeconds1x = 2.0

        @JsonSchema(description = "2x charge (2 gunpowder): blocks a cannonball travels each tick. Default 5.0.")
        var cannonShotSpeed2x = 5.0

        @JsonSchema(description = "2x charge: blocks per tick squared the shot falls. Default 0.05.")
        var cannonShotGravity2x = 0.05

        @JsonSchema(description = "2x charge: fraction of its speed a shot keeps each tick. Default 0.98.")
        var cannonShotDrag2x = 0.98

        @JsonSchema(description = "2x charge: seconds a cannon takes to reload, per gun. Default 4.0.")
        var cannonReloadSeconds2x = 4.0

        @JsonSchema(description = "3x charge (3 gunpowder): blocks a cannonball travels each tick. Default 6.5.")
        var cannonShotSpeed3x = 6.5

        @JsonSchema(description = "3x charge: blocks per tick squared the shot falls. Default 0.075.")
        var cannonShotGravity3x = 0.075

        @JsonSchema(description = "3x charge: fraction of its speed a shot keeps each tick. Default 0.99.")
        var cannonShotDrag3x = 0.99

        @JsonSchema(description = "3x charge: seconds a cannon takes to reload, per gun. Default 6.0.")
        var cannonReloadSeconds3x = 6.0

        @JsonSchema(
            description = "Seconds a cannonball may fly before it is spent and vanishes. The ceiling on " +
                "range for slow, low-gravity lobs: raise it and a shot can cross an ocean; the gunnery AI " +
                "still plans at most ten seconds ahead as a CPU guard, so crews simply will not USE arcs " +
                "longer than that -- hand-laid guns will. Default 24.0."
        )
        var cannonShotMaxFlightSeconds = 24.0

        @JsonSchema(
            description = "Whether a flying cannonball keeps the chunks along its path loaded and " +
                "simulating (the ender-pearl treatment). Off, a shot that outruns the loaded area hangs " +
                "frozen at the simulation edge until somebody comes near, impact delayed accordingly. " +
                "Costs chunk loads along the flight line of every airborne shot; flip it live with " +
                "/armada cannons chunk-loading. Default true."
        )
        var cannonballChunkLoading = true

        @JsonSchema(
            description = "How many cannonballs stack in an inventory slot, 1 to 99. Applied when items " +
                "register, so changing it needs a game restart. The guns' own magazines hold 64 a slot " +
                "regardless -- this is about hauling and hold space, which is where the balance lever " +
                "actually sits. Default 64."
        )
        var cannonballStackSize = 64

        @JsonSchema(
            description = "How many empty Ship Bottles stack in a slot, 1 to 64. Applied when items " +
                "register, so changing it needs a game restart. 16, like snowballs: a bottle is a whole " +
                "ship's worth of glasswork, not a trinket. (A FILLED bottle never merges with a bottle " +
                "holding a different ship regardless -- the ship rides the item's data.) Default 16."
        )
        var shipBottleStackSize = 16

        @JsonSchema(
            description = "How many seconds a thrown Ship Bottle has to get back to whoever threw it, counted " +
                "from when it heads home. When the time runs out it appears straight in their inventory, " +
                "wherever they are. While it is out, and its thrower is online, the bottle keeps the chunk it is " +
                "in loaded, like an ender pearl. It flies home while the thrower is in its dimension and within 256 blocks; otherwise it " +
                "waits in the air, still counting, until they come back within range, the time runs out, or " +
                "another player walks into its chunk, which sends it to the thrower at once. A capture finishes " +
                "even if the thrower leaves the dimension straight after throwing. If the thrower leaves the " +
                "game it goes into their inventory, unless they leave dead or falling into the void, when it waits for their " +
                "next login. 0 sends it straight to the inventory. -1 means it never runs " +
                "out: once a bottle has had to wait it stays put, keeping its chunk loaded while its thrower is online, " +
                "until a player walks into that chunk (the thrower: it flies to them; anyone else: it goes to " +
                "the thrower). At -1 it also stays when its thrower logs off, and wakes at their next login. " +
                "Anything below -1 is corrected to -1. The file is read when the game starts; /armada bottles " +
                "return-seconds changes it while playing. Default 30."
        )
        var shipBottleReturnSeconds = 30

        // Cannonball damage. Damage is a LADDER, not a range: the guaranteed blocks always go, then every
        // entry in the chances list is rolled independently for one more block -- so a round lands near its
        // floor most shots and touches its ceiling rarely. The list is written as whole percents,
        // "80,70,50": each entry is one extra block's chance, and HOW MANY entries there are is the most
        // the ladder can add. All of these read live, so a /reload retunes every round in the air and
        // every tooltip. The shipped numbers are tuned so each tier's average is guaranteed + (sum of
        // chances) -- keep that sum in mind when adjusting a rung, or a tier quietly changes power while
        // its printed range stays put.

        @JsonSchema(description = "Copper ball: blocks always destroyed. Default 1.")
        var cannonballCopperGuaranteed = 1

        @JsonSchema(description = "Copper ball: extra-block chances, in percent. Default \"75,50,25\" (range 1-4, average 2.5).")
        var cannonballCopperExtraChances = "75,50,25"

        @JsonSchema(description = "Copper incendiary round: surviving blocks set alight after the hole is made. Default 2.")
        var cannonballCopperIncendiary = 2

        @JsonSchema(description = "Iron ball: blocks always destroyed. Default 2.")
        var cannonballIronGuaranteed = 2

        @JsonSchema(description = "Iron ball: extra-block chances, in percent. Default \"80,70,50\" (range 2-5, average 4.0).")
        var cannonballIronExtraChances = "80,70,50"

        @JsonSchema(description = "Iron incendiary round: surviving blocks set alight. Default 3.")
        var cannonballIronIncendiary = 3

        @JsonSchema(description = "Steel ball: blocks always destroyed. Default 3.")
        var cannonballSteelGuaranteed = 3

        @JsonSchema(description = "Steel ball: extra-block chances, in percent. Default \"80,60,40,20\" (range 3-7, average 5.0).")
        var cannonballSteelExtraChances = "80,60,40,20"

        @JsonSchema(description = "Steel incendiary round: surviving blocks set alight. Default 4.")
        var cannonballSteelIncendiary = 4

        @JsonSchema(description = "Gold ball: blocks always destroyed. Default 2.")
        var cannonballGoldGuaranteed = 2

        @JsonSchema(description = "Gold ball: extra-block chances, in percent. The long descending tail is gold's whole character -- a low floor and a high, rare ceiling. Default \"90,85,75,65,50,25,10\" (range 2-9, average 6.0).")
        var cannonballGoldExtraChances = "90,85,75,65,50,25,10"

        @JsonSchema(description = "Gold incendiary round: surviving blocks set alight. Default 5.")
        var cannonballGoldIncendiary = 5

        @JsonSchema(description = "Netherite ball: blocks always destroyed. Default 6.")
        var cannonballNetheriteGuaranteed = 6

        @JsonSchema(description = "Netherite ball: extra-block chances, in percent. Default \"80,70,60,40,20,10\" (range 6-12, average 8.8).")
        var cannonballNetheriteExtraChances = "80,70,60,40,20,10"

        @JsonSchema(description = "Netherite incendiary round: surviving blocks set alight. Default 9.")
        var cannonballNetheriteIncendiary = 9

        @JsonSchema(
            description = "Explosive rounds: blocks added to every metal's guaranteed floor. The charge is " +
                "the same gunpowder whatever ball carries it, so the bonus is identical across metals. " +
                "Default 3."
        )
        var cannonExplosiveBonusGuaranteed = 3

        @JsonSchema(
            description = "Explosive rounds: extra-block chances added as their own short ladder, in " +
                "percent. Default \"60,30\" (so an explosive round is +2 guaranteed and up to +4 total)."
        )
        var cannonExplosiveBonusChances = "60,30"

        @JsonSchema(
            description = "Explosive rounds: whether the charge craters as a SPHERE at the point of impact " +
                "instead of eating its way through whatever it reached. On, the rolled block count buys a " +
                "radius and everything destructible inside it goes -- a shell buried in a hillside spends " +
                "about its whole count, one that lands on the surface leaves a crater of the same width with " +
                "only the ground half taken, which is how TNT and creepers read. Off, an explosive round goes " +
                "back to the solid shot's flood fill, which bores rather than craters. Flip it live with " +
                "/armada cannonballs explosive sphere. Default true."
        )
        var cannonExplosiveBlastSphere = true

        @JsonSchema(
            description = "Explosive rounds: blast radius in blocks, overriding the roll. Zero lets the " +
                "rolled block count choose the radius, which is what keeps the damage ladders meaningful; " +
                "set a number here and every explosive round bursts to exactly that width whatever it rolled " +
                "and whatever metal carried it. Default 0.0."
        )
        var cannonExplosiveBlastRadius = 0.0

        @JsonSchema(
            description = "Explosive rounds: the largest blast radius allowed, however big the roll or the " +
                "override. A burst is a cube's worth of block reads and writes inside a single tick, so this " +
                "is the line past which one shell would stall the server rather than damage it. Set far above " +
                "anything the shipped ladders can reach -- past about 12 the carve is already a visible hitch. " +
                "Default 24.0."
        )
        var cannonExplosiveMaxBlastRadius = 24.0

        @JsonSchema(
            description = "Armor-piercing rounds: each strike's share of the OPENING hit's roll, in " +
                "percent, first entry first. How many entries there are is how many times the round " +
                "strikes before it is spent; every share is of the first roll, never of the last strike, " +
                "and no strike ever takes less than one block. Default \"100,75,50,25\" (four strikes, " +
                "losing steam)."
        )
        var cannonArmorPiercingStrikePercents = "100,75,50,25"

        // region (0.1.5) Emerald cannonballs
        // The one round that takes enchantments, at an enchanting table and nowhere else. The enchantments' rarity,
        // costs and level counts are data (data/vs_eureka/enchantment, overridable by a datapack); what each does is here.
        // Every list below is by level, first entry level I; a level past the end of its list uses the last entry.

        @JsonSchema(
            description = "How many emerald cannonballs stack in an inventory slot, 1 to 99, and so how many one " +
                "enchanting covers: a stack in the table takes one enchantment between them. Applied when " +
                "items register, so changing it needs a game restart. Default 16."
        )
        var emeraldCannonballStackSize = 16

        @JsonSchema(
            description = "How many of a metal's chance rungs an emerald coat makes certain. It raises the lowest roll " +
                "by this much and never the highest, so the damage is steadier rather than bigger. Default 2."
        )
        var cannonEmeraldBonusGuaranteed = 2

        @JsonSchema(
            description = "The most enchantments an enchanting table will put on one emerald cannonball, one per visit. " +
                "Commands are not held to it. Default 3."
        )
        var emeraldCannonballMaxEnchantments = 3

        @JsonSchema(
            description = "Homing: how hard a round steers for its target, 0 to 100. At 0 it does not; at 100 it always " +
                "gets there, and only something in the way stops it. The turn per tick grows with the square of " +
                "this (12 degrees at 100, 4.3 at 60, 1.1 at 30) and its drop shrinks to match. Default 100."
        )
        var cannonEnchantHomingStrength = 100

        @JsonSchema(
            description = "Homing: how high a gun must be aimed, in degrees above the horizon, for the round to go over " +
                "the top of the ship and drop straight down on her open deck. Aimed lower, it goes for her hull. Over " +
                "90 turns the drop off. Default 30.0."
        )
        var cannonEnchantHomingHighAngle = 30.0

        @JsonSchema(
            description = "Homing: how far ahead of itself a round looks for a ship, in blocks. It takes the one " +
                "nearest its line of flight, never a ship of the vessel that fired it. Default 256.0."
        )
        var cannonEnchantHomingRange = 256.0

        @JsonSchema(
            description = "Velocity I to V: extra muzzle speed, in percent. Default \"25,50,80,115,160\"."
        )
        var cannonEnchantVelocitySpeedPercents = "25,50,80,115,160"

        @JsonSchema(
            description = "Velocity I to V: how much of the powder charge's gravity and drag the round still feels, in " +
                "percent. Lower is flatter. Default \"85,65,45,25,8\"."
        )
        var cannonEnchantVelocityDropPercents = "85,65,45,25,8"

        @JsonSchema(
            description = "Velocity: how far a round flies before it is gone, in blocks, on top of the flight-time cap " +
                "every shot has. It loads the chunks ahead of it while cannonballChunkLoading is on. Default " +
                "1024.0."
        )
        var cannonEnchantVelocityRange = 1024.0

        @JsonSchema(
            description = "Incendiary I to III: how many blocks the hit sets alight. Default \"6,11,16\"."
        )
        var cannonEnchantIncendiaryBlocks = "6,11,16"

        @JsonSchema(
            description = "Incendiary I to III: how long fire spreads on the ship it hit, in seconds, as if " +
                "shipFireSpreads were on for her alone. The crew still fights it. Default \"10,20,30\"."
        )
        var cannonEnchantIncendiarySpreadSeconds = "10,20,30"

        @JsonSchema(
            description = "Storm Caller I to III: how many bolts strike the ship it hit, one after another over a few " +
                "seconds, wherever her outside is open to the sky or the sea. Default \"6,10,14\"."
        )
        var cannonEnchantStormStrikes = "6,10,14"

        @JsonSchema(
            description = "Storm Caller: the most blocks one bolt sets alight; each sets 1 to this many. These fires do " +
                "not spread. Default 3."
        )
        var cannonEnchantStormFires = 3

        @JsonSchema(
            description = "Storm Caller: what one bolt does to every player and mob within about 3 blocks of it, whoever's " +
                "crew they are, in points of damage (2 to a heart). It turns nobody into a witch. 0 for none. Default 5.0."
        )
        var cannonEnchantStormDamage = 5.0

        @JsonSchema(
            description = "Freeze: the longest a ship stays locked in the ice, in seconds. She is free sooner if most " +
                "of the ice melts or is broken, and at once from a potion of Thawing. 0 turns Freeze off. Default 20.0."
        )
        var cannonEnchantFreezeSeconds = 20.0

        @JsonSchema(
            description = "Breach: how many blocks more than an explosive round of the same metal its explosion is " +
                "worth. Default 1."
        )
        var cannonEnchantBreachBonusBlocks = 1

        @JsonSchema(
            description = "Bomb I to III: how much wider than an explosive round of the same metal its explosion is, in " +
                "blocks of radius. cannonExplosiveMaxBlastRadius still caps it. Default \"0.75,1.5,2.25\"."
        )
        var cannonEnchantBombRadius = "0.75,1.5,2.25"

        @JsonSchema(
            description = "Boarding: what the trip costs whoever fired the gun, in points of damage (2 to a heart). The " +
                "same as an ender pearl by default. It never kills a mob. Default 5.0."
        )
        var cannonEnchantBoardingDamage = 5.0

        @JsonSchema(
            description = "Boarding: how long nothing can hurt them after they arrive, in seconds, their own fire and " +
                "lightning included. Default 0.6."
        )
        var cannonEnchantBoardingShieldSeconds = 0.6

        @JsonSchema(
            description = "Boarding: how long a crew's gunner stays where his ball took him before he is back at his gun, " +
                "in seconds. A pirate stays as long as he is aboard. Default 5.0."
        )
        var cannonEnchantBoardingGunnerSeconds = 5.0

        @JsonSchema(
            description = "Windburst I to V: how far from the impact it reaches, in blocks. It goes through walls. Default " +
                "\"10,20,30,40,50\"."
        )
        var cannonEnchantWindburstRange = "10,20,30,40,50"

        @JsonSchema(
            description = "Windburst I to V: how high it lifts whoever is right at the impact, in blocks. Default " +
                "\"2.5,5,7.5,10,12.5\"."
        )
        var cannonEnchantWindburstLift = "2.5,5,7.5,10,12.5"

        @JsonSchema(
            description = "Windburst I to V: how far away it throws whoever is right at the impact, in blocks, over level " +
                "ground. Default \"4,8,12,16,20\"."
        )
        var cannonEnchantWindburstThrow = "4,8,12,16,20"

        @JsonSchema(
            description = "Windburst: how much of its strength is left at the edge of its range, in percent. It falls off " +
                "evenly from the impact. Default 50.0."
        )
        var cannonEnchantWindburstEdgePercent = 50.0

        // endregion

        @JsonSchema(
            description = "Whether a cannonball exploding against WORLD terrain pushes the crater into " +
                "Voxy's distant LODs right away (ship hits never do; disassembly already has its own " +
                "path). Costs a chunk re-ingest per touched chunk per volley, so it is a toggle -- flip " +
                "it live with /armada cannons voxy-lod. Does nothing when Voxy is not installed. " +
                "Default true."
        )
        var cannonballVoxyLodUpdates = true
        // endregion

        @JsonSchema(
            description = "Whether fire on an assembled ship behaves like fire anywhere else. Off (the " +
                "default), a fire aboard a ship burns away only the block it is actually attached to and " +
                "then goes out -- it never lights a neighbour and never leaves a new fire behind, so an " +
                "incendiary round costs you hull rather than the whole vessel. Turn it on for vanilla " +
                "fire, and expect a wooden ship to burn to the waterline. Ships only; fire ashore is " +
                "never touched. Default false."
        )
        var shipFireSpreads = false

        // How long a contained fire takes to eat through what it caught on. Each fire rolls its own
        // duration once, uniformly between these two, so a burning ship reads as a scatter of holes
        // opening at different moments rather than a row of them going at once. Ignored entirely when
        // shipFireSpreads is on, since vanilla then owns the timing.

        @JsonSchema(
            description = "Fewest seconds a fire on a ship takes to burn through the block it is attached " +
                "to. Default 3.0."
        )
        var shipFireBurnSecondsMin = 3.0

        @JsonSchema(
            description = "Most seconds a fire on a ship takes to burn through the block it is attached to. " +
                "Raise both of these to make a hull fire something a crew can answer, lower them to make an " +
                "incendiary round bite immediately. Default 20.0."
        )
        var shipFireBurnSecondsMax = 20.0

        // The fire party (see the crew package's FireBrigade). Note the whole watch only sees fires while
        // shipFireSpreads is OFF -- the containment bookkeeping it reads from is what tracks them -- so with
        // vanilla spreading on, the crew stand by while the ship burns, which is arguably also realistic.

        @JsonSchema(
            description = "How far along the deck, in blocks of horizontal distance, a firefighter notices a " +
                "fire from wherever they happen to be standing. Default 28.0."
        )
        var fireWatchHorizontalBlocks = 28.0

        @JsonSchema(
            description = "How far above or below them, in blocks, a firefighter notices a fire. Deliberately " +
                "much shorter than the horizontal reach so a flame at the masthead does not send the whole " +
                "party up the rigging -- burning sails are nobody's job. Default 14.0."
        )
        var fireWatchVerticalBlocks = 14.0

        @JsonSchema(
            description = "Within this many blocks of the flame, in any direction, a firefighter is close " +
                "enough to put it out -- a fire one deck below their feet is doused through the planks. " +
                "Default 4.0."
        )
        var fireWatchDouseBlocks = 4.0

        @JsonSchema(
            description = "Seconds a firefighter pauses after dousing a fire before making for the next one. " +
                "Default 2.0."
        )
        var fireWatchRestSeconds = 2.0

        @JsonSchema(
            description = "How many sets of ship plans a player can keep with shipwrights before buying more. " +
                "Plans are held per player and readable at every bench in the world, not per bench. Default 3."
        )
        var shipwrightSlotsStart = 3

        @JsonSchema(
            description = "The most sets of ship plans any player can ever hold. Each Heart of the Sea offered " +
                "to a Shipwright's Bench buys exactly one, so the default pair means a full shelf costs 29 " +
                "hearts. Deliberately the same currency and ceiling as crew berths. Default 32."
        )
        var shipwrightSlotsMax = 32

        @JsonSchema(
            description = "Whether shipwrights take repair work at all. Off, the book has no Yard page and " +
                "the bench builds only. Default true."
        )
        var shipwrightRepair = true

        @JsonSchema(
            description = "Whether a shipwright will start mending before the whole repair bill is paid. On, " +
                "the Repair button works with whatever has been handed over, and blocks go back keel-up -- " +
                "lowest first, bow to stern, port to starboard -- until the pot runs dry. Off, a repair is " +
                "all-or-nothing as a build is. Default true."
        )
        var shipwrightPartialRepair = true

        @JsonSchema(
            description = "Whether a Shipwright-profession villager can be signed on as crew. Off, Sneak+C " +
                "refuses them -- a shipwright's place is the bench. Default true."
        )
        var shipwrightCrew = true

        @JsonSchema(
            description = "How much of a hull must still match a set of plans before a shipwright accepts it " +
                "as the same vessel, as a percentage, 1 to 99. Counted as a total of the plans' non-air " +
                "blocks, not per block-type. Lower it to let a shipwright take on a wreck; raise it to stop " +
                "one set of plans being used to rebuild a different ship. Clamped: anything at or below 0 " +
                "reads as 1, anything at or above 100 reads as 99 -- 0 would let any hull pass as any ship, " +
                "and 100 would accept only a hull with nothing wrong with it. Default 20."
        )
        var shipwrightRepairPercentage = 20

        @JsonSchema(
            description = "How far from a Shipwright's Bench, in blocks, a shipwright can see and work on a " +
                "ship. Every assembled hull inside it is listed at once, so a captain can moor a whole " +
                "armada off a harbor and have all of it in the book -- and an armada's children come along " +
                "whenever their parent is in range, however far out they trail. Default 100."
        )
        var shipwrightRepairBlockRange = 100.0

        @JsonSchema(
            description = "Whether right-clicking a shipwright VILLAGER opens the shipwright's book. Off, " +
                "the villager waves you toward a bench instead -- but still files blueprints and still " +
                "sells shelf space, so progression never dead-ends. Default true."
        )
        var shipwrightVillagerAccess = true

        @JsonSchema(
            description = "Whether right-clicking a Shipwright's Bench empty-handed opens the shipwright's " +
                "book directly, no villager needed: the plans, to change them, build or bottle. Building at " +
                "the bench charges no yard fee. The bench uses its own range (shipwrightBenchBlockRange), so " +
                "a bench on the pier and the villager wandering behind it each see their own yard. Blueprints " +
                "and Hearts of the Sea held out to the bench are shipwrightBenchOffering. Default true."
        )
        var shipwrightBenchAccess = true

        @JsonSchema(
            description = "Whether a Shipwright's Bench takes what a shipwright would, no villager needed: a " +
                "blueprint held out to it files its plans, and a Heart of the Sea buys a shelf slot. Separate " +
                "from shipwrightBenchAccess (the book), so either can be offered on its own. Default true."
        )
        var shipwrightBenchOffering = true

        @JsonSchema(
            description = "How far from a Shipwright's Bench, in blocks, the BENCH itself can see and work " +
                "on a ship when opened directly (shipwrightBenchAccess). The villager's own reach stays " +
                "shipwrightRepairBlockRange. Default 100."
        )
        var shipwrightBenchBlockRange = 100.0

        // region Altering a set of plans
        // A captain may strike decoration off a design and build the hull without it, and may build a design
        // out of a different material of the same kind. Both are lenses over the census as filed -- the page
        // itself never changes -- so anything switched off here simply stops being offered.

        @JsonSchema(
            description = "Whether a captain may leave decoration and furniture off a design when the " +
                "shipwright builds it. Off, every block on the page must be paid for. Default true."
        )
        var shipwrightExclude = true

        @JsonSchema(
            description = "Whether a required material may be swapped for another of the SAME KIND -- any " +
                "slab for any slab, any whole block for any whole block. Never across kinds: a slab does " +
                "not become a plank. Default true."
        )
        var shipwrightSwapMaterials = true

        @JsonSchema(
            description = "Whether the swap above also applies to STRUCTURE -- planks, logs, stone, the hull " +
                "itself -- rather than only to decoration and furniture. Default true: rebuilding a design " +
                "in another wood is most of the point of being able to swap a material at all."
        )
        var shipwrightSwapFoundational = true

        @JsonSchema(
            description = "Whether a shipwright will break a ship up for its materials. The hull is " +
                "counted into a claim list the captain draws down at their own pace -- nothing is " +
                "dropped -- but the ship itself is gone and cannot be brought back. Default true."
        )
        var shipwrightDismantle = true

        // The dismantle fee. A shipwright breaking a ship up is doing a job, and the yard charges for it by
        // the size of the hull -- so scrapping a raft is free and scrapping a first-rate is a real decision.
        //
        // Charged against the hull's LIVE block count, walked at the moment the book is opened, not against
        // her plans or the count she was assembled at. A ship shot half to pieces is half a ship, and the
        // bill says so. Cargo is not counted: the coal in her engines and the wheat in her hold are not
        // hull, and the claim list hands them straight back anyway.
        //
        // Paid out of the captain's own pockets. Two items are provided because one currency is a rule and
        // two is an economy -- leave the second blank for the ordinary case.

        @JsonSchema(
            description = "How many blocks of hull one unit of the dismantle fee covers. A hull is charged " +
                "one unit per WHOLE multiple and never rounds up, so at the default 1000 a 1278-block ship " +
                "pays 1 and a 19,879-block ship pays 19. 0 or less makes dismantling free. Default 1000."
        )
        var shipwrightDismantleFeeBlocks = 1000

        @JsonSchema(
            description = "Hulls smaller than this many blocks are broken up for nothing -- a rowboat is not " +
                "worth a shipwright's invoice. Default 1000, which lines up with the unit size so the first " +
                "unit is also the first charge. Set it to 0 to charge for EVERYTHING: a 30-block raft still " +
                "owes nothing by the unit maths, so it pays the minimum of one unit instead, which is how a " +
                "world makes even the smallest scrapping cost something."
        )
        var shipwrightDismantleFeeFreeBelow = 1000

        @JsonSchema(
            description = "The item a dismantle fee is paid in. Blank charges nothing. Default " +
                "minecraft:emerald -- at one per 1000 blocks and a 50,000-block assembly ceiling, the most " +
                "a ship can ever cost to scrap is 50."
        )
        var shipwrightDismantleFeeItem = "minecraft:emerald"

        @JsonSchema(
            description = "How many of shipwrightDismantleFeeItem one unit costs. Default 1."
        )
        var shipwrightDismantleFeeCount = 1

        @JsonSchema(
            description = "A SECOND item charged alongside the first, for worlds that want a dismantle to " +
                "cost more than one currency. Blank -- the default -- charges only the first."
        )
        var shipwrightDismantleFeeItem2 = ""

        @JsonSchema(
            description = "How many of shipwrightDismantleFeeItem2 one unit costs. Default 0."
        )
        var shipwrightDismantleFeeCount2 = 0
        // endregion

        // region Commissioning a ship
        // The build fee. Priced exactly as the dismantle fee is, off the size of the hull, and defaulting to
        // the same numbers -- a shipwright's labour is a shipwright's labour whichever direction it runs in.
        //
        // Charged UP FRONT, which is the one place the two differ. A dismantle is paid for after the hull is
        // gone, because charging for a job that did not happen is unforgivable; a build is paid for before
        // the first plank changes hands, so the yard never sits on a hull's worth of timber against an
        // unpaid invoice. Once paid it is not charged again however many trips the materials take, and it
        // is owed afresh the next time the same plans are commissioned.
        //
        // Quoted off the plans as DRAWN. Striking the decor off lowers the materials owed and not the fee:
        // the count on the card is the count in the quote, and a hull is the same size to build whatever a
        // captain decides to leave out of it.
        //
        // Paid out of the captain's own pockets. Two items are provided because one currency is a rule and
        // two is an economy -- leave the second blank for the ordinary case.

        @JsonSchema(
            description = "How many blocks of hull one unit of the build fee covers. A hull is charged one " +
                "unit per WHOLE multiple and never rounds up, so at the default 1000 a 2999-block ship pays " +
                "2 and a 19,879-block ship pays 19. 0 or less makes building free. Default 1000."
        )
        var shipwrightBuildFeeBlocks = 1000

        @JsonSchema(
            description = "Hulls smaller than this many blocks are built for nothing -- a rowboat is not " +
                "worth a shipwright's invoice. Default 1000, which lines up with the unit size so the first " +
                "unit is also the first charge. Set it to 0 to charge for EVERYTHING: a 30-block raft still " +
                "owes nothing by the unit maths, so it pays the minimum of one unit instead."
        )
        var shipwrightBuildFeeFreeBelow = 1000

        @JsonSchema(
            description = "The item a build fee is paid in. Blank charges nothing -- which is what a world " +
                "wanting the old materials-only shipwright sets. Default minecraft:emerald."
        )
        var shipwrightBuildFeeItem = "minecraft:emerald"

        @JsonSchema(
            description = "How many of shipwrightBuildFeeItem one unit costs. Default 1."
        )
        var shipwrightBuildFeeCount = 1

        @JsonSchema(
            description = "A SECOND item charged alongside the first, for worlds that want a build to cost " +
                "more than one currency. Blank -- the default -- charges only the first."
        )
        var shipwrightBuildFeeItem2 = ""

        @JsonSchema(
            description = "How many of shipwrightBuildFeeItem2 one unit costs. Default 0."
        )
        var shipwrightBuildFeeCount2 = 0
        // endregion

        // region Ship damage repercussions
        // Integrity = 100 minus the damage taken, as a percentage of the ship's block count at assembly, so 100
        // is pristine and the numbers below are integrity thresholds, not damage amounts. Each lost block counts
        // by where it was on the hull (damageHullWeighting); maintained live, and a block put back where one was
        // lost repairs exactly that loss. See ShipIntegrity.

        @JsonSchema(
            description = "Whether damage slows, sinks and eventually ungoverns a ship at all. Off, a hull " +
                "shot half to pieces sails exactly like a new one. Default true."
        )
        var shipDamageRepercussions = true

        @JsonSchema(
            description = "Whether where a block was on the hull decides how much losing it costs. On, a lost " +
                "block counts damageWeightKeel in the keel layers, damageWeightBottomHalf in the rest of the " +
                "bottom half of the ship's height, damageWeightTopHalf in the top half, and wool and balloons " +
                "always count damageWeightSoft -- so a holed hull sinks long before shot-up sails matter. Off, " +
                "every block counts the same. A submarine (Submarine box ticked, with an air pocket) always " +
                "counts every block the same. Default true."
        )
        var damageHullWeighting = true

        @JsonSchema(
            description = "How much losing one block in the top half of the ship's height counts, against a " +
                "plain block's 1. Default 0.5."
        )
        var damageWeightTopHalf = 0.5

        @JsonSchema(
            description = "How much losing one block in the bottom half of the ship's height counts, against a " +
                "plain block's 1. Default 2.0."
        )
        var damageWeightBottomHalf = 2.0

        @JsonSchema(
            description = "How much losing one block in the keel layers counts, against a plain block's 1. The " +
                "keel is the bottom layer of a ship up to damageKeelLayerStep blocks tall, the bottom two up to " +
                "twice that, and so on. Default 3.0."
        )
        var damageWeightKeel = 3.0

        @JsonSchema(
            description = "How much losing one wool or balloon block counts, wherever it is on the ship. Default 0.5."
        )
        var damageWeightSoft = 0.5

        @JsonSchema(
            description = "How many blocks of ship height buy one keel layer: a ship 1 to 12 tall has a 1-layer " +
                "keel, 13 to 24 a 2-layer keel, 120 a 10-layer keel. A one-layer raft is all keel. Default 12."
        )
        var damageKeelLayerStep = 12

        @JsonSchema(
            description = "How long a ship counts as in a fight after she last took a hostile hit: a cannonball, any " +
                "explosion (your own TNT and creepers included), fire burning through a block, or a projectile " +
                "popping a balloon. In seconds. Other blocks lost to nobody (ice melting, a cactus breaking " +
                "itself) still count as damage but do not start a fight. Blocks players break " +
                "by hand, with tools or in creative are not damage, except while the ship is in a fight -- and " +
                "on a pirate ship, where they always count. Default 30."
        )
        var damageCombatSeconds = 30

        @JsonSchema(
            description = "Ship integrity (percent of its assembled block count) at which damage starts to " +
                "cost speed. Default 95 -- a ship feels its first scratches almost at once, which is what " +
                "makes the readout worth watching."
        )
        var damageSpeedLossStart = 95

        @JsonSchema(
            description = "Ship integrity at which the speed loss reaches its full damageSpeedLossMaxPercent " +
                "-- the loss ramps linearly between this and damageSpeedLossStart, and worse damage costs no " +
                "more. Default 45, which is a few points above the freefall line: a ship is at her slowest " +
                "for a little while before she stops answering at all."
        )
        var damageSpeedLossFull = 45

        @JsonSchema(
            description = "The most speed a damaged ship can lose, as a percent of its top speed. Default 50."
        )
        var damageSpeedLossMaxPercent = 50

        @JsonSchema(
            description = "Ship integrity at which a damaged ship starts to settle -- airships lose altitude, " +
                "boats lose buoyancy while their keel is in water. The rate ramps linearly from nothing here " +
                "to damageSinkMaxMetersPerSecond at damageSinkFull. Ascend still applies its full force, so " +
                "a ship with the power can fight the descent while repairs are made. Default 85."
        )
        var damageSinkStart = 85

        @JsonSchema(
            description = "Ship integrity at which the settle rate reaches its full " +
                "damageSinkMaxMetersPerSecond; worse damage sinks no faster. Default 45."
        )
        var damageSinkFull = 45

        @JsonSchema(
            description = "The fastest a damaged ship settles, in m/s, reached at damageSinkFull. Default 2.5."
        )
        var damageSinkMaxMetersPerSecond = 2.5

        @JsonSchema(
            description = "Below this integrity the ship goes ungoverned -- it ragdolls exactly as if every " +
                "helm aboard were broken, and cannot be driven until repaired back to this line, at which " +
                "point the gyro rights it and the wheel answers again. Default 45."
        )
        var damageFreefallBelow = 45

        @JsonSchema(
            description = "Whether a hull going ungoverned breaks every wheel aboard her and turns her " +
                "gunners off their guns. A ship that can no longer answer her helm has no further use for " +
                "one, and a crew still sighting down a barrel while the deck falls away reads as a bug. " +
                "Happens ONCE per descent, so a helm placed on a falling hull -- a boarder claiming a prize " +
                "-- is not smashed the moment it goes down. Applies to pirates and players alike. " +
                "Default true."
        )
        var damageFreefallBreaksHelm = true

        // A pirate hull answers to its own set of the same five numbers, because a pirate ship is a PRIZE:
        // the whole reason to shoot one is to take it, so the line where she stops answering her wheel is
        // the line where a boarding party can reach her -- not the line where a captain's own ship would
        // give up. Which set applies is decided by the WHEEL aboard, never by who is standing at it. A
        // pirate-marked helm makes the hull a pirate; breaking that wheel is what conquering one means,
        // and from that moment the prize sails under the player numbers above, repairs and all.

        @JsonSchema(
            description = "Whether pirate ships answer to their own damage thresholds (the pirateDamage* " +
                "keys below) rather than the player-ship ones above. Off, one set of numbers governs every " +
                "hull afloat. Default true."
        )
        var pirateDamageOwnThresholds = true

        @JsonSchema(
            description = "Pirate-ship integrity at which damage starts to cost speed. Default 100 -- a " +
                "raider pays for her damage from the first plank, so a broadside tells on her at once."
        )
        var pirateDamageSpeedLossStart = 100

        @JsonSchema(
            description = "Pirate-ship integrity at which the speed loss reaches its full " +
                "pirateDamageSpeedLossMaxPercent. Default 65, a few points above the freefall line: she " +
                "is already at her slowest for the last of her integrity, and still steering, before she " +
                "stops answering at all."
        )
        var pirateDamageSpeedLossFull = 65

        @JsonSchema(
            description = "The most speed a damaged pirate ship can lose, as a percent of her top speed. " +
                "Default 50."
        )
        var pirateDamageSpeedLossMaxPercent = 50

        @JsonSchema(
            description = "Pirate-ship integrity at which she starts to settle. Default 75."
        )
        var pirateDamageSinkStart = 75

        @JsonSchema(
            description = "Pirate-ship integrity at which the settle rate reaches its full " +
                "pirateDamageSinkMaxMetersPerSecond. Default 65."
        )
        var pirateDamageSinkFull = 65

        @JsonSchema(
            description = "The fastest a damaged pirate ship settles, in m/s. Default 2.5."
        )
        var pirateDamageSinkMaxMetersPerSecond = 2.5

        @JsonSchema(
            description = "Below this integrity a pirate ship goes ungoverned: her wheel is struck. If her crew " +
                "were already killed (the white wheel) she is held for the conquest window " +
                "(pirateConquestFreezeMinutes), then founders; (0.1.4) with her crew still alive there is no " +
                "window, only every vessel's short helm-less hold and countdown (helmlessGraceSeconds), and she " +
                "sinks or falls as a wreck. Default 60: a player's ship must be shot to 45 before she is " +
                "anyone's, a raider only to 60, so a prize can be taken before she is scrap."
        )
        var pirateDamageFreefallBelow = 60

        @JsonSchema(
            description = "Below this integrity a pirate ship's wheel BREAKS ITSELF, which is the same " +
                "thing as being conquered by gunfire: the hull founders, comes apart where it lies, and " +
                "hands its berth back to the regeneration clock. Without it a raider shot to pieces at sea " +
                "simply drifts -- ungoverned, still assembled, waiting forever for a wheel nobody is coming " +
                "to break. Default 60, five points below pirateDamageFreefallBelow, so she goes ungoverned " +
                "first and is visibly dying before she gives up. 0 disables it."
        )
        var pirateHelmBreaksBelow = 60
        // endregion

        // region Helm-less foundering
        // A ship that loses its last wheel dies: it ragdolls (an airship falls), water drains its buoyancy
        // to nothing however many floaters it carries, it sinks slow under drag, and once it comes to rest
        // -- seabed or hillside -- it is taken apart where it lies. Placing a helm aboard at ANY point,
        // underwater included, makes it a working ship again on the very next tick. Applies to every ship,
        // the pirates' and the players' alike.
        // (0.1.4, 12-16) A short hold with a countdown above the hotbar first. Foundered in the water she is a wreck
        // (see Ship wrecks); come to rest on land she is torn down in a crash, upright, her bottom half taking the
        // wreck shatter and her top half crashTopShatterScale of it. A hull with no ship parts at all (no floaters,
        // balloons, engines, anchors, ballast or VS2 blocks) has no countdown and is never torn down on land; a hull
        // marked as a submarine (sealed, Submarine box ticked) is a submarine, never one of those.

        @JsonSchema(
            description = "Whether a ship whose last helm breaks is given a grace period before the dying " +
                "starts. During the grace she rides on exactly as she was -- bobbing on the water, hanging " +
                "in the air -- and everyone aboard or near her sees it count down above the hotbar (not for a " +
                "hull with no ship parts at all, unless she is marked as a submarine). Off, the old behaviour: " +
                "instant ragdoll and free fall. " +
                "Default true."
        )
        var helmlessGraceEnabled = true

        @JsonSchema(
            description = "How long that grace lasts, in seconds, for every vessel: boats, airships, submarines, " +
                "and pirate ships whose wheel is broken while their crew still lives. 0 means INDEFINITE: the " +
                "ship never founders and never breaks up, floating derelict until a helm returns. (A pirate " +
                "whose crew were killed first and whose white wheel was then broken gets the conquest window, " +
                "pirateConquestFreezeMinutes, instead.) Range 0 or more. Default 5.0."
        )
        var helmlessGraceSeconds = 5.0

        @JsonSchema(
            description = "How long a helm-less hull touching water takes to lose ALL its buoyancy, in " +
                "seconds. Floaters, balloons and honest wood buy nothing here -- without a wheel the sea " +
                "always wins, only this slowly. Default 10.0."
        )
        var helmlessBuoyancyLossSeconds = 10.0

        @JsonSchema(
            description = "How long a helm-less hull must rest -- on the ground an airship dropped onto, a " +
                "beach a boat drifted onto -- before it breaks up into blocks where it lies, in seconds. The " +
                "last window to slap a helm on and save her. A hull that founders in the water is a wreck " +
                "instead, on the wreck timer (wreckGroundTimerSeconds); this one also serves there only when " +
                "wreckBurialEnabled is off. Default 10.0."
        )
        var helmlessSettleSeconds = 10.0

        // (0.1.4) The land crash (ShipFoundering.scuttle crash, ShipAssembler.unfillShip crash).
        @JsonSchema(
            description = "How much of the wreck shatter chances (wreckShatterChances) a helm-less ship's TOP half " +
                "takes when she crashes on land and is torn down. Her bottom half, which ground into the land as " +
                "she came to rest, takes them in full; her top half takes them times this, so at 0.2 a balloon " +
                "(60%) is lost 12% of the time. Sail blocks no line names (concrete sails, say) roll at the wood " +
                "line's chance. She comes apart upright and on the grid, never rolled or buried. 0 spares her top " +
                "half entirely, 1 treats it like the bottom. Range 0.0 to 1.0. Default 0.2."
        )
        var crashTopShatterScale = 0.2
        // endregion

        // region Ship wrecks
        // A ship SHOT DOWN is a different thing from one whose wheels were merely broken, and only the first
        // gets any of this. There are two ways to be shot down: her integrity falls past damageFreefallBelow,
        // or she loses her WHEEL to an enemy and nobody claims her. The one death that is NOT a wreck is a
        // captain unmaking her own ship -- mine the wheel out of a hull you built and she comes apart the
        // way she always did.
        // (0.1.4, 12-16) A third way in, the sea: ANY helm-less hull that founders in water is a wreck once the water
        // has drained her, a captain's own ship included (shatter and all), and waits for the bed before she breaks up.
        // Underwater, every wreck's waterloggable blocks come out waterlogged and its campfires and candles out. Only on
        // land does a captain's own helm-less ship stay out of this; she ends in the land crash (crashTopShatterScale).
        //
        // A wreck falls exactly as any dying hull falls, on her own collision, so the deck stays solid
        // underfoot the whole way down and riders still fall with her. What changes is where she ENDS UP.
        // As she breaks up she is laid onto her side and put UNDER the ground she came to rest on, so her
        // blocks merge with the landscape -- half in the sand, coral standing through her deck -- instead of
        // punching a ship-shaped hole in it.
        //
        // How far under is measured by a notional box far smaller than the hull: think of it as the only
        // part of her still solid enough to hold her weight, and she settles until THAT would have grounded.
        // The burial scales with the ship, so a first-rate goes most of a deck deeper than a raft does.

        @JsonSchema(
            description = "Whether a shot-down ship -- or (0.1.4) any helm-less ship that sank in the water -- is " +
                "laid on her side and buried when she breaks up. Off, she comes apart upright and on the surface, " +
                "exactly as a ship disassembled at her own wheel does (still waterlogged where she lies in water). " +
                "A ship whose helm was broken on land ends in the land crash either way. Default true."
        )
        var wreckBurialEnabled = true

        @JsonSchema(
            description = "The wreck box for a small hull -- width, height, length in blocks, the length " +
                "laid along the hull's longer horizontal span. Deliberately far smaller than the ship: the " +
                "gap between the two is exactly how deep she buries herself. Default [1, 2, 3]."
        )
        var wreckBoxSmall: List<Int> = listOf(1, 2, 3)

        @JsonSchema(
            description = "The wreck box for a medium hull -- a fishing boat, a small raider. " +
                "Default [1, 3, 5]."
        )
        var wreckBoxMedium: List<Int> = listOf(1, 3, 5)

        @JsonSchema(
            description = "The wreck box for a large hull. Default [2, 5, 7]."
        )
        var wreckBoxLarge: List<Int> = listOf(2, 5, 7)

        @JsonSchema(
            description = "Assembled block count at or above which a wreck uses wreckBoxMedium rather than " +
                "wreckBoxSmall. Default 5000."
        )
        var wreckBoxMediumMinBlocks = 5000

        @JsonSchema(
            description = "Assembled block count at or above which a wreck uses wreckBoxLarge. Default 15000."
        )
        var wreckBoxLargeMinBlocks = 15000

        @JsonSchema(
            description = "How much of a wreck ends up UNDER the ground she came to rest on, as a fraction " +
                "of her height once she is laid on her side. 0.5 -- the default -- puts the surface through " +
                "her middle: half of her showing, half of her in the seabed. Measured against her ROLLED " +
                "height, so a ship 36 blocks wide that tips over shows about 18 of them whatever her masts " +
                "were doing beforehand. Push it past 0.6 and hulls start disappearing entirely."
        )
        var wreckBurialFraction = 0.5

        @JsonSchema(
            description = "How far a wreck is rolled onto her side as she breaks up, in degrees. Rounded to " +
                "a multiple of 90, because only those keep her blocks on the world grid. 0 lays her down " +
                "level -- buried, but still the right way up. Note that block STATES are never rolled: a " +
                "capsized hull keeps every stair, ladder and door facing the way it faced in the shipyard, " +
                "and vanilla quietly knocks off whatever no longer has anything to hang on. Default 90."
        )
        var wreckRollDegrees = 90

        @JsonSchema(
            description = "What a ship loses on the way down, so that salvaging a wreck is worth less than " +
                "taking the ship -- which is the whole argument for boarding one and putting your own wheel " +
                "on her instead of sinking her. Each line is a block id or a #block tag, then a space, then " +
                "a PERCENT chance that block is destroyed rather than laid down. Rolled independently per " +
                "block, so a wreck comes up ragged and holed rather than evenly thinned. Read IN ORDER and " +
                "the first matching line wins, because tags overlap and JSON guarantees no ordering. " +
                "Applies ONLY to a sunk ship -- shot down, or (0.1.4) any helm-less ship that foundered in the " +
                "water, your own included -- and to a helm-less ship crashing on land (her bottom half in full, " +
                "her top half by crashTopShatterScale): a captain taking her own hull apart at the wheel, " +
                "underwater or otherwise, loses nothing. An empty list disables it."
        )
        var wreckShatterChances: List<String> = listOf(
            "#vs_eureka:balloons 60",
            "#minecraft:wool 60",
            "#vs_eureka:wreck_lights 50",
            "vs_eureka:engine 40",
            "minecraft:chest 30",
            "minecraft:trapped_chest 30",
            "#vs_eureka:wreck_wood 20"
        )

        @JsonSchema(
            description = "How little a wreck must move, in blocks per second, to count as having touched " +
                "down. Looser than the helm-less settle test on purpose: a wreck is not being waited on to " +
                "see whether she can be saved, only to see where she finally lies. (0.1.4) She must also have " +
                "a solid block under her keel, or have lain still for 5 seconds on end, so a hull slowed in " +
                "open water by her splash is not taken for one on the bed. Default 0.35."
        )
        var wreckLandedEpsilon = 0.35

        @JsonSchema(
            description = "How long after touching down a wreck waits before breaking up, in seconds. The " +
                "clock starts on first contact and never restarts, so a hull that keeps sliding still comes " +
                "apart on schedule. She will still wait beyond this for anyone aboard to leave. Default 30.0."
        )
        var wreckGroundTimerSeconds = 30.0

        @JsonSchema(
            description = "How far outside a wreck, in blocks, still counts as being aboard her for the " +
                "purpose of holding off the break-up. Generous because a sunken wreck is looted by SWIMMING " +
                "through it, and a swimmer never registers as standing on a deck. Default 5.0."
        )
        var wreckPlayerInfluenceMargin = 5.0

        @JsonSchema(
            description = "Whether a pirate's wheel is proof against her own damage while any of her crew " +
                "still live -- so a raider must be emptied of hands before she can be shot down. Off, she " +
                "gives out on integrity alone as before. Default true."
        )
        var wreckPirateHelmNeedsCrewDead = true

        @JsonSchema(
            description = "Whether the conquest window happens only when a player is actually aboard as the " +
                "wheel breaks. On, a prize nobody boarded starts falling at once and is a wreck to be " +
                "salvaged rather than a hull to be claimed. Off, every conquest holds for the full window " +
                "whether or not anyone came. (0.1.4) Only a white wheel, her crew killed, opens a window at " +
                "all; a wheel broken while her crew lives never does. Default false."
        )
        var wreckPirateHoldNeedsPlayer = false
        // endregion

        // region Pirate ships
        //
        // Generated pillager ships: how often they are placed, which hulls they draw from, proximity
        // zones, the 20-second warning, wake-up and pursuit. RARITY and the hull MIX are vanilla worldgen
        // data, so the JSON under data/vs_eureka/worldgen carries the shipped defaults and PirateWorldgen
        // writes these over the loaded registries as the server starts, before any chunk is generated --
        // a change therefore takes effect next launch, and only on ground generated after it. Note that
        // turning pirateShipsEnabled off stops the manager
        // (no zones, no wake-ups) but does not un-gate already-placed pirate helms: the black wheel is a
        // blockstate fact. /vs pirate set-mark reclaims one by hand if it comes to that.

        @JsonSchema(
            description = "Master switch for pirate ships: whether they GENERATE at all, and the machinery " +
                "behind them -- berth adoption, proximity zones, wake-up and pursuit. Off, no new pirate " +
                "ship is placed in any ground generated from then on, her pillagers included. Ships in " +
                "chunks that ALREADY exist are already written into the save and stay where they are -- " +
                "break the wheel or delete them. Takes effect on the next launch. Default true."
        )
        var pirateShipsEnabled = true

        @JsonSchema(
            description = "How rare generated pirate ships are: the side, in CHUNKS, of the grid cell each " +
                "one is placed in. Bigger is rarer. For scale, vanilla spaces a village at 34 and a " +
                "woodland mansion at 80. Takes effect on the next launch, and only in chunks generated " +
                "after it -- ground that already exists keeps the ships it was born with. Default 30."
        )
        var pirateShipSpacing = 30

        @JsonSchema(
            description = "The minimum gap, in CHUNKS, between two generated pirate ships -- how far into " +
                "its own cell a hull may be nudged. Must be less than pirateShipSpacing and is clamped " +
                "below it if it is not, because vanilla divides by the difference. The closer the two " +
                "numbers, the more evenly spread and less clustered the ships. Default 10."
        )
        var pirateShipSeparation = 10

        @JsonSchema(
            description = "Pirate proximity sphere: radius = the hull's horizontal half-diagonal times this. " +
                "Bigger ships see further, exactly as the follow reach does. A ship counts as inside the " +
                "moment any part of its hull crosses the line, not just its centre. Default 3.0."
        )
        var pirateZoneScale = 3.0

        @JsonSchema(
            description = "Pirate proximity sphere: the radius never shrinks below this many blocks, however " +
                "small the hull. Default 64.0."
        )
        var pirateZoneMinRadius = 64.0

        // REMOVED: pirateZoneClampToSimulationDistance.
        //
        // It capped every ring at the player's simulation distance, because a sleeping site could only
        // notice anyone while its wheel was ticking and a wheel ticks only inside that distance. The cap was
        // honest then and is obsolete now: sleeping sites are found in the PERSISTED store and measured
        // against the player directly, with no wheel and no loaded chunk (see `PirateShips.scanZones`).
        //
        // Worth remembering WHY it had to go rather than merely defaulting off: while it was on it silently
        // ate `pirateZoneScale`, so raising the scale did nothing on any ordinary simulation distance. A
        // setting that appears broken is worse than one that is documented as overridden, and leaving the
        // lever in place would have left the trap in place with it. Jackson ignores unknown keys, so an
        // existing vs_eureka.json carrying the old entry loads fine and the entry is dropped on next write.

        @JsonSchema(
            description = "How many seconds a player standing inside a pirate ship's zone is given to get " +
                "clear before the ship assembles and gives chase. Default 15."
        )
        var pirateCountdownSeconds = 15

        @JsonSchema(
            description = "Hard cap on pirate ships ASSEMBLED at once, server-wide. Assembly is " +
                "the heaviest thing this feature does unattended, so the cap is a safety rail, not a " +
                "difficulty dial. Default 3."
        )
        var pirateMaxAssembled = 3

        @JsonSchema(
            description = "Global cooldown between any two pirate wake-ups, in seconds, so a fleet of " +
                "dormant ships cannot all assemble in the same breath. Default 15.0."
        )
        var pirateAssemblyCooldownSeconds = 15.0

        @JsonSchema(
            description = "How long a pirate whose pursuit broke stays assembled, in minutes, waiting for " +
                "its quarry to wander back. A trespasser in the zone inside this window resumes the " +
                "pursuit at once, with no countdown; when it closes the ship disassembles itself and the " +
                "site goes back to the full 15-second ceremony. Default 2.0."
        )
        var pirateLingerMinutes = 2.0

        @JsonSchema(
            description = "An assembled pirate ship with no player within this many blocks disassembles " +
                "itself IMMEDIATELY, linger or no linger -- an assembled ship is live physics, and physics " +
                "for an audience of nobody is pure cost. Default 400.0."
        )
        var pirateStandDownRange = 400.0

        @JsonSchema(
            description = "How long after a pirate crew's last member falls before a fresh complement " +
                "respawns on the deck, in minutes -- while the wheel still stands. Killing the crew turns " +
                "the wheel white and breakable; this is the window to break it. Default 5.0."
        )
        var pirateRespawnMinutes = 5.0

        @JsonSchema(
            description = "How long a conquered pirate ship holds after its wheel breaks, in minutes: afloat " +
                "and upright, settling a little by her size, with a countdown to everyone near her. Placing " +
                "any helm aboard inside this window claims the vessel, guns and all; letting it close cuts " +
                "her loose to founder, settle on the seabed, and break up. (0.1.4) Only for the conquest by " +
                "her crew: kill them all, the wheel turns white, break it. A wheel broken while her crew still " +
                "lives (shot out, or struck as she goes ungoverned) opens no window: she gets the short " +
                "helm-less hold (helmlessGraceSeconds) and goes down as a wreck. Default 0.5."
        )
        var pirateConquestFreezeMinutes = 0.5

        @JsonSchema(
            description = "How long a conquered site waits before regenerating a fresh pirate ship, in " +
                "MINECRAFT DAYS on the day clock -- conquer one at dawn and its replacement arrives next " +
                "dawn. /time set walks the wait forward; setting time backwards re-anchors rather than " +
                "freezing the site. Default 1.0."
        )
        var pirateRegenDays = 1.0

        @JsonSchema(
            description = "A site will not regenerate while a player is within this many blocks of it -- " +
                "no ship materialising on somebody's head. Default 16.0."
        )
        var pirateRegenPlayerClearRadius = 16.0

        @JsonSchema(
            description = "How often each size of pirate ship turns up in SHALLOW oceans, as category*share. " +
                "A hull's category is the word that ends its template name, right before its number " +
                "(pirate/pillager-pirate-small2 is small, number 2). " +
                "Shallow is every ocean except the deep and frozen ones. Default [small*100, medium*85, " +
                "large*30]: smalls rule the shallows and larges are rare there."
        )
        var pirateShallowMix: List<String> = listOf("small*100", "medium*85", "large*30")

        @JsonSchema(
            description = "How often each size of pirate ship turns up in DEEP oceans (the biome tag " +
                "vs_eureka:has_structure/pirate_ship_deep, frozen oceans excluded), as category*share. " +
                "Default [small*80, medium*100, large*100]."
        )
        var pirateDeepMix: List<String> = listOf("small*80", "medium*100", "large*100")

        @JsonSchema(
            description = "Each step down a category costs this percent of its first hull's chance. The " +
                "number at the end of the template name is the step, 1 the easiest fight: with 5, " +
                "pillager-pirate-small2 draws 95% as often as pillager-pirate-small1 and small3 90%. Default 5."
        )
        var pirateRankFalloffPercent = 5.0

        @JsonSchema(
            description = "Special pirate ships: template names that are not ranked and only appear in " +
                "deep oceans, sharing pirateSpecialDeepChancePercent of the deep ships between them " +
                "(name*weight splits that share, a bare name is weight 1). A name with no template is " +
                "skipped. Default empty: the Ashen Pearl is a commission only, never a pirate at sea."
        )
        var pirateSpecialHulls: List<String> = emptyList()

        @JsonSchema(
            description = "Percent of the pirate ships in deep oceans that are special ships. Default 1."
        )
        var pirateSpecialDeepChancePercent = 1.0

        @JsonSchema(
            description = "Pirate ships fight back: guns with living mounted gunners solve real arcs and " +
                "fire on any ship carrying a player inside engage range. Off restores the toothless chase. " +
                "Default true."
        )
        var pirateGunneryEnabled = true

        @JsonSchema(
            description = "Ticks between one pirate gun speaking and the next -- the rolling-broadside " +
                "rhythm, same feel as a crew volley's stagger. Also the AI's whole rate limit: one gun " +
                "per this many ticks, per ship. Default 10."
        )
        var pirateCannonStaggerTicks = 10

        @JsonSchema(
            description = "How long a pirate gun takes to reload while her crew are firing at will, in " +
                "seconds -- REPLACING the powder-derived reload every gun would otherwise keep. It is what " +
                "sets a raider's weight of fire: the stagger above only decides which gun speaks next, " +
                "while this decides how often each one can. 0 or less leaves every gun on its own reload. " +
                "Default 3.0."
        )
        var pirateFireAtWillFireRateSeconds = 3.0

        @JsonSchema(
            description = "How far out a pirate ship's guns will engage an enemy hull, in blocks. This is " +
                "the trigger range, not the ballistic limit. Set close to what a triple charge can actually " +
                "carry (the arithmetic asymptote is speed/(1-drag), about 107 blocks) and let the SOLVER " +
                "be the limit: a gun only fires when a real arc exists, so a generous gate costs nothing " +
                "in wasted powder but a tight one leaves pirates silent at ranges they could reach. " +
                "Default 160.0."
        )
        var pirateCannonEngageRange = 160.0

        @JsonSchema(
            description = "How many degrees off a gun's bore line the target may sit and still be fired on. " +
                "A gun never turns -- the ship aims it -- so this is when the broadside counts as bearing. " +
                "Wider means guns speak sooner and spread wider (the lateral miss grows with range); " +
                "narrower means tighter shooting a manoeuvring ship rarely achieves. Default 7.5."
        )
        var pirateCannonBearingToleranceDegrees = 7.5

        @JsonSchema(
            description = "How far the AI's aim point is scattered per shot, in blocks -- deliberate hand " +
                "-tremble laid over the ships' own bobbing, so successive solved shots straddle a deck " +
                "instead of boring one hole. 0 is machine precision. Default 1.5."
        )
        var pirateCannonJitterBlocks = 1.5

        @JsonSchema(
            description = "(0.1.4) Pirate gunners swing each gun 22.5 degrees left, straight ahead or right to whichever " +
                "is likeliest to hit, as a player manning a gun can. Off, they fire only straight ahead. Their guns " +
                "swing back when they lose their target. Default true."
        )
        var pirateCannonSwing = true

        @JsonSchema(
            description = "(0.1.4) Pirate gunners learn where to aim on a ship they are shooting at: they start at her " +
                "deck and, as their shots miss, lay more and more of them low at her keel, where a hit counts three " +
                "times (damageWeightKeel), always mixing the two. A minute without a shot at her and they start over. " +
                "Off, they always aim at her deck. Default true."
        )
        var pirateCannonAdaptiveAim = true

        @JsonSchema(
            description = "Pirate guns stop consuming powder and shot. The magazines must still be STOCKED " +
                "-- an empty gun stays silent, and authored hulls still decide which guns can speak -- but " +
                "nothing is deducted, so a long fight never runs the batteries dry. Default TRUE: a raider is " +
                "furniture of the fight, not a magazine to be looted -- her crew never run dry, her guns give " +
                "nothing while her wheel stands, and once it falls each is cut, once, to a ration of 4-8 " +
                "powder and 1-4 shot."
        )
        var pirateCannonInfiniteAmmo = true

        @JsonSchema(
            description = "Pirate engines stop consuming fuel. The bunkers must still be STOCKED -- an " +
                "engine with an empty slot burns down and goes cold like any other, so an authored hull " +
                "still decides which engines run -- but nothing is deducted, and the heat climbs on the " +
                "same curve, so she makes exactly the power an honest engine would. Default TRUE, and for " +
                "the same reason her magazines are bottomless: a raider who runs out of coal halfway " +
                "through a chase is not a raider, she is scenery. Her bunkers give nothing when broken " +
                "while her wheel stands; once it falls each engine is cut, once, to a ration of 2-8 coal."
        )
        var pirateEngineInfiniteFuel = true

        @JsonSchema(
            description = "Ticks between one gun speaking and the next when the CAPTAIN calls the volley " +
                "-- Shift+G on deck, G at the wheel. The first gun answers the instant the order is given " +
                "and every gun after it waits this long, so 2 is a rolling broadside and 40 is a ship that " +
                "speaks once every two seconds. Deliberately its own key rather than shared with the Fire " +
                "at Will stagger below: a captain's own order can stay fast while the standing order is " +
                "toned down, or the other way about. A fresh order is refused while she is still firing, " +
                "so this really is her rate of fire under command and not merely a rhythm that can be " +
                "pressed through. Default 2."
        )
        var crewBroadsideStaggerTicks = 2

        // region Fire at Will
        // The captain's half of the same machine: a standing order, set from the Operations tab, that has
        // a ship's own villager gun crews lay and fire on the nearest raider without being told each time.
        // The gun-laying is literally the pirates' -- one shared solver -- so these keys exist to let a
        // player crew be tuned as better or worse hands than the pillagers, rather than as a second system.

        @JsonSchema(
            description = "Whether the Fire at Will order exists at all. Off, the toggle does nothing and " +
                "gun crews only ever fire when the captain calls the broadside. Default true."
        )
        var fireAtWillEnabled = true

        @JsonSchema(
            description = "How far out a crew under Fire at Will will engage a raider, in blocks, measured " +
                "hull to hull. The SOLVER is the real limit -- a gun that cannot reach simply refuses -- so " +
                "this is a leash on how eagerly the crew open up, not a range table. Default 160."
        )
        var fireAtWillEngageRange = 160.0

        @JsonSchema(
            description = "How far off its own bore a gun under Fire at Will will accept a target, in " +
                "degrees. A cannon's azimuth is the ship's business; this is how much slop the crew will " +
                "take before waiting for a better bearing. Default 7.5."
        )
        var fireAtWillBearingToleranceDegrees = 7.5

        @JsonSchema(
            description = "The hand-tremble on a Fire at Will shot, in blocks of scatter at the aim point. " +
                "Default 1.0 -- steadier than the pirates' 1.5, because a crew that berths cost Hearts of " +
                "the Sea should shoot a little better than press-ganged pillagers."
        )
        var fireAtWillJitterBlocks = 1.0

        @JsonSchema(
            description = "(0.1.4) Under Fire at Will, your gunners swing each gun 22.5 degrees left, straight ahead or " +
                "right to whichever is likeliest to hit (a locked berth keeps the gun as it is). Their guns swing back " +
                "when they lose the target or the order ends. Default true."
        )
        var fireAtWillSwing = true

        @JsonSchema(
            description = "(0.1.4) Under Fire at Will, your gunners learn where to aim on the raider they are shooting at, " +
                "as pirates do (pirateCannonAdaptiveAim): her deck first, more of them low at her keel as shots miss. " +
                "Default true."
        )
        var fireAtWillAdaptiveAim = true

        @JsonSchema(
            description = "Ticks between one gun of a Fire at Will battery speaking and the next. Every " +
                "gun still reloads on its own clock, so this can only ever make a ship slower -- which is " +
                "exactly what it is for: at 2 it paces the thunder of a full battery, and at 40 it IS the " +
                "ship's weight of fire, one gun every two seconds however many are manned. Separate from " +
                "the captain's own volley above, so a standing order can be leashed without slowing the " +
                "broadside they call by hand. Default 10, the same roll a hand-called broadside has."
        )
        var fireAtWillStaggerTicks = 10

        @JsonSchema(
            description = "How long a gun takes to reload while Fire at Will is up, in seconds -- REPLACING " +
                "the powder-derived reload it keeps under a hand-called broadside. One rate for the whole " +
                "battery, whatever measure each breech is set to, so a captain who turns the order on knows " +
                "exactly how fast their ship speaks. 0 or less leaves every gun on its own reload. " +
                "Default 3.0."
        )
        var cannonFireAtWillFireRateSeconds = 3.0

        @JsonSchema(
            description = "A villager seated at a gun is put fully to sleep -- no brain, no pathfinding, " +
                "no looking about -- and wakes the instant they are stood down. A gunner bolted to a " +
                "cannon has nothing to think about, and thinking is expensive aboard a ship: every block " +
                "a pathfinder reads costs a ship-intersection query, and sixty seated gunners were " +
                "measured taking 95 percent of the server thread. The price is that they stop turning to " +
                "watch you and cannot be traded with while stationed. They still take damage, still die, " +
                "still hold their post. Default true."
        )
        var crewGunnerFreeze = true
        // endregion

        @JsonSchema(
            description = "How far out a pirate crew hand OPENS FIRE with a crossbow or bow, in blocks. " +
                "Vanilla's goals shoot at 8 and 15 -- rowboat distances; a ship's marksman needs deck-to-" +
                "deck reach. The projectile speed boost below is what makes the extra range actually " +
                "carry. Default 24.0."
        )
        var pirateCrewShootRange = 24.0

        @JsonSchema(
            description = "How far a pirate crew hand can SEE a target, in blocks (the follow-range " +
                "attribute stamped on every hand at adoption and respawn). Sets the outer limit on " +
                "acquiring players; the shoot range above is when they act on it. Default 48.0."
        )
        var pirateCrewSightRange = 48.0

        @JsonSchema(
            description = "Crew-fired projectiles (bolts, arrows) fly this many times faster than a " +
                "shore monster's, and twice as straight -- the flat arc that lets a deck marksman " +
                "actually reach the shoot range. 1.0 is vanilla. Default 1.5."
        )
        var pirateCrewProjectileSpeedMultiplier = 1.5

        @JsonSchema(
            description = "(0.1.4) Pirate gunners leave their cannons when a player fights them: each gunner rolls how " +
                "many hits he takes, from this to pirateGunnerDismountMaxHits, then steps off his gun to fight as one of " +
                "her crew, and the gun falls silent. Any melee hit from a player counts, wherever the player stands. A " +
                "ranged hit (an arrow, a crossbow bolt, a trident, a potion, TNT the player lit, a gun's shot) counts " +
                "only while the player who made it is inside her influence border AND touching her: standing on her, " +
                "seated aboard, carried by her after a jump, or with his body against her side, rail or ladder. " +
                "Shooting her gunners from your own ship alongside never takes them off their guns, though it still " +
                "hurts and kills them. Only players' hits that do damage count; pets, snowballs and eggs do not. " +
                "Default 1."
        )
        var pirateGunnerDismountMinHits = 1

        @JsonSchema(
            description = "(0.1.4) The most hits a pirate gunner takes before he leaves his cannon (see " +
                "pirateGunnerDismountMinHits; a minimum above this is held to it). 0 keeps every gunner at his gun " +
                "whatever hits him, as in 0.1.3. Default 2."
        )
        var pirateGunnerDismountMaxHits = 2

        @JsonSchema(
            description = "(0.1.4) How long a pirate gunner who left his cannon stays away from it, in seconds, counted " +
                "from the last moment any player touched her or landed a hit on him that would have counted: he stays " +
                "off his gun for as long as anyone is aboard, and goes back once she has been clear this long. If his " +
                "gun was shot away or a mate took it, he takes another free gun aboard or stays on deck as crew; if " +
                "her pirate wheel is gone, he never goes back. A restart, or the area unloading, puts every gunner " +
                "back at his gun. -1 keeps him away until then. Default 15.0."
        )
        var pirateGunnerReturnSeconds = 15.0
        // endregion

        // endregion

        // region Ships and plants (0.1.4)
        // What a ship does to the plants in her way. The mower (ShipPlantMower) moved into Armada from the VS2 port,
        // whose own copy (shipsDestroyPlants in VS2's server config) Armada switches off while the game runs. The
        // foliage switch is read by EurekaWeights, Armada's block-type provider to VS2's physics.

        // The mode is read in any case (on, On, ON). Jackson 2.14 (the one VS2 bundles) reads enum values case-blind under
        // ACCEPT_CASE_INSENSITIVE_PROPERTIES, not _VALUES (tested in a plain JVM 12-16); both are given, for later versions.
        @field:JsonFormat(
            with = [JsonFormat.Feature.ACCEPT_CASE_INSENSITIVE_PROPERTIES, JsonFormat.Feature.ACCEPT_CASE_INSENSITIVE_VALUES]
        )
        @JsonSchema(
            description = "What a moving ship does to the plants her hull passes through. ON: she cuts kelp, cactus " +
                "and sugar cane away quietly, nothing dropped, and with them the rest of the plant above the cut " +
                "(the rest of a kelp strand, a cactus, a stand of cane); what is below stays, and a kelp stump is " +
                "given a tip that no longer grows. Kelp standing in her dry hold is cut too. OFF: ships cut no " +
                "plants. OCCLUDE: kelp and seagrass are left standing, and each player's game hides the kelp, " +
                "seagrass and sea pickles that stand inside her dry air (hull air or sub air) from view; outside " +
                "her they show as usual. They are not hidden under a shaderpack, or for a player who has " +
                "submarineOccluder switched off. Cactus and sugar cane are still cut. Seagrass is never cut. A parked " +
                "ship cuts nothing. ON, OFF or OCCLUDE, in any case; any other value fails the file's load, like " +
                "any typo. /armada kelp-mower changes it while playing. Default ON."
        )
        var kelpMower = KelpMowerMode.ON

        @JsonSchema(
            description = "Whether ships pass through foliage: leaves of every kind, azaleas, berry bushes, dead " +
                "bushes, cactus, sugar cane, flowers, grass, ferns, saplings, crops, lily pads, vines and other " +
                "bush-type plants. Only the solid parts of a tree stop her, its logs. Kelp and seagrass are not " +
                "affected (they already pass through as water), and waterlogged leaves count as plain water. Such " +
                "blocks built into a ship are not changed: they still collide with the world and count as part of " +
                "her, so the Ship Bottle and blueprints keep them. Block weights are unchanged. Read when blocks " +
                "are first weighed, so a change needs a game restart. Default true."
        )
        var shipsPhaseThroughFoliage = true
        // endregion

        // Armada world collision is engine-resolved: a child is welded to its parent by a rigid VSFixedJoint and
        // collides with the world as a normal physics body, so there is nothing here to tune.
    }
}
