package com.aksell.codradar.engine

import com.aksell.codradar.db.ServerRow
import com.aksell.codradar.ping.PingRound

/** Small pure decisions of the engine, kept here so they are unit-tested (v0.1.2). */
object Policy {
    /**
     * Port to store as a server's last port. The game probes match servers on UDP 7500 too, and
     * v0.1.1 let that overwrite the match port (bug #8): a probe never replaces a match server's port.
     */
    fun portToStore(eventPort: Int, isProbe: Boolean, existingRole: String?): Int? =
        if (isProbe && existingRole == ServerRow.ROLE_MATCH) null else eventPort

    /** Context of a passively observed game probe RTT: inside or outside a match session. */
    fun probeContext(matchSessionOpen: Boolean) = if (matchSessionOpen) PingRound.CTX_PASSIVE else PingRound.CTX_OUT
}
