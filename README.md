# Lab (Flute Engine Lab)
Standalone Kotlin test app: search + play only. No home, no playlist.
Purpose: measure tap-to-play speed of the engine in isolation, without
touching Flute. Engine in com.flute.engine, UI in com.flute.enginelab.ui.
On-screen timing log with Copy Log for sharing results.

## Lab 1.1.0 — PoToken A/B test (2026-12-22)
Search a song, tap "PoToken Test (pehla search result)".
Log [POTOKEN] lines: visitorData, bina-token VR/IOS, token
READY/TIMEOUT cold+warm, token-ke-saath VR/IOS, pot= URL probe
(206 = bajega, 403 = reject). Copy Log bhej do.
PoToken module GPL-3.0 adapted hai — THIRD_PARTY_NOTICES.md aur
THIRD_PARTY_GPL-3.0.txt dekho, hatana mat. Lab test only,
Flute me nahi laga hai.
