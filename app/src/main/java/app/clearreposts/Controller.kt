package app.clearreposts

import android.content.Context

/** Shared state between the UI and the accessibility service. */
object Controller {
    @Volatile var running = false
    @Volatile var removed = 0
    @Volatile var status = "Ready"
    @Volatile var dump = ""
    @Volatile var listener: (() -> Unit)? = null

    fun start() { removed = 0; running = true; update("Starting…"); RepostCleanerService.instance?.kick() }
    fun stop(reason: String = "Stopped") { running = false; update(reason); RepostCleanerService.instance?.halt() }
    fun update(s: String) { status = s; listener?.invoke(); RepostCleanerService.instance?.refreshOverlay() }
}

/**
 * How long to wait for TikTok. These are upper limits for finding buttons
 * (the service moves on as soon as it sees them), plus a pause after each swipe.
 */
enum class Speed(val label: String, val poll: Long, val sheetTimeout: Long, val settle: Long) {
    SAFE("Safe", 150, 2000, 900),
    FAST("Fast", 60, 1200, 450),
    TURBO("Turbo", 40, 800, 280)
}

/** Saved settings. Label lists are comma separated and matched in lowercase. */
object Prefs {
    private const val FILE = "labels"
    const val DEF_REMOVE = "remove repost,undo repost"
    const val DEF_SHARE = "share video,share"

    private fun p(c: Context) = c.getSharedPreferences(FILE, 0)

    fun get(c: Context, key: String, def: String): List<String> =
        raw(c, key, def).split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    fun raw(c: Context, key: String, def: String): String = p(c).getString(key, def)!!

    fun set(c: Context, key: String, value: String) = p(c).edit().putString(key, value).apply()

    fun speed(c: Context): Speed = Speed.values().firstOrNull { it.name == raw(c, "speed", "") } ?: Speed.FAST
}