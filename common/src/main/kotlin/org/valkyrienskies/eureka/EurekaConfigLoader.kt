package org.valkyrienskies.eureka

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.mojang.logging.LogUtils
import java.nio.file.Files
import java.nio.file.Path
import kotlin.reflect.KMutableProperty1

/**
 * Reads `config/vs_eureka_armada.json` and copies its values into [EurekaConfig.SERVER] /
 * [EurekaConfig.CLIENT] at mod init. VS 2.5 vs-core removed `registerConfig`, so this
 * is Eureka's replacement until VS2's ModConfigSpec framework is wired up.
 *
 * The file is deliberately NOT `vs_eureka.json`: that name belongs to Eureka Ships, and Armada is a
 * different mod with a different set of knobs. Sharing it would mean each mod silently rewriting the
 * other's file -- the re-serialize below drops keys it does not recognise -- so an install that had both,
 * or a player moving between them, would lose a tuned config without ever being told. Armada keeps its
 * own file and leaves Eureka Ships' alone; nothing is read from or written to the old name.
 *
 * The path resolves against MC's working directory (always the instance root), which
 * keeps the loader platform-agnostic — no FabricLoader / Architectury plumbing needed.
 *
 * Behavior:
 * - File missing: write defaults from the current [EurekaConfig.SERVER]/[EurekaConfig.CLIENT] singletons.
 * - File present and parses: merge values onto the live singletons via Jackson's
 *   `readerForUpdating`, apply each change of defaults the file has not had yet ([changedDefaults],
 *   [upgradeOldDefaults]), then re-serialize so newly-added fields show up on next launch.
 * - File present but malformed: log a warning and do NOT overwrite the user's broken file (so they can
 *   fix it), not even from [save] later in the session. If it does not read as one JSON object (bad
 *   JSON, more after its closing brace, a key given twice), none of it is used. If a value has the
 *   wrong type (a null for a number too), what was read before it stays in use -- blocks go server,
 *   serverBoat, serverAirship, serverSubmarine, client, clientMessages, and a preset is seeded from
 *   "server" before its own block is read -- and the rest is on defaults, with no default upgrade.
 */
object EurekaConfigLoader {
    private val LOGGER = LogUtils.getLogger()
    private val CONFIG_FILE: Path = Path.of("config", "vs_eureka_armada.json")

    // The file's stamp, and what writeConfig writes: the newest change in changedDefaults the file has been looked
    // at for (applied, or left alone because a setting in it was edited), or a newer build's number, kept as it is.
    // It holds the file's own stamp from the moment the file is read and moves on only once upgradeOldDefaults has
    // run (or for a fresh file), so a load that throws part way, then a save(), cannot mark the file upgraded.
    private const val DEFAULTS_VERSION = "defaultsVersion"
    private var defaultsVersion = 0

    // Set while a config file that is there has not been read in full: from when loadOrCreate starts on it until
    // every block is in. A load that throws part way (a typo, a value of the wrong type, the file locked by another
    // program) leaves it set, so save() writes nothing for the rest of the session: the live config is then built-in
    // defaults, or only partly the file's, and writing it out would replace the file the player has to fix. It is
    // cleared before the file is written back, so a file that loaded but could not be rewritten can still be saved.
    private var fileUnread = false

    private val mapper: ObjectMapper = strictMapper()

    /**
     * (S24) A new mapper that reads a config file strictly (S22), for this file and the loot file
     * (EurekaLootLoader), so the two read alike. A new one per call: the loot loader adds settings to its own.
     */
    internal fun strictMapper(): ObjectMapper = ObjectMapper().apply {
        enable(SerializationFeature.INDENT_OUTPUT)
        // A file written by a NEWER build may carry fields this build has dropped. Without this, one such
        // key fails the whole parse and the entire config silently reverts to defaults -- far worse than
        // ignoring the key. The re-serialize after load drops obsolete keys from the file anyway.
        disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        // These three make a typo fail the load instead of reading as something else, which the load's write-back
        // would then save over the player's text: a stray '}' after a value (it closes the root object early, and
        // the rest of the file is dropped), a key given twice (a block or line pasted below its original: the last
        // copy wins), and a null or "" typed for a number or true/false (it reads as 0 or false).
        enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
    }

