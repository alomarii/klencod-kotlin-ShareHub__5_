package com.sharehub

import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

data class Profile(
    val name: String, val release: String, val maker: String,
    val ghz5: Boolean, val direct: Boolean, val aware: Boolean, val gms: Boolean
) {
    /** 3 = Wi-Fi Direct + 5GHz (fastest), 2 = one of them, 1 = Bluetooth/2.4GHz only */
    val tier get() = when { direct && ghz5 -> 3; direct || ghz5 -> 2; else -> 1 }
    fun mark() = "⚡".repeat(tier)
    fun tierText() = when (tier) { 3 -> "سريع جداً"; 2 -> "سريع"; else -> "متوسط" }
    fun summary() = "Android $release\nWi-Fi 5GHz: ${if (ghz5) "✓" else "✗"}   Wi-Fi Direct: ${if (direct) "✓" else "✗"}   Aware: ${if (aware) "✓" else "✗"}\nالسرعة المتوقعة: ${mark()} ${tierText()}"
    fun tip() = if (maker.lowercase() in setOf("xiaomi", "redmi", "poco", "oppo", "realme", "vivo", "huawei", "honor", "oneplus"))
        "نصيحة: فعّل «التشغيل التلقائي» وأوقف تحسين البطارية للتطبيق حتى لا يوقف النظام النقل في الخلفية." else null
}

object Device {
    lateinit var profile: Profile

    fun init(c: Context) {
        val pm = c.packageManager
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val maker = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        profile = Profile(
            name = "$maker ${Build.MODEL}".replace("|", " "),
            release = Build.VERSION.RELEASE, maker = maker,
            ghz5 = wm.is5GHzBandSupported,
            direct = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT),
            aware = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE),
            gms = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) == ConnectionResult.SUCCESS
        )
    }
}
