package dev.zordyx.agent

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Base64
import javax.imageio.ImageIO

/** Active Minecraft account resolved from a launcher on this PC. */
data class ResolvedAccount(
    val name: String,
    /** Undashed profile UUID, or blank when the launcher did not expose one. */
    val uuid: String,
    /** Display label: "Premium / Online" or "Cracked / Offline". */
    val accountType: String
)

/**
 * Finds the active Minecraft account in the launchers installed on this PC and
 * downloads that account's skin. OneClient (Polyfrost) is checked first, then
 * the official Minecraft Launcher.
 */
object AccountResolver {
    const val PREMIUM_ONLINE = "Premium / Online"
    const val CRACKED_OFFLINE = "Cracked / Offline"

    /** Converts old "Online"/"Offline" session values to the friendlier labels. */
    fun normalizeAccountType(raw: String): String {
        val value = raw.trim()
        return when {
            value.isEmpty() -> ""
            value.equals("offline", ignoreCase = true) ||
                value.equals("cracked", ignoreCase = true) ||
                value.contains("offline", ignoreCase = true) ||
                value.contains("cracked", ignoreCase = true) -> CRACKED_OFFLINE
            value.equals("online", ignoreCase = true) ||
                value.equals("premium", ignoreCase = true) ||
                value.contains("online", ignoreCase = true) ||
                value.contains("premium", ignoreCase = true) -> PREMIUM_ONLINE
            else -> value
        }
    }

    /** Resolves the currently selected account from the first launcher that has one. */
    fun resolveActive(): ResolvedAccount? {
        val appData = System.getenv("APPDATA") ?: return null
        val root = Paths.get(appData)
        loadOneClient(root.resolve("Polyfrost").resolve("OneClient").resolve("auth.json"))?.let { return it }
        loadOfficial(root.resolve(".minecraft").resolve("launcher_accounts.json"))?.let { return it }
        return null
    }

    /**
     * Reads `%APPDATA%\Polyfrost\OneClient\auth.json`:
     * `{ "default_user": "<id>", "users": { "<id>": { "username", "id", "kind", "access_token", "signed_out" } } }`
     */
    fun loadOneClient(path: Path): ResolvedAccount? {
        val root = readObject(path) ?: return null
        val users = root.objectOrNull("users") ?: return null
        val defaultId = root.string("default_user")
        var fallback: ResolvedAccount? = null
        for ((key, element) in users.entrySet()) {
            if (!element.isJsonObject) continue
            val user = element.asJsonObject
            if (user.boolean("signed_out")) continue
            val name = user.string("username").trim()
            if (name.isEmpty()) continue
            val uuid = user.string("id").ifBlank { key }.replace("-", "")
            val kind = user.string("kind").trim()
            val hasToken = user.string("access_token").trim().isNotEmpty()
            val offline = kind.equals("offline", ignoreCase = true) ||
                kind.equals("legacy", ignoreCase = true) ||
                kind.equals("cracked", ignoreCase = true)
            val type = if (offline || (kind.isEmpty() && !hasToken)) CRACKED_OFFLINE else PREMIUM_ONLINE
            val account = ResolvedAccount(name, uuid, type)
            if (key == defaultId) return account
            if (fallback == null) fallback = account
        }
        return fallback
    }

    /** Reads the official launcher's `.minecraft/launcher_accounts.json`. */
    fun loadOfficial(path: Path): ResolvedAccount? {
        val root = readObject(path) ?: return null
        val accounts = root.objectOrNull("accounts") ?: return null
        val activeId = root.string("activeAccountLocalId")
        var fallback: ResolvedAccount? = null
        for ((key, element) in accounts.entrySet()) {
            if (!element.isJsonObject) continue
            val account = element.asJsonObject
            val profile = account.objectOrNull("minecraftProfile") ?: continue
            val name = profile.string("name").trim()
            if (name.isEmpty()) continue
            val uuid = profile.string("id").replace("-", "")
            val rawType = account.string("type").trim()
            val hasToken = account.string("accessToken").trim().isNotEmpty()
            val offline = rawType.equals("offline", ignoreCase = true) ||
                rawType.equals("legacy", ignoreCase = true) ||
                rawType.equals("cracked", ignoreCase = true)
            val type = if (offline) CRACKED_OFFLINE
            else if (hasToken || rawType.isNotEmpty()) PREMIUM_ONLINE
            else CRACKED_OFFLINE
            val resolved = ResolvedAccount(name, uuid, type)
            if (key == activeId) return resolved
            if (fallback == null) fallback = resolved
        }
        return fallback
    }

