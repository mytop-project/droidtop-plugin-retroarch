package dev.droidtop.plugins.retroarch

import dev.droidtop.pluginhost.DroidtopPlugin
import dev.droidtop.pluginhost.PluginArgs
import dev.droidtop.pluginhost.PluginCall
import dev.droidtop.pluginhost.PluginCapability
import dev.droidtop.pluginhost.PluginContext
import dev.droidtop.pluginhost.PluginErrorCode
import dev.droidtop.pluginhost.PluginEvent
import dev.droidtop.pluginhost.PluginReply
import dev.droidtop.pluginhost.PluginResult
import org.json.JSONObject

/** RetroArch controls and core setup guidance. RetroArch owns installation. */
class RetroArchPlugin : DroidtopPlugin {
    private lateinit var context: PluginContext
    private lateinit var state: RetroArchState

    override fun onLoad(context: PluginContext) {
        this.context = context
        this.state = RetroArchState(dataFiles)
    }

    // ---------------------------------------------------------------
    // droidtop's broker: the plugin's only way out of its process
    // ---------------------------------------------------------------

    /** One broker call and its parsed reply; a reply that does not parse is a FAILED one, never an exception. */
    private fun call(api: String, op: String, args: JSONObject = JSONObject()): JSONObject = runCatching {
        JSONObject(context.call(api, 1, op, args.toString()))
    }.getOrElse { JSONObject().put("ok", false).put("error", JSONObject().put("code", "FAILED").put("message", it.message ?: "no reply")) }


    /** The plugin's small JSON files, by name in its own data kept by droidtop. */
    private val dataFiles = object : PluginFiles {
        override fun read(name: String): String? {
            val reply = call("data", "read", JSONObject().put("name", name))
            return if (reply.optBoolean("ok")) reply.optJSONObject("data")?.optString("text") else null
        }

        override fun write(name: String, text: String) {
            call("data", "write", JSONObject().put("name", name).put("text", text))
        }
    }

    /** One of the plugin's own files as a descriptor (mode r or w), or why droidtop would not open it. */
    override fun invoke(capability: PluginCapability, args: PluginArgs): PluginResult = when (capability) {
        PluginCapability.APP_STATUS -> handleAppStatus(args)
        PluginCapability.STATUS_TILE -> handleStatusTile()
        else -> PluginResult.failure("RetroArchPlugin does not implement ${capability.id}")
    }

    /**
     * The contract 2 entry point: the panel and the settings page are this plugin's own. The status tile and the app
     * bridge are capabilities droidtop calls through [invoke] directly; any other point is not this plugin's.
     */
    override fun handle(call: PluginCall): PluginReply = when (call.point) {
        POINT_PANEL, POINT_SETTINGS -> handlePage(call)
        POINT_QUICK_TILE -> handleQuickTile(call)
        "ui.status_tile" -> if (call.op == "state") {
            PluginReply.ok(JSONObject().put("label", "RetroArch").put("value", statusTileValue()))
        } else PluginReply.error(PluginErrorCode.UNSUPPORTED, "Unsupported op: ${call.op}")
        else -> PluginReply.error(PluginErrorCode.UNSUPPORTED, "Nothing here for ${call.point}")
    }

    // ---------------------------------------------------------------
    // The running game: RetroArch's network commands, sent by droidtop (RetroArchGame)
    // ---------------------------------------------------------------

    /** The slot counted from the changes made here, and the game it belongs to (a new game starts at RetroArch's slot 0). */
    @Volatile private var slot = 0
    @Volatile private var slotGame: String? = null

    /** One command through droidtop, then RetroArch's status: whether it answered, and the content it is running. */
    private fun send(command: String): Pair<Boolean, String?> {
        val reply = call("retroarch", "send_command", JSONObject().put("command", command))
        val data = reply.optJSONObject("data")
        val answered = reply.optBoolean("ok") && data?.optBoolean("answered") == true
        return answered to data?.optString("content")?.ifBlank { null }
    }

    /** Keeps [slot] with its game: RetroArch starts every game on slot 0. */
    private fun followGame(content: String?) {
        if (content != null && content != slotGame) {
            slotGame = content
            slot = 0
        }
    }

    private fun runCommand(command: String): PluginReply {
        if (command !in RetroArchGame.COMMANDS) return PluginReply.error(PluginErrorCode.INVALID_ARGS, "Unknown command: $command")
        val (answered, content) = send(command)
        if (answered) {
            followGame(content)
            slot = RetroArchGame.slotAfter(slot, command)
        }
        return PluginReply.ok(JSONObject().put("message", RetroArchGame.message(command, answered, slot)))
    }

    /** The Game tab's rows: asks RetroArch's status first (`retroarch.get_status`, a GET_STATUS), so the rows show only when it answers. */
    private fun gameRows(): PluginReply {
        val reply = call("retroarch", "get_status")
        val data = reply.optJSONObject("data")
        val answered = reply.optBoolean("ok") && data?.optBoolean("answered") == true
        if (answered) followGame(data?.optString("content")?.ifBlank { null })
        return PluginReply.ok(RetroArchViews.gameRows(slot, answered))
    }

