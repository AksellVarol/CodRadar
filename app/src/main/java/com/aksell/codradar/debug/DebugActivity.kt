package com.aksell.codradar.debug

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.aksell.codradar.capture.CaptureService
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.engine.Bundled
import com.aksell.codradar.export.Exporter
import com.aksell.codradar.ping.PingScheduler
import com.aksell.codradar.widget.Widgets

/**
 * TEMPORARY plain debug screen for phase-1 testing only (Start/Stop, live text).
 * The real Persian glass UI is built only after Ali approves the mockups.
 */
class DebugActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var text: TextView
    private var pendingSave: (() -> Pair<String, String?>)? = null

    companion object {
        private const val REQ_VPN = 1
        private const val REQ_SAVE = 2
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 48, 24, 24) }
        fun row(vararg b: Pair<String, () -> Unit>) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            b.forEach { (label, f) ->
                addView(Button(this@DebugActivity).apply { text = label; isAllCaps = false; setOnClickListener { f() } },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        root.addView(row("Start" to { startCapture() }, "Stop" to { CaptureService.stop(this) }, "Ping now" to { pingNow() }))
        root.addView(row("Save DB CSV" to { saveDb() }, "Share DB CSV" to { shareDb() }, "Last match CSV" to { saveLastMatch() }))
        text = TextView(this).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }
        root.addView(ScrollView(this).apply { addView(text) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 9)
        Thread { Bundled.seed(this); Widgets.refresh(this) }.start()
    }

    override fun onResume() { super.onResume(); tick() }
    override fun onPause() { super.onPause(); ui.removeCallbacksAndMessages(null) }

    private fun startCapture() {
        val prep = VpnService.prepare(this)
        if (prep != null) startActivityForResult(prep, REQ_VPN) else CaptureService.start(this)
    }

    private fun pingNow() {
        Thread {
            val n = PingScheduler.pingAllOnce(this)
            runOnUiThread { Toast.makeText(this, "ping round: $n replied", Toast.LENGTH_SHORT).show() }
        }.start()
    }

    private fun saveDb() {
        pendingSave = { Exporter.databaseCsv(this) to null }
        startActivityForResult(Exporter.createDocumentIntent(Exporter.databaseFileName()), REQ_SAVE)
    }

    private fun shareDb() {
        Thread {
            val csv = Exporter.databaseCsv(this)
            runOnUiThread { startActivity(Exporter.shareIntent(this, Exporter.databaseFileName(), csv)) }
        }.start()
    }

    private fun saveLastMatch() {
        val m = CodDb.get(this).matches().firstOrNull()
        if (m == null) { Toast.makeText(this, "no match recorded yet", Toast.LENGTH_SHORT).show(); return }
        pendingSave = { (Exporter.matchCsv(this, m.id) ?: "") to null }
        startActivityForResult(Exporter.createDocumentIntent(Exporter.matchFileName(this, m.id)), REQ_SAVE)
    }

    @Deprecated("framework API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN && resultCode == RESULT_OK) CaptureService.start(this)
        if (requestCode == REQ_SAVE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val make = pendingSave ?: return
            Thread {
                val ok = Exporter.writeTo(this, uri, make().first)
                runOnUiThread { Toast.makeText(this, if (ok) "saved" else "save failed", Toast.LENGTH_SHORT).show() }
            }.start()
        }
    }

    private fun tick() {
        Thread {
            val s = render()
            runOnUiThread { text.text = s }
        }.start()
        ui.postDelayed({ tick() }, 1000)
    }

    private fun render(): String {
        val sb = StringBuilder()
        sb.append("capture: ").append(if (CaptureService.running) "RUNNING" else "stopped")
        CaptureService.lastError?.let { sb.append("  error: ").append(it) }
        sb.append('\n')
        val eng = CaptureService.engine
        eng?.lastStats?.let { sb.append("pkts=${it.totalPkts} openFlows=${it.openFlows} dropped=${it.droppedFlows}\n") }
        if (eng != null && CaptureService.running) sb.append(eng.debugText())
        val db = CodDb.get(this)
        sb.append("\n-- match servers --\n")
        db.servers(com.aksell.codradar.db.ServerRow.ROLE_MATCH).forEach {
            sb.append("${it.ip} ${it.city ?: "?"} ping=${it.lastPingMs?.let { p -> "%.0f".format(p) } ?: "-"} matches=${it.matchCount}\n")
        }
        val all = db.servers()
        sb.append("\nservers in DB: ${all.size}  matches: ${db.matches().size}\n")
        return sb.toString()
    }
}
