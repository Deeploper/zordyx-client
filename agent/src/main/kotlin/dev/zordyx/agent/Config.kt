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
    val enabled: LinkedHashSet<String> = LinkedHashSet()
) {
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
        val username = str("username").ifBlank { "Player" }
        return Session(
            username = username,
            uid = str("uid").ifBlank { username },
            minecraftVersion = str("minecraftVersion").ifBlank { "1.21.11" },
            loader = str("loader").ifBlank { "Fabric" },
            skinPath = optionalPath("skinPath"),
            configPath = Paths.get(str("configPath")),
            logPath = optionalPath("logPath"),
            attachMarkerPath = optionalPath("attachMarkerPath"),
            detachRequestPath = optionalPath("detachRequestPath")
        )
    }
}
