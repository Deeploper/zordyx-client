package dev.zordyx.agent

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.math.roundToInt

/**
 * User configuration stored as config.json: the overlay keybind, the last
 * selected section/module, every module setting value and the window position.
 */
data class Config(
    var keybind: String = "Right Alt",
    var section: String = "combat",
    var module: String = "aimassist",
    val values: LinkedHashMap<String, String> = LinkedHashMap(),
    var overlayX: Int? = null,
    var overlayY: Int? = null,
    /** Modules switched on with right click, keyed by "sectionId.moduleId". */
    val enabled: LinkedHashSet<String> = LinkedHashSet(),
    /** Names added on the Friends page (shown as a local friends list). */
    val friends: LinkedHashSet<String> = LinkedHashSet()
) {
    /** Replaces every value with [other] (used by "Load Config"). */
    fun loadFrom(other: Config) {
        keybind = other.keybind
        section = other.section
        module = other.module
        values.clear()
        values.putAll(other.values)
        overlayX = other.overlayX
        overlayY = other.overlayY
        enabled.clear()
        enabled.addAll(other.enabled)
        friends.clear()
        friends.addAll(other.friends)
    }

    /** Restores the built-in defaults (used by "Reset Config"). */
    fun resetToDefaults() {
        keybind = "Right Alt"
        section = "combat"
        module = "aimassist"
        values.clear()
        overlayX = null
        overlayY = null
        enabled.clear()
        friends.clear()
    }

    private fun key(module: Module, setting: Setting): String =
        "${module.sectionId}.${module.id}.${setting.id}"

    private fun moduleKey(module: Module): String =
        "${module.sectionId}.${module.id}"

    fun isEnabled(module: Module): Boolean = moduleKey(module) in enabled

    fun setEnabled(module: Module, value: Boolean) {
        val key = moduleKey(module)
        if (value) enabled.add(key) else enabled.remove(key)
    }

    fun toggleEnabled(module: Module): Boolean {
        val value = !isEnabled(module)
        setEnabled(module, value)
        return value
    }

    fun bool(module: Module, setting: Setting.Toggle): Boolean =
        values[key(module, setting)]?.toBooleanStrictOrNull() ?: setting.defaultOn

    fun setBool(module: Module, setting: Setting.Toggle, value: Boolean) {
        values[key(module, setting)] = value.toString()
    }

    fun number(module: Module, setting: Setting.Slider): Float =
        (values[key(module, setting)]?.toFloatOrNull() ?: setting.default)
            .coerceIn(setting.min, setting.max)

    fun setNumber(module: Module, setting: Setting.Slider, value: Float) {
        val clamped = value.coerceIn(setting.min, setting.max)
        val snapped = setting.min + ((clamped - setting.min) / setting.step).roundToInt() * setting.step
        val text = String.format(Locale.US, "%.3f", snapped).trimEnd('0').trimEnd('.')
        values[key(module, setting)] = text.ifEmpty { "0" }
    }

    fun optionIndex(module: Module, setting: Setting.Dropdown): Int {
        val stored = values[key(module, setting)] ?: return setting.defaultIndex.coerceIn(setting.options.indices)
        val index = setting.options.indexOf(stored)
        return if (index >= 0) index else setting.defaultIndex.coerceIn(setting.options.indices)
    }

    fun setOptionIndex(module: Module, setting: Setting.Dropdown, index: Int) {
        values[key(module, setting)] = setting.options[index.coerceIn(setting.options.indices)]
    }

    fun swatchIndex(module: Module, setting: Setting.Swatch): Int =
        (values[key(module, setting)]?.toFloatOrNull()?.toInt() ?: 0)
            .coerceIn(ModuleCatalog.swatches.indices)

    fun setSwatchIndex(module: Module, setting: Setting.Swatch, index: Int) {
        values[key(module, setting)] = index.coerceIn(ModuleCatalog.swatches.indices).toString()
    }
}

