package com.aksell.codradar.shots

import android.app.Activity
import android.app.NotificationManager
import android.os.Bundle
import com.aksell.codradar.capture.CaptureService
import com.aksell.codradar.capture.NotifText
import com.aksell.codradar.db.CodDb
import com.aksell.codradar.ui.LivePing
import com.aksell.codradar.ui.Places

/**
 * CI-only: posts the real capture notification (CaptureService.notification + NotifText) for the
 * newest match in the database, as it looks while that match runs (CoD is not on the emulator,
 * so the VPN itself cannot start there). Extra "none" = the no-match text.
 */
class NotifShotActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val db = CodDb.get(this)
        val m = db.matches().firstOrNull()
        val live = if (intent.getBooleanExtra("none", false) || m == null) null else {
            val s = db.server(m.serverIp)
            val shown = LivePing.choose(true, db.passivePing(m.serverIp, m.startMs), db.recentPings(m.serverIp, 5).firstOrNull { it.rttMs != null })
            NotifText.Live(Places.flag(s?.country), Places.city(s?.city, s?.country, s?.locSource), m.serverIp, m.serverPort, false,
                shown, m.bytesOut, m.bytesIn)
        }
        getSystemService(NotificationManager::class.java).notify(1, CaptureService.notification(this, NotifText.expanded(live)))
        finish()
    }
}
