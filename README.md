# CodRadar

Personal Android app (Ali). Captures **only Call of Duty Mobile** traffic with a local VPN
(PCAPdroid-style: native C core built on zdtun + Kotlin UI), tells match servers apart from
lobby / voice / region probes, keeps every match server with its location, and shows when each
server has the best ping. Persian, right-to-left, glass UI.

**Current version: 0.1.5 (versionCode 6)** — `CodRadar-v0.1.5-debug.apk` in this folder.
Signed with the committed debug key (`app/debug.keystore`, signer SHA-256 `e3ce0037…2532f25`), so it
installs over 0.1.0 – 0.1.4 and keeps the database (schema v3, unchanged since 0.1.2; nothing deleted).

## How it works

- **Capture**: `VpnService` for the CoD package only (`addAllowedApplication`), IPv4 routes
  `0.0.0.0/1 + 128.0.0.0/1`; since 0.1.2 also IPv6 (`::/0`) when the real network has IPv6.
  Packets go through the native loop (`app/src/main/cpp`), which keeps per-flow statistics and a
  1 Hz text dump read by Kotlin. CodRadar's own sockets never enter the tunnel.
- **Classifier** (`engine/Classifier.kt`): DNS, lobby (TCP 65010), voice (49.51.0.0/16 UDP 20000-2),
  region probes (UDP 7500) and match traffic (two-way UDP ≥ 15 pkt/s: candidate after 10 s,
  confirmed after 30 s and ≥ 300 KB). The game swaps UDP sockets during a match; a new socket is a
  *reconnect* only after ≥ 1 s with nothing received from the server.
- **CoD signatures (0.1.3, from nDPI)**: the native loop checks the first 4 UDP packets of every
  flow against nDPI's Call of Duty: Mobile dissector (`cod_mobile.c`): a **QoS probe** is a 12-byte
  payload with `ping` at offset 8 on UDP 7500 (either direction, so the server's reply too); **match
  traffic** is a payload longer than 350 bytes that starts with `0xCE` and contains
  `LOC_PREFAB_LOADOUTNAME_1` (a `0xCE` first byte alone is not enough, as in nDPI). The probe
  signature marks probe flows as verified and is the only packet CodRadar will ever replay (and the
  only reply it times). The match signature makes a server's confidence HIGH, adds it to the Servers
  list, keeps pings off while that flow is active, and lets a candidate be confirmed after 20 s /
  200 KB instead of 30 s / 300 KB; it never creates a match without the rate rules above.
- **History** shows only matches actually played (confirmed, data both ways). Failed attempts may
  add a server to the Servers list, never a History row.
- **Pings** (out of match only): once a minute while capture runs or the app is on screen, every
  server in the Servers tab gets one ping. **No packet of any kind is sent while a match session is
  open**. Servers whose own game probe was answered may get, rarely (≤ 1 per server per ~5-6 min,
  ≤ 1 per round, jittered, retried at most 3 times), a replay of the game's captured UDP 7500 probe
  packet (UDP RTT, closer to the in-game ping), only if that packet carries the nDPI probe signature;
  all others get ICMP. During a match the Live card and
  notification show, in this order (each marked): the game's own probe RTT to that server in the
  match (`پینگ خود بازی`), that server's last out-of-match ping (`آخرین پینگ قبل از بازی`), the
  median of the latest out-of-match pings (ICMP, UDP replay or game probe; last 30 min before the
  match, else 3 h) of other servers in the same /24, else the same bundled geo range
  (`پینگ بازهٔ همین سرور`), then of servers in the same city (`پینگ شهر`), else `—`. Read from
  the database only; nothing is sent. Every ping row has a `context` (out_of_match / in_match_passive / in_match_legacy).
- **Location**: bundled list of known CoD servers (`assets/codm_servers.json`), then a bundled
  per-/24 range table of the CoD hosting ASNs (`assets/geo_ranges.txt`, AS132203 Tencent and
  AS21859 Zenlayer around every place a server was seen), then an online lookup over **HTTPS only**
  (ipwho.is, ipinfo.io), cached. No plain-HTTP traffic at all (cleartext disabled app-wide). The
  source is shown small under each server IP and exported as `location_source` / `location_origin`.
- **Database**: local SQLite, kept forever, schema only ever extended. CSV export of the whole
  database or of one match from the three-dot menus.
- Opening the app or a widget redraw never touches the VPN; `VpnService.prepare()` is called only
  when Start is pressed (it can take the VPN slot from another app).

## 0.1.5 changes

New home-screen widget look (approved mockup `widget_v015.png`); nothing else in the UI changed.
Both widgets show a **connection health for CoD** score at the top: a big % coloured by level
(≥ 75 خوب mint, 50–74 متوسط amber, < 50 ضعیف rose), a level pill, and the change against the
last match (`+۱۱ نسبت به آخرین بازی`, green better / red worse / grey equal, `—` without a
previous match). Score = clamp(100 − ping penalty (0 at ≤ 60 ms → 50 at ≥ 200 ms) − jitter
penalty (0 → 30 at ≥ 50 ms) − loss penalty (0 → 20 at ≥ 5 %), 0, 100) (`widget/Health.kt`).
"Now" is the latest refresh-arrow round to the last match's server (one sample: jitter 0); "last
match" is that match's own data (median of the game's in-match probes, else the last pre-match
ping, else the 0.1.4 range/city fallback; jitter from probe variation; loss = share of the match
spent in gaps/lag spikes/reconnects), stored when the match ends. The 4x4 list gains a per-server
column: current ping minus that server's ping in its most recent match (−۱۹ green / +۸ red / —).
The 4x2 widget shows the hero plus `پینگ ۱۱۱ms (−۱۹) · فرانکفورت` for the last match's server.
Still no widget timer: pings only on the refresh arrow, never during a match. No DB schema,
permission or dependency change.

## 0.1.4 changes

In-match ping fallback for a match server that has no ping of its own (same range, then same
city; see Pings). Widgets no longer update on a timer (`updatePeriodMillis=0`, no alarms or
periodic work); the system's widget update only redraws, and a widget pings (only when no match
is active) only when its refresh arrow is tapped. No DB schema, permission or dependency change.

## 0.1.3 changes

nDPI's two CoD Mobile signatures in the native core (`cr_sig.c`) and Kotlin (`engine/CodSig.kt`):
verified probe flows, probe replay only of real `ping` probes and only signed replies timed (older
stored templates that do not match are ignored, never sent), match signature as a strong match
signal (confidence, Servers list, ping hold-off, faster confirmation). Flow dump gains a `sig`
column. No UI, DB schema, permission or dependency change.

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
Faranda) and uses zdtun (LGPL-3.0). The CoD Mobile signatures follow nDPI's `cod_mobile.c`
(LGPL-3.0, ntop.org and V.G); see `NOTICE`.

- `docs/` – requirements, PCAPdroid study, engine notes
- `design/` – approved Persian glass mockups
- `data/codm_servers.json` – known CoD servers by location