object ConfigStore {
    fun load(path: Path): Config {
        val config = Config()
        if (!Files.exists(path)) {
            normalize(config)
            save(path, config)
            return config
        }
        try {
            val root = JsonParser.parseString(Files.readString(path)).asJsonObject

            fun str(name: String): String? {
                val element = root.get(name) ?: return null
                return if (element.isJsonPrimitive && element.asJsonPrimitive.isString) element.asString else null
            }

            fun bool(name: String): Boolean? {
                val element = root.get(name) ?: return null
                return if (element.isJsonPrimitive && element.asJsonPrimitive.isBoolean) element.asBoolean else null
            }

            fun int(name: String): Int? {
                val element = root.get(name) ?: return null
                return if (element.isJsonPrimitive && element.asJsonPrimitive.isNumber) element.asInt else null
            }

            str("keybind")?.let { config.keybind = it }
            str("section")?.let { config.section = it }
            str("module")?.let { config.module = it }
            val values = root.get("values")
            if (values != null && values.isJsonObject) {
                for ((name, element) in values.asJsonObject.entrySet()) {
                    if (element.isJsonPrimitive) {
                        config.values[name] = element.asString
                    }
                }
            }
            int("overlayX")?.let { config.overlayX = it }
            int("overlayY")?.let { config.overlayY = it }
            val enabled = root.get("enabled")
            if (enabled != null && enabled.isJsonArray) {
                for (element in enabled.asJsonArray) {
                    if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                        config.enabled.add(element.asString)
                    }
                }
            }
            val friends = root.get("friends")
            if (friends != null && friends.isJsonArray) {
                for (element in friends.asJsonArray) {
                    if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                        val name = element.asString.trim()
                        if (name.isNotEmpty()) config.friends.add(name)
                    }
                }
            }
            normalize(config)
            return config
        } catch (_: Throwable) {
            normalize(config)
            return config
        }
    }

    private fun normalize(config: Config) {
        val section = ModuleCatalog.section(config.section) ?: ModuleCatalog.sections.first()
        config.section = section.id
        val module = ModuleCatalog.module(section.id, config.module) ?: section.modules.first()
        config.module = module.id
    }

    fun save(path: Path, config: Config) {
        try {
            val root = JsonObject()
            root.addProperty("keybind", config.keybind)
            root.addProperty("section", config.section)
            root.addProperty("module", config.module)
            val overlayX = config.overlayX
            val overlayY = config.overlayY
            if (overlayX != null) root.addProperty("overlayX", overlayX) else root.add("overlayX", JsonNull.INSTANCE)
            if (overlayY != null) root.addProperty("overlayY", overlayY) else root.add("overlayY", JsonNull.INSTANCE)

            val values = JsonObject()
            for ((name, raw) in config.values) {
                when {
                    raw == "true" -> values.addProperty(name, true)
                    raw == "false" -> values.addProperty(name, false)
                    else -> {
                        val number = raw.toDoubleOrNull()
                        if (number != null) values.addProperty(name, number) else values.addProperty(name, raw)
                    }
                }
            }
            root.add("values", values)
            val enabled = JsonArray()
            for (name in config.enabled) enabled.add(name)
            root.add("enabled", enabled)
            val friends = JsonArray()
            for (name in config.friends) friends.add(name)
            root.add("friends", friends)

            path.parent?.let { Files.createDirectories(it) }
            val pretty = GsonBuilder().setPrettyPrinting().create().toJson(root) + "\n"
            val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
            Files.writeString(tmp, pretty)
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Throwable) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Throwable) {
            ZordyxAgent.log("Config save failed: ${error.message}")
        }
    }
}

/** Session details written by the Rust injector for this injection. */
data class Session(
    val username: String,
    val uid: String,
    val minecraftVersion: String,
    val loader: String,
    val skinPath: Path?,
    val configPath: Path,
    val logPath: Path?,
    val attachMarkerPath: Path?,
    val detachRequestPath: Path?
)

object SessionStore {
    fun load(path: Path): Session {
        val root = JsonParser.parseString(Files.readString(path)).asJsonObject
        fun str(name: String): String = root.get(name)?.takeIf { it.isJsonPrimitive }?.asString ?: ""
        fun optionalPath(name: String): Path? {
            val raw = str(name)
            return if (raw.isBlank()) null else Paths.get(raw)
        }
        val rawUsername = str("username").trim()
        val rawUid = str("uid").trim()
        val configPath = Paths.get(str("configPath"))

        // The Rust injector normally resolves the account, but also check the
        // launchers directly here (OneClient / official launcher) so the overlay
        // still shows the real username, account type and skin if the session
        // was written with the "Player" fallback.
        val sessionIsFallback = rawUsername.isBlank() || rawUsername.equals("Player", ignoreCase = true)
        val resolved = runCatching { AccountResolver.resolveActive() }.getOrNull()
        val account = resolved?.takeIf {
            sessionIsFallback || it.name.equals(rawUsername, ignoreCase = true)
        }
        val username = account?.name ?: rawUsername.ifBlank { "Player" }
        val uid = account?.accountType
            ?: AccountResolver.normalizeAccountType(rawUid).ifBlank { AccountResolver.CRACKED_OFFLINE }

        var skinPath = optionalPath("skinPath")
        if (account != null) {
            val target = skinPath ?: configPath.parent?.resolve("skin.png")
            if (target != null) {
                if (!account.name.equals(rawUsername, ignoreCase = true)) {
                    runCatching { Files.deleteIfExists(target) }
                }
                runCatching { AccountResolver.ensureSkin(account, target) }
                skinPath = target
            }
        }

        return Session(
            username = username,
            uid = uid,
            minecraftVersion = str("minecraftVersion").ifBlank { "1.21.11" },
            loader = str("loader").ifBlank { "Fabric" },
            skinPath = skinPath,
            configPath = configPath,
            logPath = optionalPath("logPath"),
            attachMarkerPath = optionalPath("attachMarkerPath"),
            detachRequestPath = optionalPath("detachRequestPath")
        )
    }
}