    @JvmStatic
    fun loadOrCreate() {
        try {
            if (!Files.exists(CONFIG_FILE)) {
                defaultsVersion = newestDefaults
                writeConfig()
                LOGGER.info("Created default Eureka config at {}", CONFIG_FILE.toAbsolutePath())
                return
            }

            fileUnread = true
            // (S24) Read whole and checked to be one JSON object (readObjectTree, shared with the loot file's loader).
            val tree = readObjectTree(CONFIG_FILE)
            // The file's own stamp, taken before any block can throw. A file with none predates every change, or
            // was last rewritten by a build from before the stamp (which drops it); either way all are looked at.
            val from = tree.get(DEFAULTS_VERSION)?.asInt(0) ?: 0
            defaultsVersion = from
            // "server" is the base block: assembly-time knobs, buoyancy/lift, and everything shared.
            tree.get("server")?.takeIf { !it.isMissingNode && !it.isNull }?.let {
                mapper.readerForUpdating(EurekaConfig.SERVER).readValue<Any>(it)
            }
            // The three ship categories, SEEDED then OVERLAID. Seeding matters exactly once, on the first
            // load after this feature lands: a file written by an older build has no category blocks at all,
            // and if they simply kept their baked defaults every hand-edit in "server" would be silently
            // dropped for anything a ship actually reads. So each category starts as a copy of the "server"
            // block as just loaded, takes its own handling deltas on top, and only then reads its own key
            // from the file. writeConfig() emits all three in full, so from the second load onward the
            // file's own block governs completely and the seed is inert. Idempotent either way.
            seedCategory(EurekaConfig.BOAT, tree.get("serverBoat"), EurekaConfig::boatDefaults)
            seedCategory(EurekaConfig.AIRSHIP, tree.get("serverAirship"), EurekaConfig::airshipDefaults)
            seedCategory(EurekaConfig.SUBMARINE, tree.get("serverSubmarine"), EurekaConfig::submarineDefaults)
            tree.get("client")?.takeIf { !it.isMissingNode && !it.isNull }?.let {
                mapper.readerForUpdating(EurekaConfig.CLIENT).readValue<Any>(it)
            }
            // Updated IN PLACE like every block above it, which matters more here than elsewhere:
            // PathMessages.Topic holds a lambda per constant reading these fields, so a block that was
            // replaced rather than updated would leave every one of those lambdas pointing at the
            // pre-load object for the rest of the session.
            tree.get("clientMessages")?.takeIf { !it.isMissingNode && !it.isNull }?.let {
                mapper.readerForUpdating(EurekaConfig.MESSAGES).readValue<Any>(it)
            }
            // Last, so every block is in: each change of defaults newer than the stamp moves its settings to
            // today's defaults, unless one of them was edited.
            upgradeOldDefaults(from)
            correctOutOfRange()
            defaultsVersion = maxOf(from, newestDefaults)
            fileUnread = false
            LOGGER.info("Loaded Eureka config from {}", CONFIG_FILE.toAbsolutePath())

            // Re-write so newly-added fields flow into the file and obsolete fields drop out.
            // Safe to do here because we only reach this point if the file parsed cleanly.
            writeConfig()
        } catch (e: Exception) {
            if (fileUnread) {
                LOGGER.warn(
                    "Failed to load Eureka config at {} ({}); using defaults for what did not load. The file is " +
                        "left as it is for you to fix, and nothing is saved to it until it loads.",
                    CONFIG_FILE.toAbsolutePath(), e.message, e
                )
            } else {
                LOGGER.warn("Failed to write Eureka config at {} ({})", CONFIG_FILE.toAbsolutePath(), e.message, e)
            }
        }
    }

    /**
     * Settings whose readers already cope with a bad value, corrected in the file too so it says what the game
     * does. Runs before the write-back below, which is what saves the correction.
     */
    private fun correctOutOfRange() {
        // -1 is "never runs out"; there is no meaning below it, so anything lower is read, and written, as -1.
        if (EurekaConfig.SERVER.shipBottleReturnSeconds < -1) {
            LOGGER.info(
                "shipBottleReturnSeconds was {}; corrected to -1 (never runs out)",
                EurekaConfig.SERVER.shipBottleReturnSeconds
            )
            EurekaConfig.SERVER.shipBottleReturnSeconds = -1
        }
    }

