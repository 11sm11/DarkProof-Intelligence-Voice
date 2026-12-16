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
        if (ctx != null && on(ToolPrefs.YOUTUBE_CAPTIONS)) out.put(YOUTUBE_CAPTIONS.schema())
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
            YOUTUBE_CAPTIONS.name ->
                if (ctx != null && ToolPrefs.on(ctx, ToolPrefs.YOUTUBE_CAPTIONS)) ScriptRunner.run(YOUTUBE_CAPTIONS, args)
                else {
                    val t = ctx?.let { CustomTools.get(it, name) } ?: return ToolResult(false, "Error: there is no tool $name")
                    ScriptRunner.run(t, args)
                }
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

    /**
     * DarkProof v12: the built-in YouTube captions tool, from its JSON definition. Offered only when its own
     * switch (ToolPrefs.YOUTUBE_CAPTIONS, off by default) is on, whatever the custom-tools switch says.
     */
    private val YOUTUBE_CAPTIONS = CustomTool.parse(
        JSONObject(
            """
{
  "name": "youtube_captions",
  "description": "Transcript (captions) of a YouTube video, as plain text with [m:ss] timestamps. Give a YouTube link or the 11-character video id; optionally a caption language code such as en, es or de.",
  "parameters": {
    "type": "object",
    "properties": {
      "video": { "type": "string", "description": "YouTube URL (watch, youtu.be, shorts, embed) or the video id" },
      "language": { "type": "string", "description": "Caption language code, e.g. en (optional; default: English if present, else the first track)" }
    },
    "required": ["video"]
  },
  "hosts": ["youtube.com"],
  "code": "function videoId(s) {\n  s = String(s || '').trim();\n  if (/^[A-Za-z0-9_-]{11}$/.test(s)) return s;\n  var m = s.match(/(?:v=|\\/shorts\\/|\\/embed\\/|\\/live\\/|youtu\\.be\\/)([A-Za-z0-9_-]{11})/);\n  return m ? m[1] : null;\n}\nfunction decode(t) {\n  return t.replace(/<[^>]+>/g, '').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>')\n    .replace(/&quot;/g, '\"').replace(/&#39;|&apos;/g, \"'\").replace(/&#(\\d+);/g, function (_, n) { return String.fromCharCode(+n); });\n}\nfunction stamp(sec) {\n  sec = Math.floor(sec); var h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = sec % 60;\n  var mm = (h && m < 10 ? '0' : '') + m;\n  return (h ? h + ':' : '') + mm + ':' + (s < 10 ? '0' : '') + s;\n}\nfunction run(args) {\n  var id = videoId(args.video);\n  if (!id) return 'Error: not a YouTube link or video id: ' + args.video;\n  var page = http.get('https://www.youtube.com/watch?v=' + id + '&hl=en');\n  if (!page.ok) return 'Error: YouTube answered HTTP ' + page.status + ' for ' + id;\n  var m = page.body.match(/\"captionTracks\":(\\[.*?\\])/);\n  if (!m) return 'Error: no captions found for ' + id + ' (none published, or YouTube did not return the player data).';\n  var tracks;\n  try { tracks = JSON.parse(m[1]); } catch (e) { return 'Error: could not read the caption list for ' + id; }\n  if (!tracks.length) return 'Error: no captions for ' + id;\n  var want = String(args.language || '').toLowerCase(), track = null, i;\n  if (want) for (i = 0; i < tracks.length; i++) if (String(tracks[i].languageCode).toLowerCase().indexOf(want) === 0) { track = tracks[i]; break; }\n  if (!track) for (i = 0; i < tracks.length; i++) if (tracks[i].languageCode === 'en' && tracks[i].kind !== 'asr') { track = tracks[i]; break; }\n  if (!track) for (i = 0; i < tracks.length; i++) if (String(tracks[i].languageCode).indexOf('en') === 0) { track = tracks[i]; break; }\n  if (!track) track = tracks[0];\n  var url = String(track.baseUrl).replace(/\\\\u0026/g, '&') + '&fmt=json3';\n  var cap = http.get(url);\n  if (!cap.ok) return 'Error: captions answered HTTP ' + cap.status;\n  var data;\n  try { data = JSON.parse(cap.body); } catch (e) { return 'Error: captions were not in the expected format (empty or blocked).'; }\n  var lines = [];\n  (data.events || []).forEach(function (ev) {\n    if (!ev.segs) return;\n    var text = decode(ev.segs.map(function (g) { return g.utf8 || ''; }).join('')).replace(/\\s+/g, ' ').trim();\n    if (text) lines.push('[' + stamp((ev.tStartMs || 0) / 1000) + '] ' + text);\n  });\n  if (!lines.length) return 'Error: the caption track for ' + id + ' was empty.';\n  var langs = tracks.map(function (t) { return t.languageCode + (t.kind === 'asr' ? ' (auto)' : ''); }).join(', ');\n  return 'Video ' + id + ', captions: ' + track.languageCode + (track.kind === 'asr' ? ' (auto-generated)' : '') + '. Available: ' + langs + '\\n' + lines.join('\\n');\n}\n",
  "version": 1,
  "source": "written by hand",
  "enabled": true
}
            """,
        ),
        "built in",
    )
}
