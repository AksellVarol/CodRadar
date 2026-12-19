# CodRadar

Personal Android app (Ali). Captures **only Call of Duty Mobile** traffic with a local VPN
(PCAPdroid-style: native C core built on zdtun + Kotlin UI), tells match servers apart from
lobby / voice / region probes, keeps every match server with its location, and shows when each
server has the best ping. Persian, right-to-left, glass UI.

**Current version: 0.1.2 (versionCode 3)** — `CodRadar-v0.1.2-debug.apk` in this folder.
Signed with the committed debug key (`app/debug.keystore`, signer SHA-256 `e3ce0037…2532f25`), so it
installs over 0.1.0 / 0.1.1 and keeps the database (migrated to schema v3, nothing deleted).

## How it works

- **Capture**: `VpnService` for the CoD package only (`addAllowedApplication`), IPv4 routes
  `0.0.0.0/1 + 128.0.0.0/1`; since 0.1.2 also IPv6 (`::/0`) when the real network has IPv6.
  Packets go through the native loop (`app/src/main/cpp`), which keeps per-flow statistics and a
  1 Hz text dump read by Kotlin. CodRadar's own sockets never enter the tunnel.
- **Classifier** (`engine/Classifier.kt`): DNS, lobby (TCP 65010), voice (49.51.0.0/16 UDP 20000-2),
  region probes (UDP 7500) and match traffic (two-way UDP ≥ 15 pkt/s: candidate after 10 s,
  confirmed after 30 s and ≥ 300 KB). The game swaps UDP sockets during a match; a new socket is a
  *reconnect* only after ≥ 1 s with nothing received from the server.
- **History** shows only matches actually played (confirmed, data both ways). Failed attempts may
  add a server to the Servers list, never a History row.
- **Pings** (out of match only): once a minute while capture runs or the app is on screen, every
  server in the Servers tab gets one ping. **No packet of any kind is sent while a match session is
  open**. Servers whose own game probe was answered may get, rarely (≤ 1 per server per ~5-6 min,
  ≤ 1 per round, jittered, retried at most 3 times), a replay of the game's captured UDP 7500 probe
  packet (UDP RTT, closer to the in-game ping); all others get ICMP. During a match the Live card and
  notification show the game's own probe RTT if it probes, otherwise the last out-of-match ping,
  marked as such. Every ping row has a `context` (out_of_match / in_match_passive / in_match_legacy).
- **Location**: bundled list of known CoD servers (`assets/codm_servers.json`), then a bundled
  per-/24 range table of the CoD hosting ASNs (`assets/geo_ranges.txt`, AS132203 Tencent and
  AS21859 Zenlayer around every place a server was seen), then an online lookup over **HTTPS only**
  (ipwho.is, ipinfo.io), cached. No plain-HTTP traffic at all (cleartext disabled app-wide). The
  source is shown small under each server IP and exported as `location_source` / `location_origin`.
- **Database**: local SQLite, kept forever, schema only ever extended. CSV export of the whole
  database or of one match from the three-dot menus.
- Opening the app or a widget redraw never touches the VPN; `VpnService.prepare()` is called only
  when Start is pressed (it can take the VPN slot from another app).

## 0.1.2 changes

Data usage per match (Live card, History, notification) · expanded notification with the current
match server (flag, city, IP:port, ping, data) · Servers tab without probe-only targets, every row
pinged · History = played matches only · app start no longer disconnects other VPNs · UDP probe
replay ping with ICMP fallback · no pings during matches · IPv6 capture · socket swaps no longer
counted as reconnects (old rows relabelled `flow_switch`) · match start includes the loading
socket · a probe no longer overwrites a match server's port · median instead of mean · bigger
offline location data, HTTPS-only online lookups, location source in UI and CSV ·
`allowBackup=false` · GPL-3.0 `LICENSE`.

## Build

`./gradlew testDebugUnitTest assembleDebug` (AGP 8.5.2, Kotlin 1.9.24, JDK 17, NDK 26.3, CMake
3.22.1). CI: `.github/workflows/build.yml` (native host tests, JVM unit tests, APK).

## License

GPL-3.0-or-later (see `LICENSE`). The packet loop is adapted from PCAPdroid (GPL-3.0, Emanuele
Faranda) and uses zdtun (LGPL-3.0); see `NOTICE`.

- `docs/` – requirements, PCAPdroid study, engine notes
- `design/` – approved Persian glass mockups
- `data/codm_servers.json` – known CoD servers by location
