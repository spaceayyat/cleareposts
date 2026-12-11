package app.clearreposts

import android.content.Context

/** Shared state between the activity and the accessibility service. */
object Controller {
    @Volatile var running = false
    @Volatile var removed = 0
    @Volatile var processed = 0
    @Volatile var skipped = 0
    @Volatile var status = "Ready"
    @Volatile var dump = ""
    @Volatile var listener: (() -> Unit)? = null

    fun start() {
        removed = 0
        processed = 0
        skipped = 0
        running = true
        update("Starting scanner…")
        RepostCleanerService.instance?.kick()
    }

    fun stop(reason: String = "Stopped") {
        running = false
        update(reason)
        RepostCleanerService.instance?.halt()
    }

    fun update(message: String) {
        status = message
        listener?.invoke()
        RepostCleanerService.instance?.refreshOverlay()
    }
}

/** Polling intervals and timeouts. The scanner reacts immediately when controls appear. */
enum class Speed(val label: String, val poll: Long, val sheetTimeout: Long, val settle: Long) {
    SAFE("Safe", 130L, 2800L, 1100L),
    FAST("Fast", 65L, 2100L, 700L),
    TURBO("Turbo", 45L, 1700L, 520L)
}

/** Saved user preferences. */
object Prefs {
    private const val FILE = "labels"
    const val DEF_REMOVE = "remove repost,undo repost,unrepost,supprimer le repost,retirer le repost,إزالة إعادة النشر"
    const val DEF_SHARE = "share,share video,partager,compartir,مشاركة"

    private fun preferences(context: Context) = context.getSharedPreferences(FILE, 0)

    fun get(context: Context, key: String, default: String): List<String> =
        raw(context, key, default).split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    fun raw(context: Context, key: String, default: String): String =
        preferences(context).getString(key, default) ?: default

    fun set(context: Context, key: String, value: String) {
        preferences(context).edit().putString(key, value).apply()
    }

    fun speed(context: Context): Speed =
        Speed.values().firstOrNull { it.name == raw(context, "speed", "") } ?: Speed.FAST
}
