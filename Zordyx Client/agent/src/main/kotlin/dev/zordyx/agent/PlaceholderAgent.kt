package dev.zordyx.agent

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import javax.swing.SwingUtilities

/**
 * Entry point of the injected placeholder overlay. Java's [Agent] calls
 * [start] from the Minecraft JVM; everything is UI-only and placeholder.
 *
 * Detach support: while attached, a small marker file is kept in the session
 * folder. The Rust launcher treats that file as "injected" and, when Detach is
 * pressed (or when Detach is clicked inside the overlay), either writes a
 * request file or removes the overlay directly. The agent then disposes the
 * window, stops its key-poll thread and deletes the marker, leaving Minecraft
 * running untouched. A later Inject call can attach the overlay again.
 */
object PlaceholderAgent {
    private val lock = Any()

    @Volatile
    private var running = false

    @Volatile
    private var logFile: Path? = null

    @Volatile
    private var overlayRef: OverlayWindow? = null

    @JvmStatic
    fun start(sessionPathText: String, fabricPresent: Boolean) {
        synchronized(lock) {
            if (running) {
                log("Placeholder overlay is already attached; showing it again")
                SwingUtilities.invokeLater { overlayRef?.openNow() }
                return
            }

            try {
                val sessionPath = Paths.get(sessionPathText)
                val session = SessionStore.load(sessionPath)
                logFile = session.logPath
                log(
                    "Starting Placeholder overlay for ${session.username} " +
                        "(target: Minecraft ${session.minecraftVersion} ${session.loader})"
                )

                if (!fabricPresent) {
                    throw IllegalStateException(
                        "Fabric Loader was not detected in this Minecraft process. " +
                            "Zordyx Placeholder targets Minecraft ${session.minecraftVersion} with Fabric only."
                    )
                }

                // Drop any stale detach request from an earlier session.
                session.detachRequestPath?.let { path ->
                    try {
                        Files.deleteIfExists(path)
                    } catch (_: Throwable) {
                    }
                }

                val config = ConfigStore.load(session.configPath)

                // Ensure AWT is not in headless mode before constructing Swing windows.
                System.setProperty("java.awt.headless", "false")

                var created: OverlayWindow? = null
                var failure: Throwable? = null
                SwingUtilities.invokeAndWait {
                    try {
                        created = OverlayWindow(session, config) { detach("requested from the overlay", session) }
                    } catch (error: Throwable) {
                        failure = error
                    }
                }
                if (failure != null) throw failure as Throwable
                val overlay = created ?: throw IllegalStateException("Overlay was not created")

                overlayRef = overlay
                running = true
                writeMarker(session)

                val poller = Thread(
                    { pollLoop(overlay, config, session) },
                    "Zordyx-PlaceholderKeyPoll"
                )
                poller.isDaemon = true
                poller.start()

                log("Placeholder overlay ready (keybind: ${config.keybind})")
            } catch (error: Throwable) {
                running = false
                log("Agent start failed: ${error.stackTraceToString()}")
                throw error
            }
        }
    }

    private fun writeMarker(session: Session) {
        val path = session.attachMarkerPath ?: return
        try {
            path.parent?.let { Files.createDirectories(it) }
            val text = "{\n" +
                "  \"pid\": ${ProcessHandle.current().pid()},\n" +
                "  \"minecraftVersion\": \"${session.minecraftVersion}\",\n" +
                "  \"loader\": \"${session.loader}\",\n" +
                "  \"attachedAt\": \"${LocalDateTime.now()}\"\n" +
                "}\n"
            Files.writeString(
                path,
                text,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
            )
        } catch (error: Throwable) {
            log("Could not write attach marker: ${error.message}")
        }
    }

    /**
     * Unload the overlay without touching the game: hide and dispose the
     * window, stop the poll loop and remove the attach marker.
     */
    private fun detach(reason: String, session: Session) {
        synchronized(lock) {
            if (!running && overlayRef == null) return
            running = false
            val overlay = overlayRef
            overlayRef = null
            log("Detaching placeholder overlay ($reason)")

            try {
                session.attachMarkerPath?.let { Files.deleteIfExists(it) }
            } catch (_: Throwable) {
            }
            try {
                session.detachRequestPath?.let { Files.deleteIfExists(it) }
            } catch (_: Throwable) {
            }

            SwingUtilities.invokeLater {
                try {
                    overlay?.isOpen = false
                    overlay?.applyVisibility(false)
                    overlay?.dispose()
                } catch (_: Throwable) {
                    // Window already gone; nothing else to clean up.
                }
            }
            log("Placeholder overlay detached; Minecraft keeps running")
        }
    }

    private fun pollLoop(overlay: OverlayWindow, config: Config, session: Session) {
        val previous = HashMap<Int, Boolean>()
        for (code in KEY_CODES.values) {
            previous[code] = Keyboard.isDown(code)
        }
        val myPid = ProcessHandle.current().pid().toInt()
        var tick = 0

        try {
            while (running) {
                // Check for a detach request from Zordyx Client roughly every 250 ms.
                tick++
                if (tick >= 20) {
                    tick = 0
                    val detachPath = session.detachRequestPath
                    if (detachPath != null && Files.exists(detachPath)) {
                        detach("requested by Zordyx Client", session)
                        break
                    }
                }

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
                                ConfigStore.save(session.configPath, config)
                                log("Keybind changed to $pressed")
                            }
                            SwingUtilities.invokeLater { if (running) overlay.repaintOverlay() }
                        }
                    } else if (pressed != null && pressed == config.keybind) {
                        overlay.isOpen = !overlay.isOpen
                    }
                }

                if (!running) break

                SwingUtilities.invokeLater { if (running) overlay.applyVisibility(focused) }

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
