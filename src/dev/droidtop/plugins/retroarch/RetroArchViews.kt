package dev.droidtop.plugins.retroarch

import org.json.JSONArray
import org.json.JSONObject

/** Everything the panel and the settings page show, gathered by the plugin so the views below are plain data in, data out. */
internal data class PanelModel(
    /** The installed RetroArch package, or null. */
    val installedPackage: String?,
    val systems: List<SystemCore>,
    /** True when [systems] is droidtop's own list of every system with games, false when it is only the ones heard through the event. */
    val systemsFromLibrary: Boolean,
)

/** RetroArch panel and running-game controls. */
internal object RetroArchViews {
    const val OP_LAUNCH = "launch"


    /** The Quick Menu panel: status, the user's systems with their cores, the install action and the settings. */
    fun panel(m: PanelModel): JSONObject = view(
        *listOfNotNull(statusSection(m), coresSection(m)).toTypedArray(),
    )

    /**
     * The rows for the running game on droidtop's companion Game tab ([RetroArchGame]): the slot, then save, load
     * (which asks first: `confirm`, droidtop's Ask before load and overwrite), slot down and up, fast-forward, the
     * shader and RetroArch's FPS line. Without an answer from RetroArch, one line saying how to turn its network
     * commands on instead.
     */
    fun gameRows(slot: Int, answering: Boolean): JSONObject {
        if (!answering) {
            return view(
                section(
                    "game", "RetroArch",
                    info(
                        "no_answer", "RetroArch is not answering", null,
                        "Turn on Network Commands in RetroArch's Network settings.",
                    ),
                ),
            )
        }
        fun command(id: String, title: String, command: String, subtitle: String? = null, confirm: String? = null) =
            button(id, title, subtitle, JSONObject().put("kind", "call").put("op", RetroArchGame.OP_COMMAND).put("args", JSONObject().put("command", command)))
                .apply { confirm?.let { put("confirm", it) } }
        return view(
            section(
                "game", "RetroArch",
                info("slot", "Save slot", slot.toString()),
                command("save", "Save state", RetroArchGame.SAVE_STATE, "Into slot $slot"),
                command("load", "Load state", RetroArchGame.LOAD_STATE, "From slot $slot", confirm = "Load slot $slot? Play since that save is lost."),
                command("slot_down", "Slot down", RetroArchGame.SLOT_MINUS),
                command("slot_up", "Slot up", RetroArchGame.SLOT_PLUS),
                command("fast_forward", "Fast-forward", RetroArchGame.FAST_FORWARD, "On or off"),
            ),
            section(
                "look", "Picture",
                command("shader", "Shader on or off", RetroArchGame.SHADER_TOGGLE),
                command("shader_next", "Next shader", RetroArchGame.SHADER_NEXT),
                command("shader_prev", "Previous shader", RetroArchGame.SHADER_PREV),
                command("fps", "FPS counter", RetroArchGame.FPS_TOGGLE, "On or off"),
            ),
        )
    }

    /** The plugin's own page under Settings: the same settings, then the facts a person looks up rarely. */
    fun settingsPage(m: PanelModel): JSONObject = view(

        section(
            "about", "About",
            info("package", "RetroArch package", m.installedPackage ?: "Not installed"),
            info("source", "Core setup", null, "In RetroArch, open Online Updater > Core Downloader."),
            info(
                "systems", if (m.systemsFromLibrary) "Systems with RetroArch" else "Systems seen", m.systems.size.toString(),
                if (m.systemsFromLibrary) null else "Allow \"See your library\" to list them all.",
            ),
        ),
    )

    /**
     * The way into RetroArch. While it is not installed droidtop says so itself, at the top of the panel, with Get (the
     * manifest's apps.bridge `app` and `get`, Droidtop/tracker#520): the panel draws no row of its own for it.
     */
    private fun statusSection(m: PanelModel): JSONObject? =
        m.installedPackage?.let { section("status", null, button("launch", "Open RetroArch", null, call(OP_LAUNCH))) }

    private fun coresSection(m: PanelModel): JSONObject {
        val rows = m.systems.map { system ->
            info("system_${system.id}", system.name, system.core.ifBlank { "No core chosen" })
        }
        val items = rows.ifEmpty {
            listOf(
                info(
                    "no_systems", "No systems yet", null,
                    if (m.systemsFromLibrary) {
                        "Pick RetroArch as a system's player to see its core here."
                    } else {
                        "Pick RetroArch as a system's player, or allow \"See your library\", to see cores here."
                    },
                ),
            )
        }.toMutableList()
        return JSONObject().put("id", "cores").put("title", "Cores for your systems").put("items", JSONArray(items))
    }

    // ---- the view schema's node and action shapes ----

    private fun view(vararg sections: JSONObject): JSONObject = JSONObject().put("view", 1).put("sections", JSONArray(sections.toList()))

    private fun section(id: String, title: String?, vararg items: JSONObject): JSONObject =
        JSONObject().put("id", id).put("title", title ?: JSONObject.NULL).put("items", JSONArray(items.toList()))

    private fun node(type: String, id: String, title: String, subtitle: String?, value: Any?): JSONObject =
        JSONObject().put("type", type).put("id", id).put("title", title).apply {
            subtitle?.let { put("subtitle", it) }
            value?.let { put("value", it) }
        }

    private fun info(id: String, title: String, value: String?, subtitle: String? = null) = node("info", id, title, subtitle, value)

    private fun button(id: String, title: String, subtitle: String?, action: JSONObject) =
        node("button", id, title, subtitle, null).put("action", action)

    private fun call(op: String): JSONObject = JSONObject().put("kind", "call").put("op", op)

}
