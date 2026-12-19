package at.hannibal2.skyhanni.config

import at.hannibal2.skyhanni.api.event.SkyHanniEvent
import at.hannibal2.skyhanni.skyhannimodule.PrimaryFunction
import at.hannibal2.skyhanni.test.command.ErrorManager
import at.hannibal2.skyhanni.utils.SkyHanniLogger
import at.hannibal2.skyhanni.utils.json.asIntOrNull
import at.hannibal2.skyhanni.utils.json.shDeepCopy
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

object ConfigUpdaterMigrator {
    val logger = SkyHanniLogger("ConfigMigration")
    const val CONFIG_VERSION = 151
    private const val VERSION_KEY = "lastVersion"
    private const val WILDCARD = "*"
    private const val ALIAS_PREFIX = "#"

    fun JsonElement.at(chain: List<String>, init: Boolean): JsonElement? {
        if (chain.isEmpty()) return this
        if (this !is JsonObject) return null
        var obj = this[chain.first()]
        if (obj == null && init) {
            obj = JsonObject()
            this.add(chain.first(), obj)
        }
        return obj?.at(chain.drop(1), init)
    }

    private class Match(val chain: List<String>, val captures: List<String>, val element: JsonElement)

    private fun JsonElement.resolve(
        segments: List<String>,
        chain: List<String> = emptyList(),
        captures: List<String> = emptyList(),
    ): List<Match> {
        val segment = segments.firstOrNull() ?: return listOf(Match(chain, captures, this))
        if (this !is JsonObject) return emptyList()
        val rest = segments.drop(1)
        if (segment != WILDCARD) return this[segment]?.resolve(rest, chain + segment, captures).orEmpty()
        return entrySet().toList().flatMap { (key, value) -> value.resolve(rest, chain + key, captures + key) }
    }

    private fun List<String>.fill(captures: List<String>): List<String> {
        val remaining = captures.iterator()
        return map { if (it == WILDCARD) remaining.next() else it }
    }

    private fun List<String>.wildcards() = count { it == WILDCARD }

    private fun JsonObject.removeAt(chain: List<String>) {
        (at(chain.dropLast(1), init = false) as? JsonObject)?.remove(chain.last())
    }

    private fun fail(message: String) {
        logger.log(message)
        ErrorManager.crashInDevEnv(message)
    }

    /** A dotted path in one config file. A star segment matches every key, a leading hash segment is an alias. */
    class ConfigPath(val file: ConfigFileType, val path: String) {
        val segments: List<String>? by lazy {
            val raw = path.split(".")
            val alias = raw.first().takeIf { it.startsWith(ALIAS_PREFIX) } ?: return@lazy raw
            file.pathAliases[alias]?.split(".")?.plus(raw.drop(1))
        }

        override fun toString() = "${file.fileName}:$path"
    }

    /** One config file during a version step. Reads and removals hit old, writes land in new and merge after. */
    class MigrationTree(val old: JsonObject) {
        val new = JsonObject()
        var modified = false
    }

