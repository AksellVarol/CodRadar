# CodRadar requirements (agreed 2026-12-17)
- Separate app; capture only com.activision.callofduty.shooter via local VpnService.
- Capture core in C (NDK) modeled on PCAPdroid/zdtun so it can be compared with PCAPdroid; UI in Kotlin.
- Start capture before matchmaking; no other VPN at the same time (Android allows one).
- Classify flows: match server (sustained two-way UDP), region probes (UDP 7500), voice (49.51.x UDP 20000-20002), lobby (TCP 65010).
- Auto-add new match servers with location; show each server's ping.
- Glass look like NetWatch; Persian; minimal text. UI built only after mockup approval.
- Widget: lists ALL match servers with per-server ping (4x4 scroll + 4x2 compact); new servers appear automatically with a "new" badge.
- Large persistent local database (framework SQLite): servers, matches, pings, disconnects; never auto-deleted; survives updates.
- Three-dot menu top-left: Save as CSV for the whole database; each match in history also has its own Save as CSV.
