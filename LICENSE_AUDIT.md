# LICENSE_AUDIT.md — Clean-Room & Dependency License Audit

## 1. Project License
- **AetherDroid Source Code:** Apache-2.0 (100% independently authored clean-room Rust + HTML/CSS/JS).

## 2. Clean-Room & Proprietary Separation Policy
- **No copied competitor source code or binaries:** Zero files from MuMuPlayer, BlueStacks, LDPlayer, NoxPlayer, or GameLoop are included or redistributed.
- **Android System Images:** Separated from AetherDroid host binaries. Users supply or download open-source AOSP / Android-x86 / BlissOS images independently.
- **Google Mobile Services (GMS) & Intel `libhoudini`:** Not bundled or redistributed. Lawful user-initiated installation of open-source alternatives (microG, `libndk_translation`) or properly licensed packages is supported without bundling proprietary artifacts.

## 3. Core Rust Crate Dependencies
All workspace dependencies (`serde`, `serde_json`, `toml`, `tokio`, `axum`, `tower-http`, `reqwest`, `clap`, `thiserror`, `anyhow`, `sha2`, `aes-gcm`, `rand`, `hex`, `uuid`, `chrono`, `sysinfo`, `zip`, `image`, `parking_lot`, `directories`, `tracing`, `tracing-subscriber`, `tempfile`) are permissively licensed under **MIT / Apache-2.0 / BSD-3-Clause**.
