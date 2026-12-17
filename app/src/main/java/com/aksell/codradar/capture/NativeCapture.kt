package com.aksell.codradar.capture

import android.net.VpnService

/** JNI bridge to libcodradar.so (app/src/main/cpp/capture.c). */
object NativeCapture {
    init { System.loadLibrary("codradar") }

    /** Runs the packet loop on the calling thread until [nativeStop]. Returns 0 on clean exit. */
    @JvmStatic external fun nativeRun(service: VpnService, tunFd: Int, vpnDns: String, dnsServer: String, mtu: Int): Int

    @JvmStatic external fun nativeStop()

    /** Updates the real DNS server the virtual DNS forwards to (network change). */
    @JvmStatic external fun nativeSetDnsServer(dns: String)

    /** Text dump of changed flows, gap events, new DNS names and stats (see cr_flows.h). */
    @JvmStatic external fun nativeDump(): String
}