    /** Posted once per config version step for all config files. String paths address the main config file. */
    @PrimaryFunction("onConfigFix")
    class ConfigFixEvent(
        val oldVersion: Int,
        private val trees: Map<ConfigFileType, MigrationTree>,
    ) : SkyHanniEvent() {

        var movesPerformed = 0
            private set

        fun transform(since: Int, path: String, transform: (JsonElement) -> JsonElement = { it }) =
            move(since, path, path, transform)

        fun transform(since: Int, path: ConfigPath, transform: (JsonElement) -> JsonElement = { it }) =
            move(since, path, path, transform)

        fun add(since: Int, path: String, value: () -> JsonElement) =
            add(since, ConfigFileType.FEATURES[path], value)

        fun add(since: Int, path: ConfigPath, value: () -> JsonElement) {
            if (!isDue(since, "add to $path")) return
            val tree = treeOf(path) ?: return
            val segments = segmentsOf(path) ?: return
            val anchor = segments.lastIndexOf(WILDCARD) + 1
            val parents = tree.old.resolve(segments.take(anchor))
            if (parents.isEmpty()) {
                logger.log("Skipping add to $path (nothing matches)")
                return
            }
            for (parent in parents) {
                val target = parent.chain + segments.drop(anchor)
                val holder = tree.new.at(target.dropLast(1), init = true)
                if (holder !is JsonObject) {
                    logger.log("Skipping add to ${path.file.describe(target)}, since another element already inhabits that path")
                    continue
                }
                holder.add(target.last(), value())
                tree.modified = true
                logger.log("Added element to ${path.file.describe(target)}")
            }
        }

        fun move(since: Int, fromPath: String, toPath: String, transform: (JsonElement) -> JsonElement = { it }) =
            move(since, ConfigFileType.FEATURES[fromPath], ConfigFileType.FEATURES[toPath], transform)

        fun move(since: Int, from: ConfigPath, to: ConfigPath, transform: (JsonElement) -> JsonElement = { it }) {
            checkPrefix(from, to)
            if (isDue(since, "move from $from to $to")) relocate(from, to, removeSource = true, transform)
        }

        fun copy(since: Int, from: ConfigPath, to: ConfigPath, transform: (JsonElement) -> JsonElement = { it }) {
            checkPrefix(from, to)
            if (isDue(since, "copy from $from to $to")) relocate(from, to, removeSource = false, transform)
        }

        fun remove(since: Int, oldPath: String, onRemove: (JsonElement) -> Unit = {}) =
            remove(since, ConfigFileType.FEATURES[oldPath], onRemove)

        fun remove(since: Int, path: ConfigPath, onRemove: (JsonElement) -> Unit = {}) {
            if (!isDue(since, "removal of $path")) return
            val tree = treeOf(path) ?: return
            val segments = segmentsOf(path) ?: return
            val matches = tree.old.resolve(segments)
            if (matches.isEmpty()) {
                logger.log("Skipping removal of $path ($path not present)")
                return
            }
            for (match in matches) {
                tree.old.removeAt(match.chain)
                tree.modified = true
                logger.log("Removed element at ${path.file.describe(match.chain)}")
                onRemove(match.element)
            }
        }

        fun rewrite(since: Int, block: (Map<ConfigFileType, JsonObject>) -> Unit) {
            if (!isDue(since, "rewrite")) return
            block(trees.mapValues { it.value.old })
            trees.values.forEach { it.modified = true }
            logger.log("Rewrote config trees")
        }

        private fun relocate(from: ConfigPath, to: ConfigPath, removeSource: Boolean, transform: (JsonElement) -> JsonElement) {
            val source = treeOf(from) ?: return
            val target = treeOf(to) ?: return
            val fromSegments = segmentsOf(from) ?: return
            val toSegments = segmentsOf(to) ?: return
            if (fromSegments.wildcards() != toSegments.wildcards()) {
                fail("Wildcard count differs between $from and $to")
                return
            }
            val matches = source.old.resolve(fromSegments)
            if (matches.isEmpty()) {
                logger.log("Skipping relocation from $from to $to ($from not present)")
                return
            }
            for (match in matches) {
                val destination = toSegments.fill(match.captures)
                val origin = from.file.describe(match.chain)
                val holder = target.new.at(destination.dropLast(1), init = true)
                if (holder !is JsonObject) {
                    logger.log(
                        "Catastrophic: element at $origin could not be relocated to ${to.file.describe(destination)}, " +
                            "since another element already inhabits that path",
                    )
                    continue
                }
                movesPerformed++
                holder.add(destination.last(), transform(match.element.shDeepCopy()))
                target.modified = true
                logger.log("Relocated element from $origin to ${to.file.describe(destination)}")
                if (!removeSource) continue
                source.old.removeAt(match.chain)
                source.modified = true
            }
        }

        private fun isDue(since: Int, action: String): Boolean {
            if (since <= oldVersion) {
                logger.log("Skipping $action ($since <= $oldVersion)")
                return false
            }
            if (since > CONFIG_VERSION) {
                fail("Illegal new version $since > $CONFIG_VERSION")
                return false
            }
            if (since > oldVersion + 1) {
                logger.log("Skipping $action (will be done in another pass)")
                return false
            }
            return true
        }

        private fun checkPrefix(vararg paths: ConfigPath) {
            if (paths.any { it.file == ConfigFileType.FEATURES && it.path.startsWith("feature") }) {
                ErrorManager.crashInDevEnv("Migration path should not start with 'features.'!")
            }
        }

        private fun treeOf(path: ConfigPath): MigrationTree? = trees[path.file].also {
            if (it == null) logger.log("Skipping $path (file is not part of this migration)")
        }

        private fun segmentsOf(path: ConfigPath): List<String>? = path.segments.also {
            if (it == null) logger.log("Could not resolve dynamic prefix $path")
        }

        private fun ConfigFileType.describe(chain: List<String>) = "$fileName:${chain.joinToString(".")}"
    }

    private fun merge(originalObject: JsonObject, overrideObject: JsonObject): Int {
        var count = 0
        for ([key, newElement] in overrideObject.entrySet()) {
            val element = originalObject[key]
            if (element is JsonObject && newElement is JsonObject) {
                count += merge(element, newElement)
            } else {
                if (element != null) {
                    logger.log("Encountered destructive merge. Erasing $element in favour of $newElement.")
                    count++
                }
                originalObject.add(key, newElement)
            }
        }
        return count
    }

    fun fixConfig(files: Map<ConfigFileType, JsonObject>): Set<ConfigFileType> {
        val config = files[ConfigFileType.FEATURES] ?: return emptySet()
        val lastVersion = (config[VERSION_KEY] as? JsonPrimitive)?.asIntOrNull ?: -1
        if (lastVersion > CONFIG_VERSION) {
            logger.log("Attempted to downgrade config version")
            config.add(VERSION_KEY, JsonPrimitive(CONFIG_VERSION))
            return emptySet()
        }
        val changed = mutableSetOf<ConfigFileType>()
        for (version in lastVersion until CONFIG_VERSION) {
            logger.log("Starting config transformation from $version to ${version + 1}")
            val trees = files.mapValues { MigrationTree(it.value) }
            val migration = ConfigFixEvent(version, trees).also { it.post() }
            config.add(VERSION_KEY, JsonPrimitive(version + 1))
            changed += ConfigFileType.FEATURES
            val mergesPerformed = trees.filterValues { it.modified }.entries.sumOf { [file, tree] ->
                logger.log("Transformations scheduled for ${file.fileName}: ${tree.new}")
                changed += file
                merge(tree.old, tree.new)
            }
            logger.log("Migration done with $mergesPerformed merges and ${migration.movesPerformed} moves performed")
        }
        return changed
    }
}
