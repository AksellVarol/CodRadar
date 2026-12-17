# CodRadar phase 1: engine (v0.1.0)

Phase 1 is the capture and analysis engine plus a **temporary** debug screen and widget layout.
The real Persian glass UI is built only after Ali approves the mockups (`design/`).

## How it works

| Part | Where | Notes |
|---|---|---|
| VpnService | `capture/CaptureService.kt` | captures only `com.activision.callofduty.shooter` (`addAllowedApplication`); tun 10.215.173.1/30, routes 0/1 + 128/1, virtual DNS 10.215.173.2, MTU 1500, IPv4 only. Foreground service type `specialUse`. CodRadar's own sockets (ping, geo) stay outside the tunnel. |
| Native loop (C, NDK) | `cpp/capture.c` | zdtun forwards UDP/TCP/ICMP over `protect()`ed sockets (zdtun vendored, LGPL-3); select loop adapted from PCAPdroid. DNS to the virtual DNS is DNAT-ed to the real network's DNS; replies are parsed (`cr_dns.c`) into an IP → hostname cache. |
| Flow stats | `cpp/cr_flows.c` | per flow: bytes/packets both ways, first/last seen, first out/in, last in, max inbound gap, ports, hostname. Inbound silences ≥ 300 ms while the game keeps sending become gap events. Kotlin polls a text dump once per second. |
| Classifier | `engine/Classifier.kt` | DNS / lobby (TCP 65010) / voice (49.51.x UDP 20000-20002) / region probe (UDP 7500, RTT) / match candidate (≥ 15 pkt/s both ways for 10 s and ≥ 100 KB) / confirmed (30 s, ≥ 300 KB) / failed attempt (≥ 30 sent, 0 back). Ports 7700–8300 and Tencent AS132203 / Zenlayer AS21859 only raise confidence. Reconnect = new flow to the same IP or /24 while the match is open; a match ends after 2 min without packets. Gaps on the match flow: < 3 s = `lag_spike`, ≥ 3 s = `gap`. |
| Location | `geo/` | bundled `codm_servers.json` (exact) → same /24 (inferred) → cached ip-api.com answer → online lookup (HTTP, ≥ 1.5 s apart). |
| Ping | `ping/` | unprivileged ICMP socket bound to the non-VPN network: every match server each 60 s, the live match server every 2 s; also one round per widget update (30 min) and the debug "Ping now" button. |
| Database | `db/CodDb.kt` | `codradar.db` (framework SQLite, WAL): `servers`, `matches`, `ping_samples`, `disconnects`, `geo_cache`. Never auto-deleted; upgrades may only add. Seeded with the 122 bundled IPs and Ali's 10 earlier match servers. |
| CSV | `export/` | whole database (sections servers / matches / pings / disconnects) and single match (summary, ping summary, pings, disconnects); UTF-8 BOM, CRLF; SAF "save as" or share sheet (own read-only ContentProvider). |
| Widget | `widget/` | 4x4 list + 4x2 compact (temporary layouts): every match server, newest match first, ping colour green < 80, yellow 80–120, red > 120, grey none/stale; "NEW" for 24 h after a server is first seen as a match server; refreshed automatically when a match server is added and after each ping round. |

`disconnects.kind`: `reconnect`, `gap`, `lag_spike`, `failed_attempt`.

## Build

JDK 17, Android SDK 34, NDK 26.3.11579264, CMake 3.22.1. `./gradlew testDebugUnitTest assembleDebug`.
CI: `.github/workflows/build.yml` (also runs the native host tests in `app/src/test/native`).
Debug builds are signed with the committed `app/debug.keystore` (standard `android` passwords).
