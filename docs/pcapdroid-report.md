# PCAPdroid study → design for Ali's CoD-only server finder (Kotlin, zero deps)

Source studied: `/workspace/work/pcapdroid-src` (shallow clone of github.com/emanuele-f/PCAPdroid, master, Dec 2026) and zdtun cloned into `/workspace/work/pcapdroid-src/submodules/zdtun-src` (github.com/emanuele-f/zdtun). Both GPL-3. **Nothing below copies code**; it describes mechanisms (ideas/APIs are not copyrightable) so we can write our own implementation. Java paths are relative to `app/src/main/java/com/emanuelef/remote_capture/`, native to `app/src/main/jni/`.

---

## 1. How capture works

### Java side – `CaptureService.java` (extends `VpnService`)
- Constants: `VPN_MTU = 10000` (l.108), `VPN_IP_ADDRESS = "10.215.173.1"` (l.181), `VPN_VIRTUAL_DNS_SERVER = "10.215.173.2"` (l.187), IPv6 `fd00:2:fd00:1:fd00:1:fd00:1`.
- Builder setup (l.493–559):
  - `setMtu(10000)`, `setMetered(false)` (Q+).
  - IPv4: `addAddress(10.215.173.1, 30)`, routes `0.0.0.0/1` + `128.0.0.0/1` (= everything, but more specific than the default route), `addDnsServer(10.215.173.2)` – a *virtual* DNS IP inside the tun so DNS queries are visible.
  - IPv6 (optional): address /128, routes `2000::/3` and `fc00::/7`, DNS server from prefs.
  - Per-app: if an app filter is set → `addAllowedApplication(pkg)` for each (comment notes routing is really per-UID). Otherwise `addDisallowedApplication` for exception list. (Allowed and Disallowed can't be mixed.)
  - `setSession(...).establish()` → `ParcelFileDescriptor`; its int fd is passed to native `runPacketLoop(fd, this, sdk)` (l.1299) running on a dedicated thread.
- `protect(int socket)` override (l.1582) – no-op in root mode, else `super.protect`. Called from native for every socket zdtun opens.
- `getUidQ(...)` (l.1592) → `ConnectivityManager.getConnectionOwnerUid(proto, local, remote)`.
- Always-on detection `isAlwaysOnVpnDetected()` (l.237: `isAlwaysOn()` on Q+, else `Settings.Secure "always_on_vpn_app"`), `isLockdownVPN()` (l.975), `onRevoke()` (l.646). `VpnReconnectService.java` restarts after another VPN steals the slot. `UnderlyingNetworkTracker.java` follows network changes to keep the *system* DNS server current.
- Manifest: service with `android.permission.BIND_VPN_SERVICE`, intent action `android.net.VpnService`, `foregroundServiceType="specialUse"`.

### Native side – `core/capture_vpn.c` `run_vpn()` (l.416–669)
- Creates a zdtun instance with callbacks: `send_client = remote2vpn` (writes reply packets to tunfd with `write()`), `on_socket_open = protectSocketCallback` (JNI → `CaptureService.protect`), `on_connection_open = handle_new_connection`, `on_connection_close = connection_closed`, `account_packet = update_conn_status`.
- Loop: `zdtun_fds()` builds an fd_set (tun fd + all per-connection sockets) → `select()` with 250 ms timeout (`SELECT_TIMEOUT_MS`, `core/pcapdroid.h`) →
  - tun readable: `read(tunfd)` → `zdtun_parse_pkt` → drop IP fragments → drop TCP/853 to the virtual DNS (stops Android Private-DNS/DoT spam, l.515) → `zdtun_lookup(tuple, create)` → DNS handling (`check_dns_req_allowed`: if dst is the virtual DNS, **DNAT** to the real system DNS with `zdtun_conn_dnat`) → DPI/accounting → `zdtun_forward()`.
  - socket readable: `zdtun_handle_fd()` → reads from real socket, builds IP packet, `remote2vpn` writes it to tun.
  - housekeeping (`pd_housekeeping`) every loop; `zdtun_purge_expired` every 5 s.
- Connections are batched to Java every 1 s (`CONNECTION_DUMP_UPDATE_FREQUENCY_MS 1000`, `jni_impl.c sendConnectionsDump` → `CaptureService.updateConnections(ConnectionDescriptor[], ConnectionUpdate[])`).

### zdtun (`submodules/zdtun-src/zdtun.c`) – the forwarding "NAT"
- Not a real TCP/IP stack: it terminates the app's connection at the tun and re-originates it with ordinary OS sockets (README: "implements parts of a TCP/IP stack… does not implement retransmission, provided by the TCP sockets used internally").
- **TCP** (`handle_tcp_fwd` l.1394): on SYN opens a non-blocking `SOCK_STREAM` socket (protected), `connect()`; tracks `client_seq`/`zdtun_seq` (starts 0x77EB77EB), MSS and window-scale from the client options; sends SYN-ACK (`send_syn_ack`) once the real connect succeeds; data from client → `send()` on socket (queued if EAGAIN, `enqueue_tcp_data`); data from socket → segmented into MSS packets with ACK flag; window management (`update_tcp_window`) pauses reading from the socket when the client window is 0; FIN/RST handling; out-of-sequence client segments are dropped and re-ACKed (client retransmits). Timeout 60 s idle.
- **UDP** (`handle_udp_fwd` l.1697, `bind_and_connect_udp` l.1616): one `SOCK_DGRAM` socket per 5-tuple, protected, bound and `connect()`ed to the destination. It keeps a `udp_mapping` so the same client source port reuses the same local port (endpoint-independent mapping → STUN/NAT traversal work). Replies `recv()` → wrapped into IP+UDP with checksums → tun. Timeout 30 s idle. Broadcast/multicast handled specially.
- **ICMP echo** (`handle_icmp_fwd` l.1788): unprivileged `SOCK_DGRAM, IPPROTO_ICMP` socket (no root needed). Timeout 5 s.
- DNS: `check_dns_request`/`check_dns_purge` close the UDP conn as soon as the DNS reply arrives (saves sockets).
- Socket count is bounded by `FD_SETSIZE` (1024; `getFdSetSize()` check l.1295) – purge drops oldest when needed.

### Native vs Java/Kotlin
| Native C (JNI `libcapture`) | Java |
|---|---|
| tun loop, zdtun forwarding, packet parsing, checksums, nDPI DPI (`submodules/nDPI`), DNS/IP cache, blacklists, PCAP/PCAPNG writing, root `pcapd` daemon (libpcap) | VpnService setup, protect(), getConnectionOwnerUid, UI, ConnectionsRegister, geolocation (MaxMind reader on db-ip lite DBs), app resolution |

---

## 2. UID mapping and connection fields

- `common/uid_resolver.c` `get_uid()`: if SDK > 28 (Android 10/Q+) → JNI `getUidQ` → `ConnectivityManager.getConnectionOwnerUid()` (only works for the *active VPN app*, TCP/UDP only). Else `get_uid_slow()` parses `/proc/net/{tcp,tcp6,udp,udp6,icmp}` matching hex src/dst (tries v4, then v4-mapped v6). Results cached in `common/uid_lru.c`. Root mode uses netlink `SOCK_DIAG_BY_FAMILY` (`pcapd/nl_utils.c` `diag_uid_lookup`/`nl_get_uid`).
- Per-connection native struct `pd_conn_t` (`core/pcapdroid.h`) → Java `model/ConnectionDescriptor.java` fields: `ipver, ipproto, src_ip, dst_ip, src_port, dst_port, local_port, first_seen, last_seen, sent_bytes, rcvd_bytes, sent_pkts, rcvd_pkts, payload_length, info, url, l7proto, uid, status, error, country, asn`.
  - **Bytes/Pkts**: `pd_account_stats()` (`core/pcapdroid.c` l.1457): +1 pkt and +IP-packet length to sent or rcvd (so bytes include IP+L4 headers).
  - **FirstSeen/LastSeen**: `pd_process_packet()` l.1422: `last_seen = pkt ms`, `first_seen` set once.
  - **Status**: zdtun conn status (`CONN_STATUS_NEW/CONNECTING/CONNECTED/CLOSED/ERROR/SOCKET_ERROR/CLIENT_ERROR/RESET/UNREACHABLE`, `ConnectionDescriptor` l.59) mapped to UI `Status.ACTIVE/CLOSED/UNREACHABLE/ERROR` in `getStatus()` (l.275). UDP is "closed" when its idle timer (30 s) expires.
  - **Info**: (a) at creation `pd_new_connection()` l.620 looks up dst IP in the DNS cache `ip_lru` (filled by `process_dns_reply()` l.913, which walks DNS answers for A/AAAA records and maps IP→query name); (b) nDPI (`perform_dpi()`, max 12 packets `MAX_DPI_PACKETS`) yields `host_server_name` = DNS query name / TLS SNI / HTTP Host / QUIC SNI (`process_ndpi_data()` l.749, ignores numeric hosts). l7proto from nDPI.
  - Country/ASN: `Geolocation.java` with db-ip lite MMDB (`dbip_country_lite.mmdb`, `dbip_asn_lite.mmdb`), downloaded on demand (`GeoDbUpdater.java`). Country level only – **no city**.

---

## 3. Root vs non-root, and limits

- **Non-root (VPN mode)**: everything above. Adds a userspace hop; per-app filter via Allowed apps.
- **Root mode**: `core/capture_pcap.c` starts `pcapd` via `su` (`pcapd/pcapd.c`) which opens libpcap on the real interfaces and streams packets over a UNIX socket; UID via netlink sock_diag. No VPN, no forwarding, **zero added latency**, coexists with another VPN. Requires root – probably not available on Ali's phone (to confirm).
- **Only one VPN at a time** (non-root): starting ours revokes any other VPN (its `onRevoke` fires) and vice versa. Ali's observed workflow (Germany VPN at login, then off) means: he must turn the other VPN off, then start our capture. Our capture switches CoD's network → CoD sees a network change; start capture **before** entering matchmaking, never mid-match (would force a reconnect, like the 0-reply flow seen in capture 3).
- **Always-on VPN**: PCAPdroid supports being always-on (`isAlwaysOn()`, `VpnReconnectService`). For us: possible (auto-start at boot, survives), but "Block connections without VPN" (lockdown) is a trap – if our service dies, CoD (and with lockdown, possibly everything) loses internet. Recommend: no lockdown; a Quick-Settings tile / notification toggle instead.
- **Battery**: PCAPdroid's select loop wakes ≥ every 250 ms plus 1 s UI batches; its cost is mostly DPI/PCAP. Ours: threads blocked in `read()`/`select()` cost ~nothing idle; during a match ~30–60 pkt/s each way → negligible CPU. A foreground notification is mandatory.
- **Latency for UDP game traffic**: path = app → tun → our read → `send()` on protected socket (and back). Typical added ~0.1–1 ms on a modern phone; the risk is **jitter** (scheduling under thermal/power-saving, GC pauses in Kotlin, a busy loop doing UI work). Mitigations: dedicated high-priority threads (`Process.setThreadPriority(-8…-16)`), preallocated buffers (no per-packet allocation), never touch disk/UI from the packet threads, publish stats via a lock-free snapshot every 1 s.

---

## 4. Pure-Kotlin minimal version – feasibility & design

**Feasible.** CoD is ~20 KB/s, ~30–60 pps each way during a match; even a naive Kotlin loop handles thousands of pps. The hard part is TCP, not speed.

Key fact: `addAllowedApplication(CoD)` routes **all** of CoD's traffic (UDP, TCP lobby/HTTPS, DNS) into the tun; a VPN routes by IP prefix, never by protocol, so "UDP only" is impossible. Anything we don't forward breaks the game. Options for TCP:

- **A. Kernel-TCP redirect trick (recommended).** Don't write a TCP stack. Add *our own package* to the allowed list too (`addAllowedApplication(self)`), run a local `ServerSocket` bound to the tun address (e.g. 10.111.0.1:P). For a CoD TCP packet `10.111.0.1:a → D:d`: store `nat[a] = (D,d)`, rewrite to `src=D:a → dst=10.111.0.1:P`, fix IP+TCP checksums, write back to tun → kernel delivers it to our ServerSocket. Our server's reply packets (`10.111.0.1:P → D:a`) come back into the tun (our UID is routed there); rewrite to `src=D:d → dst=10.111.0.1:a` and write back → CoD's socket gets it. On `accept()` the peer port `a` gives the original `D:d`; open a `Socket`, `protect()` it, connect, and pump bytes both ways (2 threads or NIO). Kernel does handshake, retransmission, windows. Bonus: the first client bytes give us TLS SNI for free. ~400–500 LOC. Prototype risk: low-medium (well-known technique used by several open-source Android proxies; must check on Ali's Android version).
  - Consequence: our own app's other sockets (geo lookup, ping) are now inside the VPN too → bind them to the underlying network (`Network.bindSocket(...)` / `Network.openConnection(url)`, network chosen via `NetworkCapabilities` without `TRANSPORT_VPN`) or `protect()` them.