    // Persist the live singletons now (e.g. after a client toggles a CLIENT option in a GUI). Safe to call
    // any time; swallows IO errors so a failed save never breaks the UI action that triggered it. After a
    // load that failed it writes nothing (see fileUnread), so the change lasts only until a restart.
    @JvmStatic
    fun save() {
        if (fileUnread) {
            LOGGER.warn(
                "Not saving Eureka config at {}: it failed to load at startup, and saving now would replace the " +
                    "settings in it with defaults. The change applies until a restart; fix the file and restart " +
                    "so changes save again.",
                CONFIG_FILE.toAbsolutePath()
            )
            return
        }
        try {
            writeConfig()
        } catch (e: Exception) {
            LOGGER.warn("Failed to save Eureka config at {} ({})", CONFIG_FILE.toAbsolutePath(), e.message, e)
        }
    }

    /**
     * (S24) [file] read whole, strictly (strictMapper), and checked to be one JSON object; shared with the loot
     * file's loader (EurekaLootLoader). Valid JSON that is not one object (the whole file wrapped in [ ], a bare
     * value) has nothing to read, so it would load as defaults and be written over: it fails here instead. An empty
     * file reads as MissingNode, which the caller loads as defaults: nothing to lose.
     */
    internal fun readObjectTree(file: Path): JsonNode {
        val tree = mapper.readTree(file.toFile())
        require(tree.isObject || tree.isMissingNode) {
            "it is a JSON ${tree.nodeType.name.lowercase()}, not an object"
        }
        return tree
    }

    /**
     * Bring one ship-category preset up to date: copy the freshly-loaded [EurekaConfig.SERVER] over it,
     * apply that category's handling [deltas], then overlay whatever the config file holds for it.
     *
     * The copy goes through the mapper rather than a hand-written field-by-field clone so it can never fall
     * behind the handling field set -- adding a config key needs no change here. It stays correct now that a
     * preset is a [EurekaConfig.ShipHandling] rather than a full [EurekaConfig.Server]: the serialized SERVER
     * carries both halves, and the reader simply drops the global half it has nowhere to put (the mapper has
     * FAIL_ON_UNKNOWN_PROPERTIES disabled). That is also what quietly cleans up an OLD config file, whose
     * category blocks are full of global keys this build no longer wants there.
     */
    private fun seedCategory(
        preset: EurekaConfig.ShipHandling,
        node: JsonNode?,
        deltas: (EurekaConfig.ShipHandling) -> Unit
    ) {
        mapper.readerForUpdating(preset).readValue<Any>(mapper.valueToTree<JsonNode>(EurekaConfig.SERVER))
        deltas(preset)
        node?.takeIf { !it.isMissingNode && !it.isNull }?.let {
            mapper.readerForUpdating(preset).readValue<Any>(it)
        }
    }

    private fun writeConfig() {
        CONFIG_FILE.parent?.let { Files.createDirectories(it) }
        val wrapper = linkedMapOf(
            DEFAULTS_VERSION to defaultsVersion,
            "client" to EurekaConfig.CLIENT,
            "clientMessages" to EurekaConfig.MESSAGES,
            "server" to EurekaConfig.SERVER,
            "serverBoat" to EurekaConfig.BOAT,
            "serverAirship" to EurekaConfig.AIRSHIP,
            "serverSubmarine" to EurekaConfig.SUBMARINE
        )
        mapper.writeValue(CONFIG_FILE.toFile(), wrapper)
    }

    /**
     * Move each setting still on a default that a later version changed to today's default, for every change
     * newer than the file's stamp [from]. A change's settings move together, and only if every one of them is
     * still on its old default or already on the new one: one edited value makes the group somebody's tuning,
     * and the whole group stays as they left it.
     *
     * The stamp is what tells an untouched old default from one somebody chose. Without it, a value set back to
     * the old default after the upgrade would be moved again on every launch; with it, each change is looked at
     * once per file, and whatever is set afterwards stays -- unless a build from before the stamp rewrites the
     * file in between, which drops the stamp, so the next load looks at every change again.
     */
    private fun upgradeOldDefaults(from: Int) {
        val moved = mutableListOf<String>()
        for (change in changedDefaults) {
            if (change.version <= from || !change.settings.all { it.untouched() }) continue
            change.settings.mapNotNullTo(moved) { it.upgrade() }
        }
        if (moved.isNotEmpty()) {
            LOGGER.info(
                "Moved {} in {} from an old default to the current one. Settings you edited were left alone.",
                moved.joinToString(", "), CONFIG_FILE.fileName
            )
        }
    }

