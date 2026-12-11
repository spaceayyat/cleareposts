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

    private val bg = 0xFF0F0F1A.toInt()
    private val card = 0xFF1A1A2E.toInt()
    private val accent = 0xFF6D4AFF.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val muted = 0xFF9A9AB5.toInt()
    private val good = 0xFF3DDC84.toInt()
    private val bad = 0xFFFF5A7A.toInt()

    private lateinit var enabledView: TextView
    private lateinit var countView: TextView
    private lateinit var statusView: TextView
    private lateinit var mainBtn: Button
    private lateinit var dumpView: TextView
    private lateinit var removeEdit: EditText
    private lateinit var shareEdit: EditText

    private fun dp(i: Int) = (i * resources.displayMetrics.density).toInt()
    private fun rounded(c: Int, r: Int = 16) = GradientDrawable().apply { setColor(c); cornerRadius = dp(r).toFloat() }

    private fun tv(s: String, size: Float, color: Int = white, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun cardView(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(card)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
        views.forEach { addView(it) }
    }

    private fun btn(label: String, filled: Boolean = true, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 15f
        setTextColor(if (filled) white else accent)
        background = if (filled) rounded(accent, 14) else rounded(0x00000000, 14)
        stateListAnimator = null
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) }
    }

    private fun space(h: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(h)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(18), dp(44), dp(18), dp(24))
        }

        root.addView(tv("ClearReposts", 30f, white, true))
        root.addView(tv("Remove your TikTok reposts automatically", 14f, muted))
        root.addView(space(20))

        // Step 1
        enabledView = tv("", 14f, bad, true)
        root.addView(cardView(
            tv("1  Enable the service", 17f, white, true),
            enabledView,
            btn("Open accessibility settings") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            btn("Toggle greyed out? Open App info", false) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            },
            tv("App info → ⋮ (top right) → Allow restricted settings", 12f, muted)
        ))

        // Step 2
        root.addView(cardView(
            tv("2  Open your reposts in TikTok", 17f, white, true),
            tv("Profile → Reposts tab → tap your first reposted video. Then come back and press Start.", 14f, muted)
        ))

        // Step 3
        countView = tv("0 removed", 28f, white, true)
        statusView = tv("Idle", 13f, muted)
        mainBtn = btn("Start clearing") {
            if (Controller.running) Controller.stop()
            else {
                saveLabels()
                if (RepostCleanerService.instance == null) Controller.update("Enable the service first (step 1)")
                else { Controller.start(); openTikTok() }
            }
        }
        root.addView(cardView(tv("3  Clear", 17f, white, true), space(6), countView, statusView, mainBtn))

        // Advanced
        val adv = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        removeEdit = EditText(this).apply { setText(Prefs.raw(this@MainActivity, "remove", Prefs.DEF_REMOVE)); setTextColor(white); setHintTextColor(muted) }
        shareEdit = EditText(this).apply { setText(Prefs.raw(this@MainActivity, "share", Prefs.DEF_SHARE)); setTextColor(white); setHintTextColor(muted) }
        dumpView = tv("", 10f, muted).apply { setTextIsSelectable(true); typeface = Typeface.MONOSPACE }
        adv.addView(tv("Remove-repost button label(s)", 12f, muted)); adv.addView(removeEdit)
        adv.addView(tv("Share button label(s)", 12f, muted)); adv.addView(shareEdit)
        adv.addView(btn("Dump TikTok screen (6s delay)", false) {
            val s = RepostCleanerService.instance
            if (s == null) Controller.update("Enable the service first (step 1)") else { s.dumpSoon(); openTikTok() }
        })
        adv.addView(dumpView)
        val advToggle = tv("Advanced ▾", 14f, accent, true).apply {
            setPadding(0, dp(6), 0, dp(6))
            setOnClickListener {
                val open = adv.visibility == View.VISIBLE
                adv.visibility = if (open) View.GONE else View.VISIBLE
                text = if (open) "Advanced ▾" else "Advanced ▴"
            }
        }
        root.addView(advToggle)
        root.addView(adv)

        setContentView(ScrollView(this).apply { setBackgroundColor(bg); addView(root) })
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
        val on = RepostCleanerService.instance != null
        enabledView.text = if (on) "● Service enabled" else "● Not enabled yet"
        enabledView.setTextColor(if (on) good else bad)
        countView.text = "${Controller.removed} removed"
        statusView.text = Controller.status
        dumpView.text = Controller.dump
        mainBtn.text = if (Controller.running) "Stop" else "Start clearing"
        mainBtn.background = rounded(if (Controller.running) bad else accent, 14)
    }

    private fun openTikTok() {
        for (p in listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"))
            packageManager.getLaunchIntentForPackage(p)?.let { startActivity(it); return }
        Controller.update("TikTok not installed")
    }
}
