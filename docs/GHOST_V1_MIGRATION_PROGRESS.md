# GHOST V1 native migration checkpoint

Baseline: 613874d485cb3d413420aa02203b8b1a3c2b5764 (unchanged).
Branch: integration/ghost-v1-native.

## B — T13 ending fade (implementation checkpoint; not qualified)
- Candidate 18-frame inverse smoothstep, full gain on first frame, black final frame.
- Requires known kill positions and explicit output-frame protection ranges; rejects late kills or any protected tail.
- Opt-in native OES renderer probe compares RGB8 pixels with the unfaded presentation, checks endpoints, and preserves PTS.
- Host tests check every coefficient using an independent polynomial and safety boundaries.
- Existing clean writer remains default. No shipping path or creative lane is enabled.
- Original executable Python T13 source not recovered here; formula is based on the approved migration contract. Reference parity and real-footage qualification remain pending. The synthetic probe is not a substitute.
- CI result pending at commit time. No user-installable APK or merge.

## Remaining
A native audio frontend; C real rendered variation/history; D calibrated scanner and POV (1080p+, no 720p); E combined pipeline; real HP/SnD/Control and physical device qualification. Preserve all mandatory gates. No model replacement.
