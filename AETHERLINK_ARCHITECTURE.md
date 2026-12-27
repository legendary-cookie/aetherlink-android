# AETHERLINK_ARCHITECTURE.md — Remote Companion, Streaming & Security

## 1. Architecture
AetherLink is a modular remote companion subsystem built into `crates/aetherdroid-link` and exposed via `aetherdroidd`, paired with a native Kotlin + Jetpack Compose Android client (`aetherlink-android/`).
- **Disabled by Default:** `LinkConfig.enabled = false` and `full_desktop_mode_authorized = false` until explicitly enabled by the host owner.
- **Accountless Local-Network Pairing:** Owner generates a short-lived 6-digit pairing code (`POST /api/v1/link/pair`) scoped to an explicit RBAC role (`Viewer`, `Controller`, `Admin`) and optional instance allow-list. The mobile app exchanges the code (`POST /api/v1/link/complete`) for a 256-bit cryptographic session token (stored hashed with SHA-256 on the host, verified in constant time).
- **Two Independent Modes:**
  1. **Emulator Mode:** Streams frames directly from the Android instance (`GET /api/v1/instances/{id}/screen.png`) and injects touch/key input (`POST /api/v1/instances/{id}/touch`) without exposing the Windows desktop.
  2. **Full Desktop Mode:** Separately authorized and disabled by default (`LinkError::DesktopModeDenied`).

## 2. Security Controls (`REMOTE_SECURITY.md`)
- Constant-time token hash verification + 24h session expiration + immediate owner revocation (`POST /api/v1/link/devices/{id}/revoke`).
- Nonce-based replay protection (`LinkError::ReplayDetected`).
- Strict RBAC (`Viewer` cannot send input or access unscoped instances; `Controller` cannot alter host policy).
- Append-only access audit log (`GET /api/v1/link/logs`).

## 3. Adaptive Streaming (`REMOTE_STREAMING.md`)
`StreamQualityProfile::adapt(rtt_ms, packet_loss)` dynamically selects:
- **1080p60** (`12 Mbps`, H.264 HW — AMD AMF / NVENC / QuickSync / WMF) when RTT ≤ 35 ms & loss < 1%.
- **720p30** (`4.5 Mbps`, H.264 HW) when RTT ≤ 110 ms & loss < 4%.
- **540p15** (`1.5 Mbps`, adaptive JPEG fallback) under constrained or high-loss networks.
- Future transport upgrade path: WebRTC data/video channels + STUN (`stun.l.google.com:19302`) + optional self-hosted TURN relay.
