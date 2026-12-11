package app.clearreposts

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*

class MainActivity : android.app.Activity() {

    private lateinit var statusView: TextView
    private lateinit var countView: TextView
    private lateinit var dumpView: TextView
    private lateinit var removeEdit: EditText
    private lateinit var shareEdit: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, pad / 3, 0, pad / 3)
        }
        fun btn(s: String, f: () -> Unit) = Button(this).apply { text = s; setOnClickListener { f() } }

        root.addView(text("ClearReposts", 28f, true))
        root.addView(text(
            "1. Enable the accessibility service.\n" +
            "2. In TikTok: Profile → Reposts tab → tap your first reposted video.\n" +
            "3. Press Start. Keep the screen on and don't touch the phone.", 14f))

        root.addView(btn("1. Enable accessibility service") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        root.addView(btn("If blocked: open App info (⋮ → Allow restricted settings)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
        })
        root.addView(btn("3. Start clearing") {
            saveLabels()
            if (RepostCleanerService.instance == null) Controller.update("Enable the accessibility service first")
            else { Controller.start(); openTikTok() }
        })
        root.addView(btn("Stop") { Controller.stop() })
        countView = text("0 removed", 22f, true); statusView = text("Idle", 14f)
        root.addView(countView); root.addView(statusView)

        root.addView(text("Button labels (comma separated; match what TikTok shows)", 13f, true))
        removeEdit = EditText(this).apply { setText(Prefs.raw(this@MainActivity, "remove", Prefs.DEF_REMOVE)); hint = "Remove labels" }
        shareEdit = EditText(this).apply { setText(Prefs.raw(this@MainActivity, "share", Prefs.DEF_SHARE)); hint = "Share labels" }
        root.addView(text("Remove-repost button:", 12f)); root.addView(removeEdit)
        root.addView(text("Share button:", 12f)); root.addView(shareEdit)

        root.addView(text("If nothing happens: open a reposted video's Share sheet in TikTok, then use Dump to see the exact button names.", 12f))
        root.addView(btn("Dump TikTok screen (6s delay)") {
            val s = RepostCleanerService.instance
            if (s == null) Controller.update("Enable the accessibility service first")
            else { s.dumpSoon(); openTikTok() }
        })
        dumpView = text("", 11f).apply { setTextIsSelectable(true); typeface = android.graphics.Typeface.MONOSPACE }
        root.addView(dumpView)

        setContentView(ScrollView(this).apply { addView(root) })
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
        countView.text = "${Controller.removed} removed"
        statusView.text = Controller.status
        dumpView.text = Controller.dump
    }

    private fun openTikTok() {
        for (p in listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"))
            packageManager.getLaunchIntentForPackage(p)?.let { startActivity(it); return }
        Controller.update("TikTok not installed")
    }
}
