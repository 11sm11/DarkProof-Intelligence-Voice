package io.bigmoeonedge.app.tools

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import io.bigmoeonedge.app.BuildConfig
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * DarkProof: what the device_info tool says about this phone. Read from Android's own APIs, with no
 * permission beyond the network state the app already holds; nothing here leaves the phone except
 * as the model's context.
 */
object DeviceInfo {
    fun read(ctx: Context): ToolResult {
        val sb = StringBuilder()
        fun line(k: String, v: Any?) {
            val s = v?.toString().orEmpty()
            if (s.isNotBlank()) sb.append(k).append(": ").append(s).append('\n')
        }
        val name = runCatching { Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        line("Device name", name)
        line("Model", "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        line("Chip", if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE)
        line("CPU cores", Runtime.getRuntime().availableProcessors())
        line("CPU ABI", Build.SUPPORTED_ABIS.joinToString(", "))
        line("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), security patch ${Build.VERSION.SECURITY_PATCH}")
        line("Build", Build.DISPLAY)

        runCatching {
            val am = ctx.getSystemService(ActivityManager::class.java)
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            line("Memory", "${gb(mi.totalMem)} total, ${gb(mi.availMem)} available" + if (mi.lowMemory) " (low)" else "")
        }
        runCatching {
            val st = StatFs(ctx.filesDir.absolutePath)
            line("Storage", "${gb(st.totalBytes)} total, ${gb(st.availableBytes)} free")
        }
        runCatching {
            val bm = ctx.getSystemService(BatteryManager::class.java)
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val sticky = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val tenths = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
            val temp = if (tenths != Int.MIN_VALUE) ", %.1f °C".format(Locale.ROOT, tenths / 10.0) else ""
            line("Battery", "$level%" + (if (bm.isCharging) ", charging" else ", not charging") + temp)
        }
        runCatching {
            val pm = ctx.getSystemService(PowerManager::class.java)
            val thermal = when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "normal"
                PowerManager.THERMAL_STATUS_LIGHT -> "light throttling"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate throttling"
                PowerManager.THERMAL_STATUS_SEVERE -> "severe throttling"
                PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutting down"
                else -> null
            }
            line("Thermal", thermal)
            line("Power saver", if (pm.isPowerSaveMode) "on" else "off")
        }
        runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val kind = when {
                caps == null -> "offline"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "other"
            }
            val extra = buildList {
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add("VPN")
                if (caps != null && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) add("metered")
                caps?.linkDownstreamBandwidthKbps?.takeIf { it > 0 }?.let { add("~${it / 1000} Mbit/s down") }
            }
            line("Network", kind + if (extra.isEmpty()) "" else " (" + extra.joinToString(", ") + ")")
        }
        val dm = ctx.resources.displayMetrics
        line("Screen", "${dm.widthPixels} x ${dm.heightPixels} px, ${dm.densityDpi} dpi")
        line("Language", Locale.getDefault().toLanguageTag())
        line("Local time", ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm (VV, xxx)", Locale.ENGLISH)))
        line("Up for", hours(SystemClock.elapsedRealtime()))
        line("App", "Vocal MOE ${BuildConfig.VERSION_NAME}")
        return ToolResult(true, sb.toString().trimEnd())
    }

    private fun gb(bytes: Long) = "%.1f GB".format(Locale.ROOT, bytes / 1e9)

    private fun hours(ms: Long): String {
        val m = ms / 60_000
        return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
    }
}
