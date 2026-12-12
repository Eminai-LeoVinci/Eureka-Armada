package org.valkyrienskies.eureka

import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.cfg.CoercionAction
import com.fasterxml.jackson.databind.cfg.CoercionInputShape
import com.fasterxml.jackson.databind.type.LogicalType
import com.mojang.logging.LogUtils
import java.nio.file.Files
import java.nio.file.Path

/**
 * Reads `config/vs_eureka_armada_loottable.json` into [EurekaLootConfig.LOOT] at mod init --
 * [EurekaConfigLoader]'s three-branch behaviour, verbatim, for the loot file:
 *
 * - File missing: write the defaults.
 * - File present and parses: merge onto the live singleton, then RE-WRITE so newly-added fields
 *   materialize and obsolete ones drop out.
 * - File malformed: warn and run on defaults for what did not load, but never overwrite the user's broken
 *   file, not even from [save] later in the session (S24). It is read as strictly as the main config (S22):
 *   a stray '}', more after the closing brace, a key given twice, a file that is not one JSON object, or a
 *   null or "" where a number or true/false goes (in a map or list too) fails the load.
 *
 * Its own file rather than a block in the main config because the tables are BIG -- four lists a
 * hundred entries long would bury the seventy tuning knobs a server owner actually visits -- and
 * because loot is the one region a modpack curates independently of ship handling.
 */
object EurekaLootLoader {
    private val LOGGER = LogUtils.getLogger()
    private val CONFIG_FILE: Path = Path.of("config", "vs_eureka_armada_loottable.json")

    // (S24) Set while the file that is there has not been read in full, as EurekaConfigLoader's fileUnread (S22): a
    // load that throws part way leaves it set, so save() writes nothing for the rest of the session -- the live
    // tables are then defaults, or only partly the file's. Cleared before the write-back, so a file that loaded but
    // could not be rewritten can still be saved.
    private var fileUnread = false

    // (S24) The main config's strict mapper (EurekaConfigLoader.strictMapper: unknown keys tolerated, typos fail the
    // load), plus what only this file needs: its numbers and true/false also sit in maps and lists (a container's
    // tables, a cannonball's weights, a table's entries), where a null, or a "" for a number or true/false, used to
    // load as a null the loot roll then trips on. Both fail the load now.
    private val mapper: ObjectMapper = EurekaConfigLoader.strictMapper().apply {
        setDefaultSetterInfo(JsonSetter.Value.forContentNulls(Nulls.FAIL))
        for (type in listOf(LogicalType.Boolean, LogicalType.Integer, LogicalType.Float)) {
            coercionConfigFor(type).setCoercion(CoercionInputShape.EmptyString, CoercionAction.Fail)
        }
    }

    @JvmStatic
    fun loadOrCreate() {
        try {
            if (!Files.exists(CONFIG_FILE)) {
                writeConfig()
                LOGGER.info("Created default Eureka loot table config at {}", CONFIG_FILE.toAbsolutePath())
                return
            }
            fileUnread = true
            // (S24) Read whole and checked first (EurekaConfigLoader.readObjectTree), so a typo fails the load instead
            // of being read as something else and written back. An empty file has nothing to read: defaults.
            val tree = EurekaConfigLoader.readObjectTree(CONFIG_FILE)
            if (!tree.isMissingNode) mapper.readerForUpdating(EurekaLootConfig.LOOT).readValue<Any>(tree)
            EurekaLootConfig.retireOldDefaults()
            fileUnread = false
            LOGGER.info("Loaded Eureka loot table config from {}", CONFIG_FILE.toAbsolutePath())
            writeConfig()
        } catch (e: Exception) {
            // (S24) A file that loaded but could not be written back (read-only, say) is not a failed load.
            if (fileUnread) {
                LOGGER.warn(
                    "Failed to load Eureka loot table config at {} ({}); using built-in defaults for what did not " +
                        "load. The file is left as it is for you to fix, and nothing is saved to it until it loads.",
                    CONFIG_FILE.toAbsolutePath(), e.message, e
                )
            } else {
                LOGGER.warn(
                    "Failed to write Eureka loot table config at {} ({})",
                    CONFIG_FILE.toAbsolutePath(), e.message, e
                )
            }
        }
    }

    // (S24) After a load that failed it writes nothing (see fileUnread), so a change lasts only until a restart.
    @JvmStatic
    fun save() {
        if (fileUnread) {
            LOGGER.warn(
                "Not saving Eureka loot table config at {}: it failed to load at startup, and saving now would " +
                    "replace the tables in it with defaults. Fix the file and restart so changes save again.",
                CONFIG_FILE.toAbsolutePath()
            )
            return
        }
        try {
            writeConfig()
        } catch (e: Exception) {
            LOGGER.warn(
                "Failed to save Eureka loot table config at {} ({})",
                CONFIG_FILE.toAbsolutePath(), e.message, e
            )
        }
    }

    private fun writeConfig() {
        CONFIG_FILE.parent?.let { Files.createDirectories(it) }
        mapper.writeValue(CONFIG_FILE.toFile(), EurekaLootConfig.LOOT)
    }
}