    /**
     * Every change of defaults since files were first stamped, oldest first, each under its own number.
     *
     * Without this a new default only reached a fresh install: an existing file is read and written back, never
     * replaced, so it kept the old value for good -- the gap the recipe and loot files already close for
     * themselves (RecipeOverrides.retiredDefaults, EurekaLootConfig.retireOldDefaults). Whenever a default in
     * [EurekaConfig] changes, add its old value here under the next number, or nobody upgrading ever sees it.
     *
     * A number means the same change in all three trees (1.21.11, 1.21.1, 1.20.1) and is never reused: the
     * stamp does not say which build wrote it, and a server moving to another Minecraft version keeps its file.
     * So a change made in only some trees still takes its number in the others as an empty DefaultsChange(n),
     * and a change whose setting is later deleted stays in the list, emptied.
     *
     * A handling setting (one of ShipHandling's) is read by ships off the three presets, not off "server", so
     * its change goes through boat()/airship()/submarine() for each preset it changed in, and through server()
     * too when the base default changed, since "server" seeds a preset missing from the file. Give each copy
     * its own DefaultsChange under the same number, so a preset somebody tuned does not hold back the others.
     */
    private val changedDefaults: List<DefaultsChange> by lazy {
        listOf(
            // 0.1.3 raised the floater pair here from 50k / 1.0 to 125k / 2.0; 12-08 put it back (change 5). Emptied
            // rather than removed, as numbers are never reused: a file it never reached simply stays on 50k / 1.0.
            DefaultsChange(1),
            // 0.1.3 (N27, backlog A4): a pirate's broken wheel always opens the conquest hold, the hold lasts
            // 30 s, and a wreck breaks up 30 s after touching down. Three changes, so one edited holds back none.
            DefaultsChange(2, server(EurekaConfig.Server::pirateConquestFreezeMinutes, old = 0.25)),
            // The hold shipped at 1.0 before 0.25 (08-20 to 08-30, v0.1.0-prealpha included), and nothing moved
            // files before stamps, so the same change also reaches a file still on that first default.
            DefaultsChange(2, server(EurekaConfig.Server::pirateConquestFreezeMinutes, old = 1.0)),
            DefaultsChange(3, server(EurekaConfig.Server::wreckPirateHoldNeedsPlayer, old = true)),
            DefaultsChange(4, server(EurekaConfig.Server::wreckGroundTimerSeconds, old = 15.0)),
            // 12-08: the floater pair back from 125k / 2.0 to 50k / 1.0, now that the floater boost carries the big
            // hulls. A file change 1 moved, or one set to that pair by hand, comes back too. The two numbers are one
            // curve, so they move together, and a file with either one edited keeps both.
            DefaultsChange(
                5,
                server(EurekaConfig.Server::floaterBuoyantFactorPerKg, old = 125_000.0),
                server(EurekaConfig.Server::maxFloaterBuoyantFactor, old = 2.0)
            ),
            // 12-08 (D07, B5): the climb and descent are now delivered in full, where the old controller halved them,
            // so the airship's descent rate goes from 15 to 7.5 to keep her descent at the 7.5 m/s it was. Only the
            // airship preset changed (boat, submarine and server keep 10, 6 and 10).
            DefaultsChange(6, airship(EurekaConfig.ShipHandling::baseImpulseDescendRate, old = 15.0)),
            // 12-09: 1.21.1's submarine preset caught up with this one (engine ceiling 40, engine power 60k), which
            // is change 7 there. Nothing moved here, and the number is held, as numbers are shared and never reused.
            DefaultsChange(7),
            // 12-10 (N42): the floater boost's step from 0.05 to 0.01 of her floaters' lift. A server global, read off
            // "server" alone, so one entry.
            DefaultsChange(8, server(EurekaConfig.Server::floaterBoostPerStep, old = 0.05)),
            // 12-13: every held-input release goes from 3 s to 4 s (the cruise cancels here, the follow takeover is
            // new at 4 s), and a follow may drift 200 blocks from her station before it breaks, not 160. Separate
            // entries, so a file with one of them edited still moves the others.
            DefaultsChange(9, server(EurekaConfig.Server::turnCancelHold, old = 3.0)),
            DefaultsChange(9, server(EurekaConfig.Server::horizontalCancelHold, old = 3.0)),
            DefaultsChange(9, server(EurekaConfig.Server::verticalCancelHold, old = 3.0)),
            DefaultsChange(9, server(EurekaConfig.Server::followBreakRange, old = 160.0)),
            // 12-13, later: the follow ranges cut back to 180 sideways, 100 below and 160 above the leader. Files that took
            // the first numbers (200, 120, 280) from a test build move too.
            DefaultsChange(10, server(EurekaConfig.Server::followBreakRange, old = 200.0)),
            DefaultsChange(10, server(EurekaConfig.Server::followBreakDepth, old = 120.0)),
            DefaultsChange(10, server(EurekaConfig.Server::followBreakHeight, old = 280.0)),
            // 0.1.4 (12-14): the Auto-Shipwright's waterline from 30% to 50% of her side, calibrated on the hand-tuned
            // pirate hulls. Real here too (1.21.11 has the new floater maths); 1.20.1 keeps its hand-tuned floaters and
            // takes this number as an empty DefaultsChange(11). Kept real because a server can carry its config file
            // between Minecraft versions.
            DefaultsChange(11, server(EurekaConfig.Server::assemblerFloaterDraftShare, old = 0.3)),
            // 0.1.4 (12-16): a ship whose last helm goes holds for 5 s, not 15, counted down above the hotbar, before she
            // sinks or falls -- every vessel, a pirate whose wheel breaks while her crew lives included. A server global,
            // read off "server" alone, so one entry. The same change 12 as 1.21.1's.
            DefaultsChange(12, server(EurekaConfig.Server::helmlessGraceSeconds, old = 15.0)),
            // 0.1.5 (12-22): fire spreads for half as long after an Incendiary round. Only test builds ever wrote the old
            // numbers. The same change 13 in all three trees.
            DefaultsChange(13, server(EurekaConfig.Server::cannonEnchantIncendiarySpreadSeconds, old = "20,40,60")),
            // 0.1.5 (12-22, later): Homing at full strength, so it always hits. The same change 14 in all three trees.
            DefaultsChange(14, server(EurekaConfig.Server::cannonEnchantHomingStrength, old = 60))
        )
    }

