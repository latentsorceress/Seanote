package org.seanotes.app

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** Publishes one "direct share" target per location, so each shows up by name in the Android share sheet. */
object Shortcuts {
    const val CATEGORY = "org.seanotes.app.category.SHARE_TARGET"
    const val ID_PREFIX = "ws-"

    fun publish(ctx: Context) {
        try {
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(ctx).coerceIn(1, 4)
            val list = Prefs(ctx).workspaces.take(max).map { w ->
                ShortcutInfoCompat.Builder(ctx, ID_PREFIX + w.id)
                    .setShortLabel(w.name)
                    .setLongLabel("${w.name} · ${w.repoName}")
                    .setIcon(IconCompat.createWithResource(ctx, R.mipmap.ic_launcher))
                    .setCategories(setOf(CATEGORY))
                    .setLongLived(true)
                    .setIntent(Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra("ws", w.id))
                    .build()
            }
            ShortcutManagerCompat.setDynamicShortcuts(ctx, list)
        } catch (e: Exception) { /* direct share is a nicety; never let it break the app */ }
    }
}
