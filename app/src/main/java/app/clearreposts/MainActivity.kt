package app.clearreposts

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*

class MainActivity : android.app.Activity() {

    private val bg = 0xFF101014.toInt()
    private val surface = 0xFF1C1C23.toInt()
    private val accent = 0xFF6D4AFF.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val muted = 0xFF9D9DAA.toInt()
    private val danger = 0xFFE5486A.toInt()

    private lateinit var setup: LinearLayout
    private lateinit var countView: TextView
    private lateinit var statusView: TextView
    private lateinit var mainBtn: Button
    private lateinit var dumpView: TextView
    private lateinit var removeEdit: EditText
    private lateinit var shareEdit: EditText
    private val speedChips = mutableMapOf<Speed, TextView>()

    private fun dp(i: Int) = (i * resources.displayMetrics.density).toInt()
    private fun rounded(c: Int, r: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row(w: Int = -1, h: Int = -2, top: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top) }

    private fun tv(s: String, size: Float, color: Int = white, medium: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun btn(label: String, fill: Int = accent, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 16f; setTextColor(white)
        background = rounded(fill, 28); stateListAnimator = null
        setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = column().apply { setPadding(dp(24), dp(32), dp(24), dp(24)) }
        root.addView(tv("ClearReposts", 20f, white, true))

        // Setup card: only shown until the service is on.
        setup = column().apply { background = rounded(surface, 20); setPadding(dp(20), dp(18), dp(20), dp(18)) }
        setup.addView(tv("Turn on the service", 17f, white, true))
        setup.addView(tv("ClearReposts needs accessibility access to tap buttons in TikTok.", 14f, muted), row(top = 4))
        setup.addView(btn("Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, row(h = dp(48), top = 14))
        setup.addView(tv("Switch greyed out? Tap here, then ⋮ and Allow restricted settings.", 13f, muted).apply {
            setPadding(0, dp(12), 0, 0)
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })
        root.addView(setup, row(top = 20))

        // Counter
        countView = tv("0", 88f, white).apply {
            gravity = Gravity.CENTER; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        root.addView(countView, row(top = 36))
        root.addView(tv("reposts removed", 15f, muted).apply { gravity = Gravity.CENTER }, row())
        statusView = tv("Ready", 14f, muted).apply { gravity = Gravity.CENTER }
        root.addView(statusView, row(top = 14))

        // Speed picker
        val speeds = LinearLayout(this).apply { background = rounded(surface, 24); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        Speed.values().forEach { s ->
            val chip = tv(s.label, 14f, muted, true).apply {
                gravity = Gravity.CENTER
                setOnClickListener { Prefs.set(this@MainActivity, "speed", s.name); paintSpeed() }
            }
            speedChips[s] = chip
            speeds.addView(chip, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        root.addView(speeds, row(top = 32))
        root.addView(tv("Speed applies on the next start. If TikTok lags, use Safe.", 12f, muted)
            .apply { gravity = Gravity.CENTER }, row(top = 8))

        mainBtn = btn("Start clearing") { toggle() }
        root.addView(mainBtn, row(h = dp(56), top = 20))
        root.addView(tv("First, in TikTok: Profile, Reposts tab, open your first repost.", 13f, muted)
            .apply { gravity = Gravity.CENTER }, row(top = 14))

        // Advanced
        val adv = column().apply { visibility = View.GONE }
        fun field(key: String, def: String) = EditText(this).apply {
            setText(Prefs.raw(this@MainActivity, key, def)); setTextColor(white); textSize = 14f
        }
        removeEdit = field("remove", Prefs.DEF_REMOVE)
        shareEdit = field("share", Prefs.DEF_SHARE)
        dumpView = tv("", 10f, muted).apply { setTextIsSelectable(true); typeface = Typeface.MONOSPACE }
        adv.addView(tv("Remove-repost button names", 12f, muted)); adv.addView(removeEdit)
        adv.addView(tv("Share button names", 12f, muted)); adv.addView(shareEdit)
        adv.addView(btn("Capture TikTok screen in 6 seconds", surface) {
            val s = RepostCleanerService.instance
            if (s == null) Controller.update("Turn on the service first") else { s.dumpSoon(); openTikTok() }
        }, row(h = dp(48), top = 8))
        adv.addView(dumpView)
        root.addView(tv("Advanced", 14f, muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, dp(12))
            setOnClickListener { adv.visibility = if (adv.visibility == View.GONE) View.VISIBLE else View.GONE }
        })
        root.addView(adv)

        setContentView(ScrollView(this).apply { setBackgroundColor(bg); isFillViewport = true; addView(root) })
        paintSpeed()
    }

    private fun toggle() {
        if (Controller.running) { Controller.stop(); return }
        saveLabels()
        when {
            RepostCleanerService.instance == null -> Controller.update("Turn on the service first")
            tiktokIntent() == null -> Controller.update("TikTok is not installed")
            else -> { Controller.start(); openTikTok() }
        }
    }

    private fun paintSpeed() {
        val picked = Prefs.speed(this)
        speedChips.forEach { (s, v) ->
            v.background = rounded(if (s == picked) accent else 0, 20)
            v.setTextColor(if (s == picked) white else muted)
        }
    }

    private fun saveLabels() {
        Prefs.set(this, "remove", removeEdit.text.toString())
        Prefs.set(this, "share", shareEdit.text.toString())
    }

    override fun onResume() {
        super.onResume()
        Controller.listener = { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onPause() { saveLabels(); Controller.listener = null; super.onPause() }

    private fun refresh() {
        setup.visibility = if (RepostCleanerService.instance != null) View.GONE else View.VISIBLE
        countView.text = Controller.removed.toString()
        statusView.text = Controller.status
        dumpView.text = Controller.dump
        mainBtn.text = if (Controller.running) "Stop" else "Start clearing"
        mainBtn.background = rounded(if (Controller.running) danger else accent, 28)
    }

    private fun tiktokIntent(): Intent? = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
        .firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }

    private fun openTikTok() {
        tiktokIntent()?.let { startActivity(it) } ?: Controller.update("TikTok is not installed")
    }
}