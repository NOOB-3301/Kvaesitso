package de.mm20.launcher2.searchactions

import android.provider.Settings

/**
 * @param oemComponents "package/class" pairs tried before [action] if resolvable.
 * @param highlightKey unofficial ":settings:fragment_args_key" extra; ignored if unsupported.
 */
internal class SettingsEntry(
    val title: String,
    val path: String,
    val keywords: List<String>,
    val action: String,
    val highlightKey: String? = null,
    // Add vivo/OriginOS fallbacks here, e.g. "com.android.settings/com.vivo.settings.XxxActivity".
    val oemComponents: List<String> = emptyList(),
)

internal object SettingsIndex {
    private fun e(
        title: String, path: String, keywords: String, action: String, key: String? = null,
    ) = SettingsEntry(title, path, keywords.split(",").map { it.trim() }.filter { it.isNotEmpty() }, action, key)

    val entries: List<SettingsEntry> = listOf(
        e("Refresh rate", "Display", "fps,hz,smooth,90hz,120hz,screen refresh", Settings.ACTION_DISPLAY_SETTINGS, "peak_refresh_rate"),
        e("Display", "Settings", "screen,monitor", Settings.ACTION_DISPLAY_SETTINGS),
        e("Dark mode", "Display", "dark theme,night mode,dark", Settings.ACTION_DISPLAY_SETTINGS, "dark_ui_mode"),
        e("Brightness", "Display", "screen brightness,dim,adaptive brightness", Settings.ACTION_DISPLAY_SETTINGS, "brightness"),
        e("Font size", "Display", "text size,font,display size,zoom", Settings.ACTION_DISPLAY_SETTINGS, "font_size"),
        e("Screen timeout", "Display", "sleep,screen off,auto lock,lock time", Settings.ACTION_DISPLAY_SETTINGS, "screen_timeout"),
        e("Night light", "Display", "night shift,eye comfort,blue light,warm", Settings.ACTION_DISPLAY_SETTINGS, "night_display"),
        e("Wi-Fi", "Network & internet", "wifi,wlan,wireless,internet", Settings.ACTION_WIFI_SETTINGS),
        e("Bluetooth", "Connected devices", "bt,pair,paired devices", Settings.ACTION_BLUETOOTH_SETTINGS),
        e("Airplane mode", "Network & internet", "flight mode,aeroplane", Settings.ACTION_AIRPLANE_MODE_SETTINGS),
        e("Mobile hotspot", "Network & internet", "hotspot,tethering,wifi hotspot,portable hotspot", Settings.ACTION_WIRELESS_SETTINGS),
        e("VPN", "Network & internet", "virtual private network", Settings.ACTION_VPN_SETTINGS),
        e("Data usage", "Network & internet", "mobile data,data saver,data limit,cellular", Settings.ACTION_DATA_USAGE_SETTINGS),
        e("NFC", "Connected devices", "near field,tap to pay,contactless", Settings.ACTION_NFC_SETTINGS),
        e("Cast", "Connected devices", "screen cast,mirroring,miracast,chromecast,screen mirroring", Settings.ACTION_CAST_SETTINGS),
        e("Printing", "Connected devices", "printer,print service", Settings.ACTION_PRINT_SETTINGS),
        e("USB", "Connected devices", "usb preferences,file transfer,usb debugging", Settings.ACTION_DEVICE_INFO_SETTINGS),
        e("Notifications", "Apps", "notification,alerts,notification history", Settings.ACTION_APP_NOTIFICATION_SETTINGS),
        e("Sound", "Sound & vibration", "audio,ringtone,vibration,ring", Settings.ACTION_SOUND_SETTINGS),
        e("Volume", "Sound & vibration", "media volume,ring volume,loudness", Settings.ACTION_SOUND_SETTINGS, "media_volume"),
        e("Do not disturb", "Sound & vibration", "dnd,silent,priority only,focus mode", Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS),
        e("Battery", "Battery", "battery usage,power usage,battery percentage", Settings.ACTION_BATTERY_SAVER_SETTINGS),
        e("Battery saver", "Battery", "power saving,low power,power saver", Settings.ACTION_BATTERY_SAVER_SETTINGS),
        e("Power", "Battery", "power usage,power saving,battery optimization", Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        e("Storage", "Storage", "space,memory,free up space,disk", Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
        e("Apps", "Apps", "applications,app list,installed apps,manage apps", Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS),
        e("Default apps", "Apps", "default browser,default launcher,home app,default app", Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        e("Location", "Location", "gps,location services,geolocation", Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        e("Security", "Security & privacy", "lock screen,screen lock,fingerprint,face unlock,biometrics,pin", Settings.ACTION_SECURITY_SETTINGS),
        e("Privacy", "Security & privacy", "permissions,permission manager,privacy dashboard", Settings.ACTION_PRIVACY_SETTINGS),
        e("Accounts", "Passwords & accounts", "sync,google account,add account,passwords", Settings.ACTION_SYNC_SETTINGS),
        e("Date & time", "System", "date,time,clock,timezone,time zone,24 hour", Settings.ACTION_DATE_SETTINGS),
        e("Language", "System", "languages,locale,region,input language", Settings.ACTION_LOCALE_SETTINGS),
        e("Keyboard", "System", "keyboards,input method,ime,on-screen keyboard,typing", Settings.ACTION_INPUT_METHOD_SETTINGS),
        e("Accessibility", "Accessibility", "talkback,screen reader,magnification,color correction,a11y", Settings.ACTION_ACCESSIBILITY_SETTINGS),
        e("Developer options", "System", "developer,dev options,adb,debugging,build number", Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        e("About phone", "System", "about device,device info,android version,model,imei,build number", Settings.ACTION_DEVICE_INFO_SETTINGS),
        e("Wallpaper", "Display", "background,wallpapers", Settings.ACTION_DISPLAY_SETTINGS),
    )

    /** Title prefix (0) > title word prefix (1) > keyword prefix/word match (2). Top [limit]. */
    fun match(query: String, limit: Int = 3, source: List<SettingsEntry> = entries): List<SettingsEntry> {
        val q = query.trim().lowercase()
        if (q.length < 2) return emptyList()
        fun rank(e: SettingsEntry): Int {
            val t = e.title.lowercase()
            if (t.startsWith(q)) return 0
            if (t.split(' ', '&', '-').any { it.isNotEmpty() && it.startsWith(q) }) return 1
            if (e.keywords.any { it == q || it.startsWith(q) || it.split(' ').any { w -> w == q } }) return 2
            return -1
        }
        return source.map { it to rank(it) }.filter { it.second >= 0 }
            .sortedBy { it.second } // stable: table order breaks ties
            .take(limit).map { it.first }
    }
}
