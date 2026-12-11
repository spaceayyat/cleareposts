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
    private lateinit var progressView: TextView
    private lateinit var statusView: TextView
    private lateinit var mainBtn: Button
    private lateinit var dumpView: TextView
    private lateinit var perfView: TextView
    private lateinit var removeEdit: EditText
    private lateinit var shareEdit: EditText
    private val speedChips = mutableMapOf<Speed, TextView>()

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row(width: Int = -1, height: Int = -2, top: Int = 0) =
        LinearLayout.LayoutParams(width, height).apply { topMargin = dp(top) }

    private fun tv(textValue: String, size: Float, color: Int = white, medium: Boolean = false) =
        TextView(this).apply {
            text = textValue
            textSize = size
            setTextColor(color)
            if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    private fun btn(label: String, fill: Int = accent, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            setTextColor(white)
            background = rounded(fill, 28)
            stateListAnimator = null
            setOnClickListener { onClick() }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = column().apply { setPadding(dp(24), dp(32), dp(24), dp(24)) }
        root.addView(tv("ClearReposts", 20f, white, true))

        setup = column().apply {
            background = rounded(surface, 20)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        setup.addView(tv("Enable the accessibility service", 17f, white, true))
        setup.addView(
            tv("ClearReposts reads TikTok's visible controls so it can find Share, Remove repost and the video viewer's scroll area.", 14f, muted),
            row(top = 4)
        )
        setup.addView(btn("Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, row(height = dp(48), top = 14))
        setup.addView(tv("If Android blocks the switch: App info → ⋮ → Allow restricted settings.", 13f, muted).apply {
            setPadding(0, dp(12), 0, 0)
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })
        root.addView(setup, row(top = 20))

        countView = tv("0", 76f, white).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        root.addView(countView, row(top = 30))
        root.addView(tv("reposts removed", 15f, muted).apply { gravity = Gravity.CENTER }, row())
        progressView = tv("0 videos checked • 0 skipped", 13f, muted).apply { gravity = Gravity.CENTER }
        root.addView(progressView, row(top = 8))
        statusView = tv("Ready", 14f, muted).apply { gravity = Gravity.CENTER }
        root.addView(statusView, row(top = 12))

        val speeds = LinearLayout(this).apply {
            background = rounded(surface, 24)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        Speed.values().forEach { speed ->
            val chip = tv(speed.label, 14f, muted, true).apply {
                gravity = Gravity.CENTER
                setOnClickListener {
                    Prefs.set(this@MainActivity, "speed", speed.name)
                    paintSpeed()
                }
            }
            speedChips[speed] = chip
            speeds.addView(chip, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        root.addView(speeds, row(top = 24))
        root.addView(
            tv("Turbo uses a quick tap-confirm-scroll sequence. Switch to Fast or Safe if your phone struggles to keep up.", 12f, muted)
                .apply { gravity = Gravity.CENTER },
            row(top = 8)
        )

        mainBtn = btn("Start clearing") { toggle() }
        root.addView(mainBtn, row(height = dp(56), top = 18))

        val guide = column().apply {
            background = rounded(surface, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        guide.addView(tv("Where to start", 15f, white, true))
        guide.addView(tv("1. Open TikTok → Profile → Reposts.\n2. Open the first repost so the video fills the screen.\n3. Return here and tap Start clearing.\n\nThe scanner opens Share, taps Remove repost, accepts a confirmation if TikTok shows one, then quickly swipes to the next video.", 13f, muted), row(top = 8))
        root.addView(guide, row(top = 18))

        val adv = column().apply { visibility = View.GONE }
        fun field(key: String, default: String) = EditText(this).apply {
            setText(Prefs.raw(this@MainActivity, key, default))
            setTextColor(white)
            textSize = 14f
            hint = "Comma-separated button labels"
        }
        removeEdit = field("remove", Prefs.DEF_REMOVE)
        shareEdit = field("share", Prefs.DEF_SHARE)
        adv.addView(tv("Remove-repost labels", 12f, muted))
        adv.addView(removeEdit)
        adv.addView(tv("Share labels", 12f, muted))
        adv.addView(shareEdit)
        dumpView = tv("", 10f, muted).apply { setTextIsSelectable(true); typeface = Typeface.MONOSPACE }
        adv.addView(btn("Capture TikTok controls in 6 seconds", surface) {
            val service = RepostCleanerService.instance
            if (service == null) Controller.update("Enable the service first")
            else {
                service.dumpSoon()
                openTikTok()
            }
        }, row(height = dp(48), top = 8))
        perfView = tv("", 11f, muted)
        adv.addView(perfView, row(top = 10))
        adv.addView(dumpView)
        root.addView(tv("Advanced detection settings", 14f, muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(26), 0, dp(12))
            setOnClickListener {
                adv.visibility = if (adv.visibility == View.GONE) View.VISIBLE else View.GONE
            }
        })
        root.addView(adv)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(root)
        })
        paintSpeed()
    }

    private fun toggle() {
        if (Controller.running) {
            Controller.stop("Cancelled by you. Removed ${Controller.removed}.")
            return
        }
        saveLabels()
        when {
            RepostCleanerService.instance == null -> Controller.update("Enable the accessibility service first")
            tiktokIntent() == null -> Controller.update("TikTok is not installed")
            else -> {
                Controller.start()
                openTikTok()
            }
        }
    }

    private fun paintSpeed() {
        val selected = Prefs.speed(this)
        speedChips.forEach { (speed, view) ->
            view.background = rounded(if (speed == selected) accent else 0, 20)
            view.setTextColor(if (speed == selected) white else muted)
        }
    }

    private fun saveLabels() {
        if (::removeEdit.isInitialized) Prefs.set(this, "remove", removeEdit.text.toString())
        if (::shareEdit.isInitialized) Prefs.set(this, "share", shareEdit.text.toString())
    }

    override fun onResume() {
        super.onResume()
        Controller.listener = { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onPause() {
        saveLabels()
        Controller.listener = null
        super.onPause()
    }

    private fun refresh() {
        if (!::setup.isInitialized) return
        setup.visibility = if (RepostCleanerService.instance != null) View.GONE else View.VISIBLE
        countView.text = Controller.removed.toString()
        progressView.text = "${Controller.processed} videos checked • ${Controller.skipped} skipped"
        statusView.text = Controller.status
        mainBtn.text = if (Controller.running) "Cancel scanning" else "Start clearing"
        mainBtn.background = rounded(if (Controller.running) danger else accent, 28)
        if (::dumpView.isInitialized) dumpView.text = Controller.dump
        if (::perfView.isInitialized) perfView.text = Controller.perf
    }

    private fun tiktokIntent(): Intent? =
        listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
            .firstNotNullOfOrNull { packageManager.getLaunchIntentForPackage(it) }

    private fun openTikTok() {
        tiktokIntent()?.let { startActivity(it) } ?: Controller.update("TikTok is not installed")
    }
}