    /** The quick tiles a person can pin on the companion's Home or use in the Quick Menu: Save state and Fast-forward. */
    private fun handleQuickTile(call: PluginCall): PluginReply {
        val tile = call.args.optString("tileId")
        val command = when (tile) {
            TILE_SAVE -> RetroArchGame.SAVE_STATE
            TILE_FAST_FORWARD -> RetroArchGame.FAST_FORWARD
            else -> return PluginReply.error(PluginErrorCode.UNSUPPORTED, "Unknown tile: $tile")
        }
        return when (call.op) {
            "state" -> PluginReply.ok(JSONObject().put("label", if (tile == TILE_SAVE) "Save state" else "Fast-forward").put("value", if (tile == TILE_SAVE) "Slot $slot" else JSONObject.NULL))
            "action" -> runCommand(command)
            else -> PluginReply.error(PluginErrorCode.UNSUPPORTED, "Unsupported op: ${call.op}")
        }
    }

    override fun onEvent(event: PluginEvent, args: PluginArgs): PluginResult {
        if (event != PluginEvent.DEFAULT_PLAYER_CHANGED) return PluginResult.success()
        val systemId = args.string("systemId").orEmpty()
        val playerPackage = args.string("playerPackage").orEmpty()
        // The panel lists the systems RetroArch plays; a system that moved to another player leaves the list.
        if (systemId.isNotBlank()) {
            if (playerPackage in RETROARCH_PACKAGES) {
                state.rememberSystem(SystemCore(systemId, args.string("systemName").orEmpty().ifBlank { systemId }, args.string("core").orEmpty(), playerPackage))
            } else {
                state.forgetSystem(systemId)
            }
        }
        return PluginResult.success()
    }

    private fun handlePage(call: PluginCall): PluginReply = when (call.op) {
        "panel" -> if (call.args.optJSONObject("context")?.optString("surface").orEmpty().endsWith(".companion_game")) {
            gameRows()
        } else {
            PluginReply.ok(RetroArchViews.panel(model()))
        }
        RetroArchGame.OP_COMMAND -> runCommand(call.args.optString("command"))
        "view" -> PluginReply.ok(RetroArchViews.settingsPage(model()))
        RetroArchViews.OP_LAUNCH -> {
            val result = launch()
            if (result.ok) PluginReply.ok(JSONObject().put("message", "Opening RetroArch")) else PluginReply.error(PluginErrorCode.FAILED, result.error ?: "RetroArch did not open")
        }
        else -> PluginReply.error(PluginErrorCode.UNSUPPORTED, "Unsupported op: ${call.op}")
    }

    private fun model(): PanelModel {
        val fromLibrary = librarySystems()
        return PanelModel(
            installedPackage = detectInstalledPackage(),
            systems = fromLibrary ?: state.systems(),
            systemsFromLibrary = fromLibrary != null,
        )
    }

    /**
     * Every system droidtop has games for that RetroArch plays (`library.read` `systems`, docs/plugin-api.md A1), or
     * null when droidtop did not give the list: the user has not allowed "See your library", this droidtop predates the
     * call, or its library is not loaded yet. The panel then shows the systems heard through the event instead.
     */
    private fun librarySystems(): List<SystemCore>? = runCatching {
        val reply = JSONObject(context.call("library.read", 1, "list_systems", "{}"))
        if (!reply.optBoolean("ok")) null else LibrarySystems.retroArchSystems(reply.optJSONObject("data"), RETROARCH_PACKAGES)
    }.getOrNull()

    private fun handleAppStatus(args: PluginArgs): PluginResult = when (args.stringOrDefault("action", "status")) {
        "status" -> statusResult()
        "launch" -> launch()
        else -> PluginResult.failure("unknown app_status action '" + args.string("action") + "'")
    }

    private fun statusResult(): PluginResult {
        val installed = detectInstalledPackage()
        return PluginResult.success(buildMap {
            put("installed", (installed != null).toString())
            installed?.let { put("package", it) }
        })
    }
    /**
     * Checks RetroArch's three real Android package ids in order
     * (DESIGN.md 1, from RetroArch's own pkg/android/phoenix/build.gradle
     * product flavors): the 64-bit-only build first, then 32-bit, then
     * the universal/Play Store id last since it is the least specific.
     */
    private fun detectInstalledPackage(): String? = RETROARCH_PACKAGES.firstOrNull { context.isAppInstalled(it) }

    private fun launch(): PluginResult {
        val pkg = detectInstalledPackage() ?: return PluginResult.failure("RetroArch is not installed")
        return if (context.launchApp(pkg)) {
            PluginResult.success(mapOf("launched" to "true", "package" to pkg))
        } else {
            PluginResult.failure("Could not open RetroArch")
        }
    }

    private fun handleStatusTile(): PluginResult =
        PluginResult.success(mapOf("label" to "RetroArch", "value" to statusTileValue()))

    private fun statusTileValue(): String =
        if (detectInstalledPackage() == null) "Not installed" else "Installed"
    companion object {
        private const val POINT_PANEL = "ui.panel"
        private const val POINT_SETTINGS = "ui.settings"
        private const val POINT_QUICK_TILE = "ui.quick_tile"
        private const val TILE_SAVE = "save_state"
        private const val TILE_FAST_FORWARD = "fast_forward"

        // DESIGN.md 1 -- RetroArch's own pkg/android/phoenix/build.gradle product flavors, most specific first.
        private const val PACKAGE_AARCH64 = "com.retroarch.aarch64"
        private const val PACKAGE_RA32 = "com.retroarch.ra32"
        private const val PACKAGE_UNIVERSAL = "com.retroarch"
        private val RETROARCH_PACKAGES = listOf(PACKAGE_AARCH64, PACKAGE_RA32, PACKAGE_UNIVERSAL)
    }
}
