package dev.zordyx.agent

/** Icon drawn next to a sidebar navigation item. */
enum class SectionIcon {
    COMBAT, VISUALS, UTILITY, NETWORK, DONUT, OTHER,
    SETTINGS, THEMES, CONFIGS, FRIENDS, HUD
}

/** One configurable control in the right-hand module panel. */
sealed class Setting(val id: String, val label: String) {
    class Toggle(id: String, label: String, val defaultOn: Boolean) : Setting(id, label)
    class Slider(
        id: String,
        label: String,
        val min: Float,
        val max: Float,
        val step: Float,
        val default: Float,
        val suffix: String = "",
        val decimals: Int = 0
    ) : Setting(id, label)

    class Dropdown(id: String, label: String, val options: List<String>, val defaultIndex: Int = 0) :
        Setting(id, label)

    class Swatch(id: String, label: String) : Setting(id, label)

    /** A keybinding control: click it, then press any key to bind it. */
    class Keybind(id: String, label: String) : Setting(id, label)

    /** A clickable action button (save/load/reset config, add friend, ...). */
    class Action(id: String, label: String) : Setting(id, label)
}

data class Module(val id: String, val name: String, val sectionId: String, val settings: List<Setting>)

data class Section(val id: String, val name: String, val icon: SectionIcon, val modules: List<Module>)

/** Sidebar entry. Main entries open a section; General entries open a page directly. */
data class NavItem(val label: String, val sectionId: String, val moduleId: String?, val icon: SectionIcon) {
    val key: String get() = "$sectionId:${moduleId ?: ""}"
}

/** All sections, modules and settings shown by the overlay UI. */
object ModuleCatalog {
    /** Swatch colours (RGB) cycled by clicking a colour setting. */
    val swatches: List<Int> = listOf(0x38BDF8, 0xA78BFA, 0x34D399, 0xFBBF24, 0xF87171, 0xF8FAFC)

    private fun toggle(id: String, label: String, defaultOn: Boolean = false) =
        Setting.Toggle(id, label, defaultOn)

    private fun slider(
        id: String, label: String, min: Float, max: Float, step: Float, default: Float,
        suffix: String = "", decimals: Int = 0
    ) = Setting.Slider(id, label, min, max, step, default, suffix, decimals)

    private fun dropdown(id: String, label: String, options: List<String>, defaultIndex: Int = 0) =
        Setting.Dropdown(id, label, options, defaultIndex)

    private fun swatch(id: String, label: String) = Setting.Swatch(id, label)

    private fun keybind(id: String, label: String) = Setting.Keybind(id, label)

    private fun action(id: String, label: String) = Setting.Action(id, label)

    private fun m(id: String, name: String, sectionId: String, vararg settings: Setting) =
        Module(id, name, sectionId, settings.toList())