    private val newestDefaults: Int by lazy { changedDefaults.maxOfOrNull { it.version } ?: 0 }

    // Today's defaults for each block, built the way EurekaConfig builds the live ones: a preset's is the base
    // handling with that preset's own deltas on top, so a bare ShipHandling() is none of them.
    private val serverDefaults by lazy { EurekaConfig.Server() }
    private val boatPresetDefaults by lazy { EurekaConfig.ShipHandling().also(EurekaConfig::boatDefaults) }
    private val airshipPresetDefaults by lazy { EurekaConfig.ShipHandling().also(EurekaConfig::airshipDefaults) }
    private val submarinePresetDefaults by lazy { EurekaConfig.ShipHandling().also(EurekaConfig::submarineDefaults) }

    private fun <V> server(setting: KMutableProperty1<EurekaConfig.Server, V>, old: V) =
        OldDefault(EurekaConfig.SERVER, serverDefaults, setting, old)

    private fun <V> boat(setting: KMutableProperty1<EurekaConfig.ShipHandling, V>, old: V) =
        OldDefault(EurekaConfig.BOAT, boatPresetDefaults, setting, old)

    private fun <V> airship(setting: KMutableProperty1<EurekaConfig.ShipHandling, V>, old: V) =
        OldDefault(EurekaConfig.AIRSHIP, airshipPresetDefaults, setting, old)

    private fun <V> submarine(setting: KMutableProperty1<EurekaConfig.ShipHandling, V>, old: V) =
        OldDefault(EurekaConfig.SUBMARINE, submarinePresetDefaults, setting, old)

    /** Settings whose defaults changed together, in the change numbered [version]. */
    private class DefaultsChange(val version: Int, vararg val settings: OldDefault<*, *>)

    /** [setting] on [live] had [old] as its default; today's is the same setting on [defaults]. */
    private class OldDefault<T, V>(
        private val live: T,
        private val defaults: T,
        private val setting: KMutableProperty1<T, V>,
        private val old: V
    ) {
        private val newDefault: V get() = setting.get(defaults)

        // Still on the old default, or already on the new one (which is also how a file from before the setting
        // existed reads: the key is missing, so the default stands).
        fun untouched(): Boolean = setting.get(live).let { it == old || it == newDefault }

        // Moves it to today's default; returns a line for the log if it was not there already.
        fun upgrade(): String? {
            val was = setting.get(live)
            if (was == newDefault) return null
            setting.set(live, newDefault)
            return "${setting.name} $was -> $newDefault"
        }
    }
}
