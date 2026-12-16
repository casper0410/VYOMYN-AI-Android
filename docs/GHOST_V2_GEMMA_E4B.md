# GHOST v2 — E4B creative director (integration draft)

Uses the official LiteRT-LM Android 0.20.1 dependency. Import the standard gemma-4-E4B-it.litertlm through Auto Studio's local picker. The exact published SHA-256 is pinned in GemmaDirector; other model variants are intentionally rejected. The model is not distributed with the APK and there is no network inference.

This first native creative contract permits E4B to select among existing guarded horizontal joins and music-derived open/close/shutter accents, never to alter source intervals, speeds, counters, protected events or arbitrary effect parameters. The selection is saved with the project revision and evidence digest. Preview and export use the same selection; native safety gates still apply. A bounded local history discourages repeating the previous selection. Sniper planning stays independent.

If the model is absent, memory is insufficient, initialization fails or output is invalid, the existing native editor remains the fallback. GPU is attempted first; recoverable failures may retry CPU. On-demand engine/conversation closure limits resource lifetime. 150-second generation timeout is cooperative; native initialization latency and cancellation require device qualification.

This draft has not yet passed Android CI or device inference. Model import needs free storage for a temporary copy. The Colab speed-ramp contract is not ported by this change; EditNet currently requires exact baseline clips. Future safe ramp execution requires a separate validated rendering contract. The Beat This! branch is independent and must be consolidated later. No LifeGuard, DamageGuard or Live Gameplay changes.

Upstream SDK: https://developers.google.com/edge/litert-lm/android
Pinned model: https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/blob/f254b5ba6e36f7d89cc7892e268e9877bc20f0a0/gemma-4-E4B-it.litertlm
