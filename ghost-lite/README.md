# GHOST V1 Lite diagnostic build

Branch: integration/ghost-v1-lite. Full Studio stays on its previous branch.
Build: `./gradlew -PghostLite=true :ghost-lite:assembleDebug`.

The module compiles an explicit allowlist of the shared scanner, calibration UI, native writer, audio, and required data contracts. It excludes Pro Studio, Studio application/navigation, Room/KSP, Gemma inference, and unused neural runtime libraries. The original source files remain canonical; the Sync tasks copy only allowlisted source files into generated build directories. No recognition thresholds or user-approved calibration rules were changed.

The phone artifact is ARM64 only. Emulator x86_64 uses identical source and existing native/host tests. Package ID equals the previous diagnostics app to permit a data-preserving upgrade if signing matches. Never uninstall the old diagnostics app solely to resolve an installation error; its private calibration data may be lost.

Diagnostics:
- Measured stage progress based on actual source PTS, scheduled motion frames and encoded frames; unknown work stays indeterminate. Estimated remaining time is stage-local, not a promised overall ETA.
- Name matches, accepted counter reads, raw counts, model margin, decoded frames, measured rate, PSS memory, thermal status, elapsed time and stale activity warning.
- Calibration crop inspection, full completed scan evidence and bounded recent reads on failure. Local reports are saved atomically and can be exported before or after a processing failure.
- A completed scan is persisted and bound to the exact source hash, dimensions, build, counter profile and name templates. A changed or corrupted cache is ignored. Retry export without rescanning the same validated input; rendering intermediates are not resumed.
- No new kill authority, no kill-to-beat, no broad automatic HUD discovery.

## Explicit Immersive workflow

Auto Edit → HP / Control / SnD → Immersive ON or OFF → choose gameplay → generate. The selected setting alone determines the saved fixed-coordinate bank. A new setting/aspect ratio requires its own three counter and three name confirmations. Old unassigned calibration remains on disk; no automatic cross-placement inference or silent migration. Same-aspect 4K can reuse normalized geometry, but actual 4K recordings and accuracy must still be verified. Match mode and placement are included in the diagnostic report. Thermal protection remains enabled.