    /**
     * Makes sure [outPath] holds a valid 64x32+ skin for [account]. An existing
     * valid PNG is reused; otherwise Mojang's session server is tried first and
     * name-based skin services are used as a fallback for cracked accounts.
     */
    fun ensureSkin(account: ResolvedAccount, outPath: Path): Boolean {
        if (isValidSkin(outPath)) return true
        val bytes = fetchSkinBytes(account) ?: return false
        return try {
            outPath.parent?.let { Files.createDirectories(it) }
            Files.write(outPath, bytes)
            isValidSkin(outPath)
        } catch (_: Throwable) {
            false
        }
    }

    /** PNG bytes for [account]'s skin, or null when no skin service had one. */
    fun fetchSkinBytes(account: ResolvedAccount): ByteArray? {
        if (account.accountType == PREMIUM_ONLINE && account.uuid.isNotBlank()) {
            val skinUrl = skinUrlFromSession(account.uuid)
            if (skinUrl != null) {
                val bytes = httpGet(skinUrl, 4000)
                if (bytes != null && isPng(bytes)) return bytes
            }
        }
        if (account.name.isNotBlank()) {
            val encoded = URLEncoder.encode(account.name, StandardCharsets.UTF_8.toString())
            for (base in listOf("https://minotar.net/skin/", "https://mc-heads.net/skin/")) {
                val bytes = httpGet(base + encoded, 3000)
                if (bytes != null && isPng(bytes)) return bytes
            }
        }
        return null
    }

    private fun skinUrlFromSession(uuid: String): String? {
        val body = httpGet("https://sessionserver.mojang.com/session/minecraft/profile/$uuid", 3500)
            ?: return null
        val root = try {
            JsonParser.parseString(String(body, StandardCharsets.UTF_8)).asJsonObject
        } catch (_: Throwable) {
            null
        } ?: return null
        val properties = root.get("properties")
        if (properties == null || !properties.isJsonArray) return null
        for (element in properties.asJsonArray) {
            if (!element.isJsonObject) continue
            val property = element.asJsonObject
            if (property.string("name") != "textures") continue
            val encoded = property.string("value")
            if (encoded.isEmpty()) return null
            val decoded = try {
                String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8)
            } catch (_: Throwable) {
                return null
            }
            val textures = try {
                JsonParser.parseString(decoded).asJsonObject
                    .objectOrNull("textures")
                    ?.objectOrNull("SKIN")
                    ?.string("url")
            } catch (_: Throwable) {
                null
            }
            if (textures.isNullOrBlank()) return null
            return if (textures.startsWith("http://")) {
                "https://" + textures.removePrefix("http://")
            } else {
                textures
            }
        }
        return null
    }

    private fun isValidSkin(path: Path): Boolean = try {
        if (!Files.isRegularFile(path)) {
            false
        } else {
            val image = ImageIO.read(path.toFile())
            image != null && image.width >= 64 && image.height >= 32
        }
    } catch (_: Throwable) {
        false
    }

    private fun isPng(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        val signature = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (i in signature.indices) {
            if ((bytes[i].toInt() and 0xFF) != signature[i]) return false
        }
        return true
    }

    private fun httpGet(url: String, timeoutMs: Int): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
            connection = conn
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "ZordyxClient/0.2")
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { it.readBytes() }
        } catch (_: Throwable) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun readObject(path: Path): JsonObject? = try {
        if (!Files.isRegularFile(path)) null
        else JsonParser.parseString(Files.readString(path)).asJsonObject
    } catch (_: Throwable) {
        null
    }

    private fun JsonObject.string(name: String): String {
        val element = get(name) ?: return ""
        return if (element.isJsonPrimitive && element.asJsonPrimitive.isString) element.asString else ""
    }

    private fun JsonObject.boolean(name: String): Boolean {
        val element = get(name) ?: return false
        return if (element.isJsonPrimitive && element.asJsonPrimitive.isBoolean) element.asBoolean else false
    }

    private fun JsonObject.objectOrNull(name: String): JsonObject? {
        val element = get(name) ?: return null
        return if (element.isJsonObject) element.asJsonObject else null
    }
}
