package app.clearreposts

import android.content.Context

object Controller {
    @Volatile var running = false
    @Volatile var removed = 0
    @Volatile var processed = 0
    @Volatile var skipped = 0
    @Volatile var status = "Ready"
    @Volatile var dump = ""
    @Volatile var perf = ""
    @Volatile var listener: (() -> Unit)? = null

    fun start() {
        removed = 0
        processed = 0
        skipped = 0
        running = true
        update("Starting turbo scanner…")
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

enum class Speed(
    val label: String,
    val poll: Long,
    val shareTimeout: Long,
    val menuTimeout: Long,
    val actionWait: Long,
    val verifyTimeout: Long,
    val settle: Long,
    val eventDebounce: Long
) {
    SAFE("Safe", 100L, 2600L, 2200L, 950L, 2000L, 900L, 90L),
    FAST("Fast", 55L, 1900L, 1600L, 700L, 1500L, 560L, 55L),
    TURBO("Turbo", 35L, 1500L, 1250L, 480L, 1100L, 390L, 35L)
}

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
        Speed.values().firstOrNull { it.name == raw(context, "speed", "TURBO") } ?: Speed.TURBO
}
