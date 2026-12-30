package dev.zordyx.agent

import com.google.gson.GsonBuilder
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/** User-editable placeholder configuration stored as config.json. */
data class Config(
    var keybind: String = "Right Alt",
    var sectionName: String = "Placeholder",
    var moduleName: String = "Placeholder",
    var placeholderToggle: Boolean = true,
    var placeholderSlider: Int = 50,
    var placeholderMode: String = "Placeholder",
    var overlayX: Int? = null,
    var overlayY: Int? = null
)

object ConfigStore {
    fun load(path: Path): Config {
        val config = Config()
        if (!Files.exists(path)) {
            save(path, config)
            return config
        }
        return try {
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
            str("sectionName")?.let { config.sectionName = it }
            str("moduleName")?.let { config.moduleName = it }
            bool("placeholderToggle")?.let { config.placeholderToggle = it }
            int("placeholderSlider")?.let { config.placeholderSlider = it.coerceIn(0, 100) }
            str("placeholderMode")?.let { config.placeholderMode = it }
            int("overlayX")?.let { config.overlayX = it }
            int("overlayY")?.let { config.overlayY = it }
            config
        } catch (_: Throwable) {
            config
        }
    }

    fun save(path: Path, config: Config) {
        try {
            val root = JsonObject()
            root.addProperty("keybind", config.keybind)
            root.addProperty("sectionName", config.sectionName)
            root.addProperty("moduleName", config.moduleName)
            root.addProperty("placeholderToggle", config.placeholderToggle)
            root.addProperty("placeholderSlider", config.placeholderSlider)
            root.addProperty("placeholderMode", config.placeholderMode)
            val overlayX = config.overlayX
            val overlayY = config.overlayY
            if (overlayX != null) root.addProperty("overlayX", overlayX) else root.add("overlayX", JsonNull.INSTANCE)
            if (overlayY != null) root.addProperty("overlayY", overlayY) else root.add("overlayY", JsonNull.INSTANCE)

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
            PlaceholderAgent.log("Config save failed: ${error.message}")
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
