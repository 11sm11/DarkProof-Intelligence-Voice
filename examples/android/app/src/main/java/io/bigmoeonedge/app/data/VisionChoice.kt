package io.bigmoeonedge.app.data

import android.content.Context

/**
 * DarkProof: the vision file (projector) picked for each model on the Models screen, kept per model
 * path in the app's preferences so it survives restarts. "" is Automatic (the server pairs by name,
 * as before), [NONE] loads the model text-only, anything else is the path of the projector to use.
 * Sent with every load of that model (`POST /api/session/load`, "mmproj").
 */
object VisionChoice {
    const val AUTO = ""
    const val NONE = "none"
    private const val FILE = "darkproof_vision"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun get(ctx: Context, modelPath: String): String = prefs(ctx).getString(modelPath, AUTO) ?: AUTO

    fun set(ctx: Context, modelPath: String, choice: String) {
        prefs(ctx).edit().apply { if (choice == AUTO) remove(modelPath) else putString(modelPath, choice) }.apply()
    }
}
