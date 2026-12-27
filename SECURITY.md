# SECURITY.md — AetherDroid Security & Privacy Architecture

## 1. Security-by-Default Principles
1. **Zero Ring-0 Kernel Drivers:** Unlike VirtualBox-derived emulators (`MuMuVMMDrv.sys`, `Ld9BoxDrv.sys`), AetherDroid operates 100% in user mode over Microsoft's signed **Windows Hypervisor Platform (`WinHvPlatform.dll`)**, preserving Windows 11 VBS, HVCI (Memory Integrity), and Secure Boot.
2. **Binary Hardening:** Compiled in memory-safe Rust with **ASLR (`dynamic_base`)**, **High-Entropy VA (`high_entropy_va`)**, **DEP/NX (`nx_compat`)**, and **Control Flow Guard (`guard_cf`)** enabled via `.cargo/config.toml` (`-C control-flow-guard=yes`). Verified directly via REA `inspect-binary-hardening`.
3. **Localhost-Only Management API & Bearer Token Auth:** `aetherdroidd` binds strictly to `127.0.0.1` by default and rejects wildcard/LAN binds unless `--allow-remote` is explicitly passed. Every `/api/v1/*` endpoint (except `/api/v1/health`) requires a 256-bit cryptographic Bearer token verified in constant time.
4. **Loopback-Only ADB Exposure:** Guest ADB port forwarding (`hostfwd`) is validated by `aetherdroid-security::validate_adb_policy` and locked to `127.0.0.1` by default, preventing LAN/WAN unauthorized ADB takeover.
5. **Root Disabled by Default:** `InstanceConfig.root_enabled` defaults to `false`.
6. **Shared-Folder ACL Boundaries:** `validate_shared_folder` blocks path traversal (`..`) and prohibits exposing host OS system directories (`C:\Windows`, `C:\Program Files`, `C:\ProgramData`, `/etc`, `/usr`, `/bin`, `/sbin`).
7. **Optional AES-256-GCM Storage Encryption:** Sensitive instance metadata and vault blobs can be encrypted with authenticated AES-256-GCM (`aetherdroid-storage::encrypt_blob`).
8. **Sandboxed Automation Plugins:** Every plugin manifest must declare explicit permissions (`ReadScreen`, `SendInput`, `ManageApps`, `WebhookNotify`) validated against user grants before execution.
9. **Zero Telemetry & Zero Ads:** `telemetry_enabled` defaults to `false`. No analytics SDKs, crash-upload daemons, sponsored app installers, or unrequested automatic Windows services are included.
