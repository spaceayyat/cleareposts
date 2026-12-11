package app.clearreposts

import android.content.Context

/** Shared state between the UI and the accessibility service. */
object Controller {
    @Volatile var running = false
    @Volatile var removed = 0
    @Volatile var status = "Idle"
    @Volatile var dump = ""
    @Volatile var listener: (() -> Unit)? = null

    fun start() { removed = 0; running = true; status = "Running…"; listener?.invoke(); RepostCleanerService.instance?.kick() }
    fun stop(reason: String = "Stopped") { running = false; status = reason; listener?.invoke() }
    fun update(s: String) { status = s; listener?.invoke() }
}

/** User-editable label lists (comma separated, lowercase match). */
object Prefs {
    private const val FILE = "labels"
    const val DEF_REMOVE = "remove repost,undo repost"
    const val DEF_SHARE = "share video,share"

    fun get(c: Context, key: String, def: String): List<String> =
        c.getSharedPreferences(FILE, 0).getString(key, def)!!
            .split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    fun raw(c: Context, key: String, def: String): String =
        c.getSharedPreferences(FILE, 0).getString(key, def)!!

    fun set(c: Context, key: String, value: String) =
        c.getSharedPreferences(FILE, 0).edit().putString(key, value).apply()
}
