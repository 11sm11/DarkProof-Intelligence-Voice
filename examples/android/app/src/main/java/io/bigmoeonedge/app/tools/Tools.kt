package io.bigmoeonedge.app.tools

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** DarkProof: what a tool call gives the model: its text, and whether it is an error. */
data class ToolResult(val ok: Boolean, val text: String)

/**
 * DarkProof: the tools the app serves to the engine (ToolServer), as the person's switches allow
 * them (ToolPrefs) and the permissions Android granted. The engine asks for the list on every round,
 * so a switch, a permission or a newly approved tool applies to the next message. Names and
 * descriptions are prefilled with every conversation, so they are short; a call's answer says the rest.
 */
object Tools {
    /** The tools offered now. Without a [ctx] (the JVM tests): the ones on by default. */
    fun list(ctx: Context?): JSONArray {
        val out = JSONArray()
        if (ctx != null && !ToolPrefs.master(ctx)) return out
        fun on(key: String) = ctx?.let { ToolPrefs.on(it, key) } ?: (key == ToolPrefs.WEB || key == ToolPrefs.DEVICE || key == ToolPrefs.CUSTOM)
        if (on(ToolPrefs.WEB)) {
            out.put(WEB_SEARCH).put(WEB_FETCH)
        }
        if (on(ToolPrefs.DEVICE)) out.put(DEVICE_INFO)
        if (ctx != null && on(ToolPrefs.LOCATION) && PhoneTools.hasLocation(ctx)) out.put(GET_LOCATION)
        if (ctx != null && on(ToolPrefs.CALENDAR) && PhoneTools.hasCalendar(ctx)) out.put(CALENDAR)
        if (ctx != null && on(ToolPrefs.CLIPBOARD)) out.put(CLIPBOARD)
        if (on(ToolPrefs.CUSTOM)) {
            out.put(TOOL_CATALOG).put(INSTALL_TOOL).put(CREATE_TOOL)
            if (ctx != null) CustomTools.all(ctx).filter { it.enabled }.forEach { out.put(it.schema()) }
        }
        return out
    }

    fun call(ctx: Context?, name: String, args: JSONObject): ToolResult = try {
        val offered = list(ctx).let { a -> (0 until a.length()).any { a.getJSONObject(it).optString("name") == name } }
        if (!offered) {
            ToolResult(false, "Error: the tool $name is switched off (Settings > Tools) or does not exist.")
        } else when (name) {
            "web_search" -> Web.search(args.optString("query"), args.optInt("max_results", 6), ctx?.let { ToolPrefs.search(it) } ?: Web.SearchConfig())
            "web_fetch" -> Web.fetch(args.optString("url"), args.optInt("max_chars", 6000))
            "device_info" -> ctx?.let { DeviceInfo.read(it) } ?: ToolResult(false, "Error: no device here")
            "get_location" -> PhoneTools.location(ctx!!)
            "calendar_events" -> PhoneTools.calendar(ctx!!, args.optInt("days_ahead", 7), args.optInt("days_back", 0), args.optString("query"))
            "read_clipboard" -> PhoneTools.clipboard(ctx!!)
            "tool_catalog" -> CustomTools.catalog(args.optString("query"))
            "install_tool" -> ctx?.let { CustomTools.install(it, args.optString("url")) } ?: ToolResult(false, "Error: no storage here")
            "create_tool" -> ctx?.let { CustomTools.create(it, args) } ?: ToolResult(false, "Error: no storage here")
            else -> {
                val t = ctx?.let { CustomTools.get(it, name) } ?: return ToolResult(false, "Error: there is no tool $name")
                ScriptRunner.run(t, args)
            }
        }
    } catch (t: Throwable) {
        ToolResult(false, "Error: ${t.message ?: t.javaClass.simpleName}")
    }

    private fun prop(type: String, description: String) = JSONObject().put("type", type).put("description", description)

    private fun tool(name: String, description: String, props: JSONObject, vararg required: String) = JSONObject()
        .put("name", name)
        .put("description", description)
        .put(
            "inputSchema", JSONObject()
                .put("type", "object")
                .put("properties", props)
                .put("required", JSONArray(required.toList())),
        )

    private val WEB_SEARCH = tool(
        "web_search",
        "Search the web. Returns the top results, each with title, URL and snippet. Read one in full with web_fetch.",
        JSONObject()
            .put("query", prop("string", "What to search for"))
            .put("max_results", prop("integer", "How many results, 1 to 10 (default 6)")),
        "query",
    )

    private val WEB_FETCH = tool(
        "web_fetch",
        "Read a web page as plain text.",
        JSONObject()
            .put("url", prop("string", "The page's http or https URL"))
            .put("max_chars", prop("integer", "Most characters to return, 500 to 10000 (default 6000)")),
        "url",
    )

    private val DEVICE_INFO = tool(
        "device_info",
        "This phone: model, chip, Android version, memory, storage, battery, network, local date and time.",
        JSONObject(),
    )

    private val GET_LOCATION = tool("get_location", "The phone's current location: coordinates and place name.", JSONObject())

    private val CALENDAR = tool(
        "calendar_events",
        "Events in the phone's calendar (read-only).",
        JSONObject()
            .put("days_ahead", prop("integer", "Days from now to include (default 7)"))
            .put("days_back", prop("integer", "Past days to include (default 0)"))
            .put("query", prop("string", "Only events whose title or place contains this")),
    )

    private val CLIPBOARD = tool("read_clipboard", "The text the person copied last.", JSONObject())

    private val TOOL_CATALOG = tool(
        "tool_catalog",
        "List ready-made tools that install_tool can add (weather, currency, market quotes, ...).",
        JSONObject().put("query", prop("string", "Words to filter by (optional)")),
    )

    private val INSTALL_TOOL = tool(
        "install_tool",
        "Add a tool from the URL of its JSON definition (see tool_catalog). The person approves it first.",
        JSONObject().put("url", prop("string", "The tool's JSON URL")),
        "url",
    )

    private val CREATE_TOOL = tool(
        "create_tool",
        "Write a new tool in JavaScript; the person approves it, then you call it by its name. The code defines " +
            "function run(args) returning a string or object. Only http.get(url, headers) and " +
            "http.post(url, body, contentType, headers) reach the internet, each returning {status, ok, body}; " +
            "JSON.parse the body. No fetch, async, require or DOM.",
        JSONObject()
            .put("name", prop("string", "lowercase_with_underscores"))
            .put("description", prop("string", "What it does and returns"))
            .put("parameters", prop("object", "JSON Schema of its arguments"))
            .put("hosts", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "Hosts it may call, like api.example.com"))
            .put("code", prop("string", "The JavaScript")),
        "name", "description", "code",
    )
}