    val sections: List<Section> = listOf(
        // ------------------------------------------------------------------
        // Combat
        // ------------------------------------------------------------------
        Section(
            "combat", "Combat", SectionIcon.COMBAT, listOf(
                m(
                    "aimassist", "Aim Assist", "combat",
                    dropdown("mode", "Mode", listOf("Simple", "Adaptive", "Blatant")),
                    dropdown(
                        "targetSettings", "Target Settings",
                        listOf("Players, Mobs, Animals", "Players", "Players, Mobs", "Players, Animals", "Mobs, Animals")
                    ),
                    toggle("requireMouseDown", "Require Mouse Down"),
                    toggle("strafeIncrease", "Strafe Increase"),
                    toggle("checkBlockBreak", "Check Block Break"),
                    dropdown(
                        "breakWhitelist", "Break Blocks Whitelist",
                        listOf("None", "Pickaxe", "Axe", "Shovel", "Sword", "Shears", "Any Tool")
                    ),
                    toggle("aimVertically", "Aim Vertically", true),
                    slider("verticalSpeed", "Vertical Speed", 0.1f, 10f, 0.1f, 1.0f, "x", 1),
                    slider("horizontalSpeed", "Horizontal Speed", 0.1f, 10f, 0.1f, 1.0f, "x", 1),
                    slider("maxAngle", "Max Angle", 1f, 180f, 1f, 90f, " deg"),
                    slider("distance", "Distance", 1f, 6f, 0.1f, 4.5f, " units", 1),
                    dropdown(
                        "limitToItems", "Limit to Items",
                        listOf("Disabled", "Sword", "Axe", "Mace", "Pickaxe", "Any Weapon")
                    ),
                    dropdown("targetArea", "Target Area", listOf("Center", "Closest")),
                    dropdown("targetMode", "Target Mode", listOf("Distance", "Yaw", "Armor", "Threat", "Health"))
                ),
                m(
                    "silentaim", "Silent Aim", "combat",
                    dropdown("movement", "Movement", listOf("Proper", "Slow", "None")),
                    toggle("thirdPerson", "3rd Person Aim View", true),
                    toggle("aimIndicator", "Aim Indicator"),
                    toggle("reach", "Use Reach"),
                    toggle("hitboxes", "Use Hitboxes")
                ),
                m(
                    "silentaura", "Silent Aura", "combat",
                    dropdown("mode", "Mode", listOf("Silent", "Focus")),
                    slider("range", "Range", 1f, 6f, 0.1f, 3.0f, " units", 1),
                    slider("cps", "CPS", 1f, 20f, 1f, 8f, " cps"),
                    toggle("players", "Target Players", true),
                    toggle("onlyCrits", "Only Crits")
                ),
                m(
                    "killaura", "Kill Aura", "combat",
                    dropdown("mode", "Mode", listOf("Legit", "Silent", "Packet")),
                    slider("range", "Range", 1f, 6f, 0.1f, 3.0f, " units", 1),
                    slider("cps", "CPS", 1f, 20f, 1f, 10f, " cps"),
                    dropdown("targets", "Targets", listOf("Players", "Players, Mobs", "All")),
                    toggle("rotate", "Rotate", true),
                    toggle("onlyCrits", "Only Crits")
                ),
                m(
                    "triggerbot", "Triggerbot", "combat",
                    dropdown("mode", "Mode", listOf("Legit", "Packet", "Blatant")),
                    slider("cps", "CPS", 1f, 20f, 1f, 8f, " cps"),
                    slider("range", "Range", 1f, 6f, 0.1f, 3.5f, " units", 1),
                    toggle("onlyCrits", "Only Crits"),
                    toggle("whileEating", "Pause While Eating", true)
                ),
                m(
                    "autoclicker", "Autoclicker", "combat",
                    dropdown("mode", "Mode", listOf("Hold", "Toggle")),
                    slider("cps", "CPS", 1f, 20f, 1f, 10f, " cps"),
                    toggle("onlyBlocks", "Only On Blocks"),
                    toggle("onlyWeapon", "Only With Weapon")
                ),
                m(
                    "blockhit", "Block Hit", "combat",
                    dropdown("mode", "Mode", listOf("Manual", "Auto")),
                    slider("chance", "Chance", 0f, 100f, 1f, 60f, "%"),
                    slider("delay", "Delay", 0f, 500f, 5f, 100f, " ms"),
                    toggle("onlySword", "Only With Sword", true)
                ),
                m(
                    "hitflick", "Hit Flick", "combat",
                    slider("chance", "Chance", 0f, 100f, 1f, 50f, "%"),
                    slider("angle", "Angle", 10f, 180f, 5f, 90f, "\u00b0"),
                    dropdown("mode", "Mode", listOf("Yaw", "Pitch", "Both")),
                    toggle("onlyCrits", "Only On Crits")
                ),
                m(
                    "hitselect", "Hit Select", "combat",
                    dropdown("mode", "Mode", listOf("Smart", "Crit", "Low Health")),
                    slider("chance", "Chance", 0f, 100f, 1f, 70f, "%"),
                    toggle("onlyPlayers", "Only Players", true)
                ),
                m(
                    "reach", "Reach", "combat",
                    slider("range", "Range", 3f, 6f, 0.1f, 3.5f, " units", 1),
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    toggle("onlyPlayers", "Only Players", true),
                    toggle("onlyWeapon", "Only With Weapon")
                ),
                m(
                    "sprint", "Sprint", "combat",
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    toggle("keepSprint", "Keep Sprint", true),
                    toggle("allDirections", "All Directions")
                ),
                m(
                    "jumpreset", "Jump Reset", "combat",
                    slider("chance", "Chance", 0f, 100f, 1f, 80f, "%"),
                    toggle("onGround", "Only On Ground", true),
                    dropdown("mode", "Mode", listOf("Legit", "Packet"))
                ),
                m(
                    "wtap", "W Tap", "combat",
                    slider("delay", "Delay", 0f, 500f, 5f, 120f, " ms"),
                    toggle("onlySprinting", "Only While Sprinting", true),
                    dropdown("mode", "Mode", listOf("Legit", "Packet"))
                ),
                m(
                    "crystalaura", "Crystal Aura", "combat",
                    dropdown("mode", "Mode", listOf("Normal", "Smart", "Hover")),
                    slider("range", "Range", 1f, 8f, 0.5f, 4.5f, " units", 1),
                    slider("placeDelay", "Place Delay", 0f, 10f, 1f, 1f, " ticks"),
                    slider("breakDelay", "Break Delay", 0f, 10f, 1f, 0f, " ticks"),
                    toggle("autoSwitch", "Auto Switch", true),
                    toggle("rotate", "Rotate", true)
                ),
                m(
                    "hitboxes", "Hitboxes", "combat",
                    slider("size", "Size", 0.1f, 1.0f, 0.05f, 0.4f, "x", 2),
                    swatch("color", "Color"),
                    toggle("players", "Players", true),
                    toggle("mobs", "Mobs"),
                    toggle("onlyVisible", "Only Visible")
                )
            )
        ),

        // ------------------------------------------------------------------
        // Visuals
        // ------------------------------------------------------------------
        Section(
            "visuals", "Visuals", SectionIcon.VISUALS, listOf(
                m(
                    "antidebuff", "Anti Debuff", "visuals",
                    toggle("badOmen", "Bad Omen"),
                    toggle("darkness", "Darkness"),
                    toggle("levitation", "Levitation"),
                    toggle("blindness", "Blindness")
                ),
                m(
                    "arrows", "Arrows", "visuals",
                    slider("scale", "Scale", 0.5f, 2f, 0.1f, 1f, "x", 1),
                    swatch("color", "Color"),
                    toggle("friends", "Show Friends", true),
                    slider("range", "Range", 16f, 256f, 1f, 128f, " m")
                ),
                m(
                    "chams", "Chams", "visuals",
                    dropdown("mode", "Mode", listOf("Flat", "Shaded", "Glow")),
                    swatch("color", "Color"),
                    toggle("players", "Players", true),
                    toggle("mobs", "Mobs"),
                    toggle("glow", "Glow")
                ),
                m(
                    "esp", "ESP", "visuals",
                    dropdown("mode", "Mode", listOf("2D Box", "3D Box", "Corner")),
                    swatch("color", "Color"),
                    toggle("friends", "Show Friends", true),
                    slider("range", "Range", 16f, 256f, 1f, 128f, " m")
                ),
                m(
                    "explosions", "Explosions", "visuals",
                    slider("scale", "Scale", 0.5f, 2f, 0.1f, 1f, "x", 1),
                    swatch("color", "Color"),
                    toggle("fill", "Fill"),
                    toggle("trails", "Trails")
                ),
                m(
                    "fullbright", "Fullbright", "visuals",
                    dropdown("mode", "Mode", listOf("Gamma", "Night Vision")),
                    slider("level", "Level", 1f, 20f, 1f, 10f),
                    toggle("caveOnly", "Only In Caves")
                ),
                m(
                    "health", "Health", "visuals",
                    swatch("color", "Color"),
                    slider("scale", "Scale", 0.5f, 2f, 0.1f, 1f, "x", 1),
                    toggle("bars", "Health Bars", true),
                    toggle("numbers", "Numbers", true)
                ),
                m(
                    "indicators", "Indicators", "visuals",
                    dropdown("mode", "Mode", listOf("Dot", "Arrow", "Text")),
                    swatch("color", "Color"),
                    toggle("invisibles", "Invisibles"),
                    slider("scale", "Scale", 0.5f, 1.5f, 0.1f, 1f, "x", 1)
                ),
                m(
                    "itemesp", "Item ESP", "visuals",
                    dropdown("mode", "Mode", listOf("Box", "Label", "Both")),
                    swatch("color", "Color"),
                    slider("range", "Range", 4f, 64f, 1f, 24f, " m"),
                    toggle("count", "Stack Count", true)
                ),
                m(
                    "nametags", "Name Tags", "visuals",
                    slider("scale", "Scale", 0.5f, 2.0f, 0.1f, 1.0f, "x", 1),
                    swatch("color", "Color"),
                    toggle("background", "Background", true),
                    toggle("health", "Show Health", true)
                ),
                m(
                    "projectiles", "Projectiles", "visuals",
                    swatch("color", "Color"),
                    slider("range", "Range", 8f, 128f, 1f, 64f, " m"),
                    toggle("onlyOwn", "Only Own"),
                    toggle("trail", "Trail")
                ),
                m(
                    "blockesp", "Block ESP", "visuals",
                    dropdown("mode", "Mode", listOf("Box", "Outline", "Glow")),
                    swatch("color", "Color"),
                    slider("range", "Range", 4f, 64f, 1f, 24f, " m"),
                    slider("opacity", "Opacity", 0f, 100f, 1f, 60f, "%")
                ),
                m(
                    "spawnerfinder", "Spawner Finder", "visuals",
                    slider("range", "Range", 8f, 256f, 1f, 96f, " m"),
                    swatch("color", "Color"),
                    toggle("labels", "Labels", true),
                    toggle("tracers", "Tracers")
                ),
                m(
                    "tracers", "Tracers", "visuals",
                    dropdown("mode", "Mode", listOf("Line", "Arrow")),
                    swatch("color", "Color"),
                    toggle("friends", "Show Friends", true),
                    slider("range", "Range", 16f, 256f, 1f, 128f, " m")
                ),
                m(
                    "trajectories", "Trajectories", "visuals",
                    swatch("color", "Color"),
                    toggle("arrows", "Arrows", true),
                    toggle("gunpowder", "Gunpowder"),
                    slider("maxTime", "Max Time", 1f, 10f, 1f, 4f, " s")
                ),
                m(
                    "swinganimation", "Swing Animation", "visuals",
                    dropdown("mode", "Mode", listOf("Normal", "Slow", "Fast", "None")),
                    slider("speed", "Speed", 0.5f, 2f, 0.1f, 1f, "x", 1),
                    toggle("onlySword", "Only Swords")
                ),
                m(
                    "handaura", "Hand Aura", "visuals",
                    swatch("color", "Color"),
                    slider("opacity", "Opacity", 0f, 100f, 1f, 60f, "%"),
                    dropdown("mode", "Mode", listOf("Both", "Main Hand", "Off Hand")),
                    toggle("onlyItems", "Only Items")
                ),
                m(
                    "jumpeffects", "Jump Effects", "visuals",
                    dropdown("style", "Style", listOf("Ring", "Spiral", "Circle")),
                    slider("scale", "Scale", 0.5f, 2f, 0.1f, 1f, "x", 1),
                    swatch("color", "Color"),
                    toggle("onJump", "On Jump", true),
                    toggle("onLand", "On Land", true)
                ),
                m(
                    "breadcrumbs", "Breadcrumbs", "visuals",
                    slider("life", "Lifetime", 1f, 20f, 1f, 5f, " s"),
                    swatch("color", "Color"),
                    slider("width", "Width", 1f, 6f, 1f, 2f)
                ),
                m(
                    "spectresky", "Spectre Sky", "visuals",
                    dropdown("mode", "Mode", listOf("Nebula", "Stars", "Dark")),
                    swatch("color", "Color"),
                    slider("brightness", "Brightness", 1f, 100f, 1f, 50f, "%"),
                    toggle("twinkle", "Twinkle", true)
                ),
                m(
                    "knife", "Knife", "visuals",
                    dropdown("style", "Style", listOf("Default", "Karambit", "Butterfly")),
                    swatch("color", "Color"),
                    toggle("showOnUse", "Show On Use", true)
                ),
                m(
                    "killeffect", "Kill Effect", "visuals",
                    dropdown("style", "Style", listOf("Lightning", "Souls", "Explosion")),
                    swatch("color", "Color"),
                    slider("scale", "Scale", 0.5f, 2f, 0.1f, 1f, "x", 1),
                    toggle("sound", "Play Sound", true)
                ),
                m(
                    "ambience", "Ambience", "visuals",
                    dropdown("preset", "Preset", listOf("Night", "Sunset", "Snow", "Rain")),
                    slider("intensity", "Intensity", 1f, 100f, 1f, 50f, "%"),
                    swatch("color", "Color"),
                    toggle("fog", "Fog", true)
                ),
                m(
                    "sourndings", "Sourndings", "visuals",
                    slider("volume", "Volume", 0f, 100f, 1f, 70f, "%"),
                    toggle("custom", "Custom Sounds", true),
                    toggle("muteVanilla", "Mute Vanilla"),
                    dropdown("pack", "Sound Pack", listOf("Default", "Crystal", "Orb"))
                ),
                m(
                    "windows", "Windows", "visuals",
                    dropdown("mode", "Mode", listOf("Clear", "Dark", "Blur")),
                    slider("opacity", "Opacity", 0f, 100f, 1f, 70f, "%"),
                    swatch("color", "Color"),
                    toggle("rounded", "Rounded Corners", true)
                )
            )
        ),

        // ------------------------------------------------------------------
        // Utility
        // ------------------------------------------------------------------
        Section(
            "utility", "Utility", SectionIcon.UTILITY, listOf(
                m(
                    "automace", "Automace", "utility",
                    dropdown("mode", "Mode", listOf("Smart", "Legit")),
                    slider("range", "Range", 1f, 6f, 0.1f, 3f, " units", 1),
                    toggle("onlyFall", "Only While Falling", true),
                    slider("delay", "Delay", 0f, 10f, 1f, 1f, " ticks")
                ),
                m(
                    "antifireball", "Anti Fireball", "utility",
                    slider("range", "Range", 2f, 12f, 0.1f, 6f, " units", 1),
                    dropdown("mode", "Mode", listOf("Hit", "Deflect", "Both")),
                    toggle("rotate", "Rotate", true),
                    toggle("onlyLooking", "Only When Looking", true)
                ),
                m(
                    "autoanchor", "Auto Anchor", "utility",
                    dropdown("mode", "Mode", listOf("Smart", "Normal")),
                    slider("range", "Range", 1f, 6f, 0.1f, 4f, " units", 1),
                    slider("delay", "Delay", 0f, 10f, 1f, 1f, " ticks"),
                    toggle("autoTotem", "While Holding Totem", true)
                ),
                m(
                    "autopearl", "Auto Pearl", "utility",
                    slider("range", "Range", 1f, 8f, 0.1f, 3.5f, " units", 1),
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    toggle("onlyFall", "Only While Falling", true),
                    toggle("predict", "Predict Movement", true)
                ),
                m(
                    "clutch", "Clutch", "utility",
                    dropdown("mode", "Mode", listOf("Normal", "Smart")),
                    slider("range", "Range", 1f, 8f, 0.1f, 4f, " units", 1),
                    toggle("onlyFall", "Only While Falling", true),
                    toggle("autoSwitch", "Auto Switch", true)
                ),
                m(
                    "hitswap", "Hit Swap", "utility",
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    slider("delay", "Delay", 0f, 500f, 5f, 100f, " ms"),
                    toggle("onlySword", "Only Swords", true)
                ),
                m(
                    "panic", "Panic", "utility",
                    dropdown("mode", "Mode", listOf("Toggle Modules", "Close GUI")),
                    toggle("sound", "Play Sound", true)
                ),
                m(
                    "pearlcatch", "Pearl Catch", "utility",
                    slider("range", "Range", 1f, 8f, 0.1f, 4f, " units", 1),
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    toggle("predict", "Predict Trajectory", true),
                    toggle("autoThrow", "Auto Throw")
                ),
                m(
                    "scaffold", "Scaffold", "utility",
                    dropdown("mode", "Mode", listOf("Normal", "Telly", "Legit")),
                    toggle("rotate", "Rotate", true),
                    toggle("tower", "Tower", true),
                    slider("delay", "Delay", 0f, 10f, 1f, 2f, " ticks")
                ),
                m(
                    "shieldbreak", "Shield Break", "utility",
                    dropdown("mode", "Mode", listOf("Normal", "Smart")),
                    slider("delay", "Delay", 0f, 10f, 1f, 1f, " ticks"),
                    toggle("onlyAxe", "Only With Axe", true),
                    toggle("autoSwitch", "Auto Switch", true)
                ),
                m(
                    "targetfilter", "Target Filter", "utility",
                    toggle("players", "Players", true),
                    toggle("mobs", "Mobs"),
                    toggle("animals", "Animals"),
                    toggle("invisible", "Invisible")
                ),
                m(
                    "velocity", "Velocity", "utility",
                    slider("horizontal", "Horizontal", 0f, 100f, 1f, 0f, "%"),
                    slider("vertical", "Vertical", 0f, 100f, 1f, 0f, "%"),
                    dropdown("mode", "Mode", listOf("Legit", "Packet", "Reverse")),
                    toggle("onlyTarget", "Only When Hit", true)
                ),
                m(
                    "windcharge", "Windcharge", "utility",
                    slider("range", "Range", 2f, 12f, 0.1f, 6f, " units", 1),
                    dropdown("mode", "Mode", listOf("Jump", "Strafe", "Both")),
                    toggle("rotate", "Rotate", true),
                    slider("delay", "Delay", 0f, 10f, 1f, 1f, " ticks")
                ),
                m(
                    "antiafk", "Anti-AFK", "utility",
                    dropdown("mode", "Mode", listOf("Jump", "Walk", "Circle")),
                    slider("delay", "Delay", 1f, 10f, 1f, 3f, " s"),
                    toggle("rotate", "Rotate", true)
                ),
                m(
                    "autotool", "Auto Tool", "utility",
                    dropdown("mode", "Mode", listOf("Smart", "Normal")),
                    toggle("switchBack", "Switch Back", true),
                    toggle("onlyMining", "Only While Mining", true)
                ),
                m(
                    "blockin", "Block In", "utility",
                    slider("range", "Range", 1f, 6f, 0.1f, 4f, " units", 1),
                    dropdown("mode", "Mode", listOf("Smart", "Normal")),
                    toggle("autoSwitch", "Auto Switch", true),
                    toggle("onlyHole", "Only In Hole", true)
                ),
                m(
                    "cheststeal", "Chest Steal", "utility",
                    slider("delay", "Delay", 0f, 10f, 1f, 2f, " ticks"),
                    toggle("smart", "Smart Filter", true),
                    toggle("autoClose", "Close When Full")
                ),
                m(
                    "fastplace", "Fast Place", "utility",
                    slider("delay", "Delay", 0f, 10f, 1f, 1f, " ticks"),
                    toggle("onlyBlocks", "Only Blocks")
                ),
                m(
                    "freecam", "Freecam", "utility",
                    dropdown("mode", "Mode", listOf("Hold", "Toggle")),
                    slider("sensitivity", "Sensitivity", 0.5f, 3.0f, 0.1f, 1.0f, "x", 1)
                ),
                m(
                    "mlg", "MLG", "utility",
                    dropdown("mode", "Mode", listOf("Water", "Cobweb", "Block")),
                    slider("range", "Range", 1f, 8f, 0.1f, 4f, " units", 1),
                    toggle("autoSwitch", "Auto Switch", true),
                    toggle("onlyFall", "Only While Falling", true)
                ),
                m(
                    "parkour", "Parkour", "utility",
                    dropdown("mode", "Mode", listOf("Jump", "Auto")),
                    toggle("whileSneaking", "While Sneaking"),
                    toggle("onlyEdges", "Only On Edges", true),
                    slider("delay", "Delay", 0f, 10f, 1f, 1f, " ticks")
                ),
                m(
                    "safewalk", "SafeWalk", "utility",
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    toggle("onlyEdges", "Only On Edges", true),
                    slider("range", "Range", 0f, 2f, 0.1f, 1f, "x", 1)
                ),
                m(
                    "xray", "Xray", "utility",
                    dropdown("mode", "Mode", listOf("Ores", "Caves", "Custom")),
                    slider("opacity", "Opacity", 0f, 100f, 1f, 60f, "%"),
                    toggle("lapis", "Show Lapis")
                ),
                m(
                    "autototem", "Auto Totem", "utility",
                    dropdown("mode", "Mode", listOf("Smart", "Normal", "Legit")),
                    slider("delay", "Delay", 0f, 10f, 1f, 0f, " ticks"),
                    slider("health", "Health", 1f, 20f, 1f, 4f, " hp"),
                    toggle("offhand", "Prefer Offhand", true)
                ),
                m(
                    "spearlunge", "Spear Lunge", "utility",
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    slider("range", "Range", 1f, 6f, 0.1f, 3f, " units", 1),
                    slider("delay", "Delay", 0f, 10f, 1f, 1f, " ticks"),
                    toggle("onlySprinting", "Only While Sprinting")
                ),
                m(
                    "turn", "Turn", "utility",
                    dropdown("mode", "Mode", listOf("Angle", "Target")),
                    slider("angle", "Angle", 0f, 180f, 5f, 90f, "\u00b0"),
                    slider("speed", "Speed", 1f, 20f, 1f, 10f),
                    toggle("smooth", "Smooth Rotation", true)
                )
            )
        ),

        // ------------------------------------------------------------------
        // Network
        // ------------------------------------------------------------------
        Section(
            "network", "Network", SectionIcon.NETWORK, listOf(
                m(
                    "backtrack", "Backtrack", "network",
                    slider("delay", "Delay", 50f, 500f, 10f, 150f, " ms"),
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    toggle("onlyTarget", "Only When Hit", true),
                    toggle("players", "Players", true)
                ),
                m(
                    "blink", "Blink", "network",
                    dropdown("mode", "Mode", listOf("Normal", "Pulse")),
                    slider("delay", "Delay", 0f, 1000f, 10f, 200f, " ms"),
                    toggle("onlyMovement", "Only While Moving", true)
                ),
                m(
                    "fakelag", "Fakelag", "network",
                    dropdown("mode", "Mode", listOf("Normal", "Dynamic", "Pulse")),
                    slider("delay", "Delay", 50f, 500f, 10f, 120f, " ms"),
                    toggle("onlyMovement", "Only While Moving", true),
                    toggle("onlyCombat", "Only In Combat")
                ),
                m(
                    "knockbackdelay", "Knockback Delay", "network",
                    slider("delay", "Delay", 0f, 500f, 10f, 100f, " ms"),
                    dropdown("mode", "Mode", listOf("Legit", "Packet")),
                    toggle("onlyPlayers", "Only Players", true)
                )
            )
        ),

        // ------------------------------------------------------------------
        // Donut SMP
        // ------------------------------------------------------------------
        Section(
            "donutsmp", "Donut SMP", SectionIcon.DONUT, listOf(
                m(
                    "lightdetector", "Light Detector", "donutsmp",
                    toggle("sound", "Play Sound", true),
                    toggle("chat", "Chat Alert", true),
                    swatch("color", "Color"),
                    slider("range", "Range", 8f, 128f, 1f, 48f, " m")
                ),
                m(
                    "sounddetector", "Sound Detector", "donutsmp",
                    slider("range", "Range", 8f, 128f, 1f, 48f, " m"),
                    dropdown("mode", "Mode", listOf("All", "Players", "Mobs")),
                    toggle("labels", "Show Labels", true),
                    slider("volume", "Alert Volume", 0f, 100f, 1f, 60f, "%")
                ),
                m(
                    "playerbypass", "Player Bypass", "donutsmp",
                    dropdown("mode", "Mode", listOf("Smart", "Normal")),
                    toggle("onlyStaff", "Only Staff", true),
                    toggle("notify", "Notify", true),
                    slider("range", "Range", 8f, 128f, 1f, 64f, " m")
                ),
                m(
                    "primechunk", "Prime Chunk", "donutsmp",
                    dropdown("mode", "Mode", listOf("Highlight", "Label", "Both")),
                    swatch("color", "Color"),
                    toggle("sound", "Sound Alert", true),
                    toggle("chat", "Chat Alert", true)
                ),
                m(
                    "basefinder", "Basefinder", "donutsmp",
                    slider("range", "Range", 64f, 2048f, 16f, 512f, " m"),
                    dropdown("mode", "Mode", listOf("Grid", "Scanner")),
                    toggle("labels", "Labels", true),
                    toggle("notify", "Notify", true)
                ),
                m(
                    "ancientdebris", "Ancient Debris Finder", "donutsmp",
                    slider("range", "Range", 8f, 256f, 1f, 96f, " m"),
                    swatch("color", "Color"),
                    toggle("tracers", "Tracers", true),
                    toggle("labels", "Labels", true)
                )
            )
        ),

        // ------------------------------------------------------------------
        // Other
        // ------------------------------------------------------------------
        Section(
            "other", "Other", SectionIcon.OTHER, listOf(
                m(
                    "fpsoptimizer", "FPS Optimizer", "other",
                    toggle("particles", "Reduce Particles", true),
                    toggle("fog", "Disable Fog", true),
                    toggle("clouds", "Disable Clouds"),
                    slider("limit", "FPS Limit", 30f, 240f, 10f, 120f, " fps")
                ),
                m(
                    "noclickdelay", "No Click Delay", "other",
                    toggle("attacking", "Remove Attack Delay", true),
                    toggle("using", "Remove Use Delay", true)
                ),
                m(
                    "freelook", "Freelook", "other",
                    dropdown("mode", "Mode", listOf("Hold", "Toggle")),
                    slider("sensitivity", "Sensitivity", 0.5f, 3.0f, 0.1f, 1.0f, "x", 1)
                ),
                m(
                    "steamingmode", "Steaming mode", "other",
                    dropdown("mode", "Mode", listOf("Normal", "Fast", "Privacy")),
                    toggle("hideChat", "Hide Chat"),
                    toggle("hidePlayers", "Hide Players"),
                    toggle("hideHud", "Hide HUD")
                )
            )
        ),

        // ------------------------------------------------------------------
        // General pages (opened from the General sidebar group)
        // ------------------------------------------------------------------
        Section(
            "general", "General", SectionIcon.SETTINGS, listOf(
                m(
                    "settings", "Settings", "general",
                    keybind("keybind", "Open Keybind"),
                    toggle("glass", "Glass Background", true),
                    toggle("animations", "Animations", true)
                ),
                m(
                    "themes", "Themes", "general",
                    dropdown("theme", "Theme", listOf("Glass Blue", "Glass Dark", "Midnight")),
                    swatch("accent", "Accent Color"),
                    slider("opacity", "Glass Opacity", 20f, 100f, 5f, 90f, "%")
                ),
                m(
                    "configs", "Configs", "general",
                    action("save", "Save Config"),
                    action("load", "Load Config"),
                    action("reset", "Reset Config")
                ),
                m(
                    "friends", "Friends", "general",
                    action("add", "Add Friend")
                )
            )
        ),

        // ------------------------------------------------------------------
        // HUD pages
        // ------------------------------------------------------------------
        Section(
            "hud", "HUD", SectionIcon.HUD, listOf(
                m(
                    "regionmap", "Donut SMP Region Map", "hud",
                    dropdown("position", "Position", listOf("Top Left", "Top Right", "Bottom Left", "Bottom Right")),
                    toggle("labels", "Region Labels", true),
                    slider("scale", "Scale", 0.5f, 1.5f, 0.1f, 1f, "x", 1),
                    toggle("grid", "Show Grid")
                ),
                m(
                    "arraylist", "Array List", "hud",
                    dropdown("position", "Position", listOf("Top Right", "Top Left", "Bottom Left", "Bottom Right")),
                    toggle("showIcons", "Show Icons", true),
                    swatch("color", "Color"),
                    slider("opacity", "Opacity", 0f, 100f, 1f, 90f, "%")
                ),
                m(
                    "logo", "Logo", "hud",
                    dropdown("position", "Position", listOf("Top Left", "Top Right", "Bottom Left", "Bottom Right")),
                    slider("size", "Size", 16f, 64f, 1f, 32f, " px"),
                    toggle("showText", "Show Watermark", true),
                    slider("opacity", "Opacity", 0f, 100f, 1f, 90f, "%")
                ),
                m(
                    "customtext", "Custom Text", "hud",
                    dropdown("position", "Position", listOf("Top Left", "Top Center", "Top Right", "Bottom Left", "Bottom Center", "Bottom Right")),
                    slider("scale", "Scale", 0.5f, 2f, 0.1f, 1f, "x", 1),
                    swatch("color", "Color"),
                    toggle("shadow", "Text Shadow", true),
                    toggle("background", "Background", true)
                )
            )
        )
    )