- **B. Mini TCP stack in Kotlin like zdtun.** ~1 500 LOC of seq/ack/window/FIN/RST logic, many edge cases. Not worth it.
- **C. Prefix-limited routing.** Route only game-server prefixes (`addRoute` for Tencent/Zenlayer ranges, or Android 13+ `excludeRoute`), so lobby/HTTPS/DNS mostly bypass. Lower overhead, but we'd miss new servers outside the list, lose DNS names, and TCP can still hit those prefixes (still need A). Keep as an optional "low-impact mode", not the default.

**UDP**: per-flow `DatagramChannel` (protected, connected to D:d), one NIO `Selector` thread for replies; keep a `srcPort → localPort` mapping so the game keeps a stable external port across re-creation (zdtun's idea). Idle timeout 60 s (game flows are continuous; probes short). Build IPv4+UDP headers with checksums ourselves.

**DNS**: `addDnsServer(10.111.0.2)` virtual; UDP/53 to it forwarded to the real system DNS (from `LinkProperties` of the underlying network; fallback 1.1.1.1/8.8.8.8 – note Iran filtering, keep system DNS first). Parse answers → `ip → hostname` cache. Silently drop TCP/853 to the virtual DNS so Private-DNS falls back to plaintext.

**IPv6**: Iranian mobile networks are mostly v4. Simplest: v4 only; if CoD tries v6 with no v6 route in the VPN it fails over to v4. Optionally add a v6 address + route and reply ICMPv6 unreachable.

**ICMP from CoD**: ignore/drop (game doesn't need it).

**MTU**: 1500 (or 1400) – simpler than PCAPdroid's 10000 and avoids oversized packets on the redirect path.

**Threads**: (1) tun reader (blocking `FileInputStream.read` on the tun fd – Java can't `select()` a tun fd), (2) UDP selector, (3) TCP relay (NIO or thread-per-connection; CoD opens few TCP conns), (4) 1 Hz stats/classifier + pinger on a scheduler. Tun writes through one synchronized `FileOutputStream`.

**UID**: with only CoD (+ self) allowed, every packet not from our proxy port is CoD's; `getConnectionOwnerUid` (Q+) can double-check but isn't needed.

**Size/effort estimate** (Kotlin, platform APIs + `org.json` which is part of Android, no AndroidX):
| Part | LOC |
|---|---|
| VpnService, foreground notif, tile, start/stop | 250 |
| IPv4/UDP/TCP parse/build/checksum | 300 |
| UDP NAT forwarding | 300 |
| TCP redirect + relay + SNI parse | 450 |
| DNS forward + parse | 150 |
| Flow table, classifier, server list store (JSON) | 400 |
| ICMP pinger + geo (offline table + optional online) | 300 |
| UI (Persian, RTL, plain Views/Canvas) | 800 |
| **Total** | **~3 000** |
Roughly 3–5 focused build sessions + on-device testing; the TCP redirect and the "does the game stay stable" match tests are the gating risks.

**Main risks**: (1) TCP redirect behaviour on Ali's Android/OEM (test first with a 1-screen prototype); (2) added jitter → Ali feels it in-game (measure: compare in-game ping with/without capture); (3) one-VPN limit vs his VPN-at-login habit; (4) Android 14/15 foreground-service rules (`specialUse` type + Play-less sideload is fine); (5) game anti-cheat seeing a VPN – PCAPdroid captures work today, so low risk.

---

## 5. Classification rules for CoD flows (from our captures)

Flow key = (proto, dstIP, dstPort, srcPort). Evaluate every 1 s. Proposed rules, first match wins:

| Class | Rule |
|---|---|
| **DNS** | UDP/53 to virtual DNS. Store names; names matching `*.codmwest.com`, `*.codm.activision.com`, `*.activision.com` tag their IPs as CoD infrastructure. |
| **Lobby** | TCP dst port 65010, or SNI/DNS name `*.lobby2.west.codm.activision.com` (e.g. `usalive.lobby2.west…`). Record which lobby region (`usalive` etc.) – useful hint of the assigned pool. |
| **Voice** | UDP to `49.51.0.0/16`, dst port 20000–20002. Never a match server. |
| **Region probe** | UDP dst port **7500**; short (≤ 10 pkts each way, ≤ 5 s active), usually a burst to many IPs within ~10 s before matchmaking. Auto-add IP to the server list as "probe-seen". Record **probe RTT** = time from first outbound packet to first inbound packet (that is the game's own region ping). |
| **Match server – candidate** | UDP, dst port 7700–8300 (seen 7867–8145), not voice, rate ≥ 15 pkt/s **both** directions for ≥ 10 s, ≥ 100 KB total. |
| **Match server – confirmed** | candidate sustained ≥ 30 s and ≥ 300 KB (≈ 20 KB/s ×15 s margin) with replies flowing. Add to "my match servers" with start time, duration, bytes, reconnect count. |
| **Failed match attempt** | candidate-port UDP with ≥ 30 pkts sent and 0 received within 10 s (like capture 3, 19:21:00). Show as warning, don't add as server. |
| **Reconnect** | a new confirmed/candidate flow to the **same** server IP (or same /24) within 2 min of the previous one ending → reconnect count++ (captures showed 3–9 per match). |
| Other | everything else: ignore (keep totals only). |

Robustness notes:
- Don't rely only on the port range; the primary signal is sustained bidirectional rate. Port range + ASN raise confidence. If a high-rate UDP flow is outside 7700–8300, still flag as "probable match server" (game may change ports).
- ASN check offline: bundle a small prefix table for AS132203 (Tencent) and AS21859 (Zenlayer) built once from BGP data + our 122 IPs' /24s; unknown ASN lowers confidence but doesn't block.
- Ignore the first 3 s of each flow for rate (startup bursts); use a 10 s sliding window.
- A server IP is "known location" if in `codm_servers.json`; otherwise /24-match inherits location (marked inferred); otherwise geo lookup (below).

---

## 6. Showing ping & location

- **ICMP in pure Kotlin, no `ping` binary, no root**: `android.system.Os.socket(AF_INET, SOCK_DGRAM, IPPROTO_ICMP)` (Android's `ping_group_range` allows apps), then `underlyingNetwork.bindSocket(fd)` so it bypasses our VPN, `Os.sendto` echo request, `Os.poll` + `Os.recvfrom` for the reply, timestamp with `SystemClock.elapsedRealtimeNanos`. Same mechanism zdtun uses for ICMP. Servers answered ICMP in our Globalping checks. Fallback: exec `/system/bin/ping -c 1 -W 1 ip` (but it can't be bound to the underlying network if our UID is in the VPN – it would loop through our tun; acceptable only if we forward ICMP, so prefer the Os-socket method).
- **TCP-connect RTT**: servers expose no known TCP port → not useful.
- **UDP RTT**: the 7500 probe RTT (passive, above) is the best UDP measure and costs nothing. Replaying a captured 7500 probe payload from our own socket could give UDP RTT on demand, but the payload may be session-bound – optional experiment only.
- **Passive RTT from match traffic**: the game's UDP is continuous in both directions with no visible request/response pairing (payload is proprietary/encrypted), so it can't be measured reliably passively. Instead show: live ICMP ping to the active match server every 1–2 s while the flow is active (tiny load), plus jitter/loss, plus "replies stopped" detection (gap > 1 s in inbound packets = lag spike) – the inbound-gap metric is passive and valuable for Ali's "drops".
- **Location offline**: bundle `/workspace/work/codm_servers.json` (20 locations, 122 IPs) as an asset → exact IP → city; /24 prefix → inferred city; else optional online lookup via the underlying network (e.g. ip-api.com JSON, free, no key, 45 req/min, HTTP only) cached forever in the app's JSON store. Note: geo DBs can mislabel Zenlayer/Tencent IPs; RTT sanity check (e.g. "Chicago" at 40 ms from Tehran is impossible) can flag mistakes. PCAPdroid's db-ip lite is country-only, so not enough for us anyway.

---

## Recommended architecture (summary)
VpnService (allowed apps = CoD + our own app, IPv4 /32-ish tun 10.111.0.1, routes 0/1+128/1, virtual DNS 10.111.0.2, MTU 1500) → Kotlin tun reader → UDP NAT via protected DatagramChannels + TCP via kernel redirect to local ServerSocket relay → flow table → 1 Hz classifier → server list (JSON, bundled 122 IPs) → ICMP pinger bound to underlying network → Persian RTL UI showing current match server, city, live ping/jitter/drops, probe RTTs per region, history.

## Decisions for Ali
1. Is the phone rooted? (Root = zero-latency libpcap-style capture is possible; otherwise VPN mode.) Android version?
2. OK that capture must be started before matchmaking and that his other VPN can't run at the same time?
3. Allow optional online geo lookup (ip-api) for unknown servers, or offline only?
4. Auto-start: Quick-Settings tile / notification button (recommended) vs always-on VPN.
5. App name and Persian mockup approval (pending from earlier).
