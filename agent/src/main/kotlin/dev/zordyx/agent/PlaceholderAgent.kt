package dev.zordyx.agent

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * Entry point of the injected placeholder overlay. Java's [Agent] calls
 * [start] from the Minecraft JVM; everything is UI-only and placeholder.
 */
object PlaceholderAgent {
    private val started = AtomicBoolean(false)

    @Volatile
    private var logFile: Path? = null

    private object Holder {
        @Volatile
        var overlay: OverlayWindow? = null
    }

    @JvmStatic
    fun start(sessionPathText: String, fabricPresent: Boolean) {
        if (!started.compareAndSet(false, true)) {
            log("Placeholder overlay is already loaded; showing it again")
            SwingUtilities.invokeLater { Holder.overlay?.openNow() }
            return
        }

        try {
            val sessionPath = Paths.get(sessionPathText)
            val session = SessionStore.load(sessionPath)
            logFile = session.logPath
            log("Starting Placeholder overlay for ${session.username} (target: Minecraft 1.21.11 Fabric)")

            if (!fabricPresent) {
                throw IllegalStateException(
                    "Fabric Loader was not detected in this Minecraft process. " +
                        "Zordyx Placeholder targets Minecraft 1.21.11 with Fabric only."
                )
            }

            val config = ConfigStore.load(session.configPath)

            var created: OverlayWindow? = null
            var failure: Throwable? = null
            SwingUtilities.invokeAndWait {
                try {
                    created = OverlayWindow(session, config)
                } catch (error: Throwable) {
                    failure = error
                }
            }
            if (failure != null) throw failure as Throwable
            val overlay = created ?: throw IllegalStateException("Overlay was not created")
            Holder.overlay = overlay

            val poller = Thread(
                { pollLoop(overlay, config, session.configPath) },
                "Zordyx-PlaceholderKeyPoll"
            )
            poller.isDaemon = true
            poller.start()

            log("Placeholder overlay ready (keybind: ${config.keybind})")
        } catch (error: Throwable) {
            log("Agent start failed: ${error.stackTraceToString()}")
            throw error
        }
    }

    private fun pollLoop(overlay: OverlayWindow, config: Config, configPath: Path) {
        val previous = HashMap<Int, Boolean>()
        for (code in KEY_CODES.values) {
            previous[code] = Keyboard.isDown(code)
        }
        val myPid = ProcessHandle.current().pid().toInt()

        try {
            while (true) {
                val focused = Keyboard.foregroundProcessId() == myPid
                var pressed: String? = null

                for ((name, code) in KEY_CODES) {
                    val down = Keyboard.isDown(code)
                    val was = previous[code] ?: false
                    if (down && !was && pressed == null) {
                        pressed = name
                    }
                    previous[code] = down
                }

                if (focused) {
                    if (overlay.capturing.get()) {
                        if (pressed != null) {
                            overlay.capturing.set(false)
                            if (pressed != "Escape") {
                                config.keybind = pressed
                                ConfigStore.save(configPath, config)
                                log("Keybind changed to $pressed")
                            }
                            SwingUtilities.invokeLater { overlay.repaintOverlay() }
                        }
                    } else if (pressed != null && pressed == config.keybind) {
                        overlay.isOpen = !overlay.isOpen
                    }
                }

                SwingUtilities.invokeLater { overlay.applyVisibility(focused) }

                try {
                    Thread.sleep(12)
                } catch (_: InterruptedException) {
                    break
                }
            }
        } catch (error: Throwable) {
            log("Key poller stopped: ${error.stackTraceToString()}")
        }
    }

    fun log(message: String) {
        val path = logFile ?: return
        try {
            path.parent?.let { Files.createDirectories(it) }
            val line = "[${LocalDateTime.now()}] $message\n"
            Files.writeString(
                path,
                line,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
            )
        } catch (_: Throwable) {
            // Logging must never break the game.
        }
    }
}