    /** Sidebar "Main" entries: one per gameplay section. */
    val mainNav: List<NavItem> =
        sections.filter { it.id != "general" && it.id != "hud" }.map { NavItem(it.name, it.id, null, it.icon) }

    /** Sidebar "General" entries: settings pages and the HUD list. */
    val generalNav: List<NavItem> = listOf(
        NavItem("Settings", "general", "settings", SectionIcon.SETTINGS),
        NavItem("Themes", "general", "themes", SectionIcon.THEMES),
        NavItem("Configs", "general", "configs", SectionIcon.CONFIGS),
        NavItem("Friends", "general", "friends", SectionIcon.FRIENDS),
        NavItem("HUD", "hud", null, SectionIcon.HUD)
    )

    val navCount: Int get() = mainNav.size + generalNav.size

    fun navItem(index: Int): NavItem? =
        if (index < mainNav.size) mainNav.getOrNull(index) else generalNav.getOrNull(index - mainNav.size)

    fun section(id: String): Section? = sections.firstOrNull { it.id == id }

    fun module(sectionId: String, moduleId: String): Module? =
        section(sectionId)?.modules?.firstOrNull { it.id == moduleId }

    /**
     * Global module search used by the middle-column search bar. Matches module
     * names and ids (case-insensitive) across every section and HUD page.
     */
    fun searchModules(query: String): List<Module> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        return sections.flatMap { it.modules }.filter { module ->
            module.name.contains(needle, ignoreCase = true) ||
                module.id.contains(needle, ignoreCase = true)
        }
    }
}
