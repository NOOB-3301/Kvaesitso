package de.mm20.launcher2.searchactions.actions

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import de.mm20.launcher2.searchactions.SettingsEntry

class SettingsAction internal constructor(private val entry: SettingsEntry) : SearchAction {
    override val label = "${entry.title} (${entry.path})"
    override val icon = SearchActionIcon.Search
    override val iconColor = 0
    override val customIcon = null

    override fun start(context: Context) {
        val pm = context.packageManager
        val candidates = entry.oemComponents.mapNotNull { c ->
            ComponentName.unflattenFromString(c)?.let { Intent().setComponent(it) }
        } + Intent(entry.action).also { i ->
            entry.highlightKey?.let { i.putExtra(":settings:fragment_args_key", it) }
        } + Intent(Settings.ACTION_SETTINGS)
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                if (intent.resolveActivity(pm) == null) continue
                context.startActivity(intent)
                return
            } catch (e: Exception) {
                // try next candidate
            }
        }
    }
}
