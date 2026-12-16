package io.bigmoeonedge.app.tools

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * DarkProof: which tools the model is offered, and how web search runs. Read on every round by the
 * tool server (the engine asks for the list each time), so a switch here applies to the next
 * message without a restart.
 */
object ToolPrefs {
    private const val FILE = "darkproof_tools"

    const val WEB = "web"
    const val DEVICE = "device"
    const val LOCATION = "location"
    const val CALENDAR = "calendar"
    const val CLIPBOARD = "clipboard"
    const val CUSTOM = "custom"
    /** DarkProof v12: the built-in YouTube captions tool; off by default (not in DEFAULTS). */
    const val YOUTUBE_CAPTIONS = "youtube_captions"

    /**
     * On by default: what reads nothing personal. The rest waits for the person. In the Private
     * edition (GitHub) the tools that reach the internet (web search and pages, installed and
     * written tools) wait too: the app contacts no one until the person switches one on.
     */
    private val NET_DEFAULT = !io.bigmoeonedge.app.BuildConfig.PRIVATE_EDITION
    private val DEFAULTS = mapOf(WEB to NET_DEFAULT, DEVICE to true, LOCATION to false, CALENDAR to false, CLIPBOARD to false, CUSTOM to NET_DEFAULT)

    const val DUCKDUCKGO = "duckduckgo"
    const val BRAVE = "brave"
    const val TAVILY = "tavily"
    const val SEARXNG = "searxng"
    val PROVIDERS = listOf(
        DUCKDUCKGO to "DuckDuckGo (no key)",
        BRAVE to "Brave Search (your API key)",
        TAVILY to "Tavily (your API key)",
        SEARXNG to "SearXNG (your server)",
    )

    // Bumped on every change, so a screen that shows the settings redraws.
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes

    fun master(ctx: Context): Boolean = prefs(ctx).getBoolean("master", true)
    fun setMaster(ctx: Context, on: Boolean) = edit(ctx) { putBoolean("master", on) }

    fun on(ctx: Context, key: String): Boolean = prefs(ctx).getBoolean("tool_$key", DEFAULTS[key] ?: false)
    fun setOn(ctx: Context, key: String, on: Boolean) = edit(ctx) { putBoolean("tool_$key", on) }

    fun provider(ctx: Context): String =
        prefs(ctx).getString("provider", DUCKDUCKGO)?.takeIf { p -> PROVIDERS.any { it.first == p } } ?: DUCKDUCKGO
    fun setProvider(ctx: Context, p: String) = edit(ctx) { putString("provider", p) }

    fun secret(ctx: Context, name: String): String = prefs(ctx).getString("secret_$name", "") ?: ""
    fun setSecret(ctx: Context, name: String, v: String) = edit(ctx) { putString("secret_$name", v.trim()) }

    fun search(ctx: Context) = Web.SearchConfig(
        provider = provider(ctx),
        braveKey = secret(ctx, BRAVE),
        tavilyKey = secret(ctx, TAVILY),
        searxUrl = secret(ctx, SEARXNG),
    )

    private inline fun edit(ctx: Context, block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs(ctx).edit().apply(block).apply()
        _changes.value++
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
