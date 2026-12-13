# VYOMYN AI — Android Architecture Review

**Reviewer:** Astro · Lead Architecture Reviewer  
**Repository:** [casper0410/VYOMYN-AI-Android](https://github.com/casper0410/VYOMYN-AI-Android)  
**Review date:** December 13, 2026  
**Review type:** Read-only architectural assessment  
**Recommendation:** Proceed with phased development, subject to the compatibility checks below.

---

## 1. Executive assessment

VYOMYN AI should be developed as a **native, offline-first Android video editing application**, with a shared editing engine supporting Auto Studio and Pro Studio, and a separately integrated GHOST Intelligence engine.

The recommended foundation is Kotlin, Jetpack Compose, AndroidX Media3, Room, coroutines and Android's hardware-accelerated media APIs.

The architecture should prioritize five objectives.

- Preserve the approved Obsidian 3D visual identity.
- Maintain responsive editing during demanding media operations.
- Protect projects against crashes, interruptions and data loss.
- Allow GHOST to evolve independently of the Android application.
- Remain compatible with Google AI Studio throughout initial development.

The biggest technical constraint is Google AI Studio's current Android development environment. Its limitations directly influence how the application should be structured.

## 2. Existing repository inspection

### Verified repository state

| Item | Finding |
|---|---|
| Default branch | `main` |
| Latest commit | [`6d1f2b7`](https://github.com/casper0410/VYOMYN-AI-Android/commit/6d1f2b765499110a59bb4dca6fee4491caf43c4a) |
| Commit history | One initial commit |
| README | Intelligent on-device AI esports montage editor |
| `.gitignore` | Android development exclusions |
| Android source code | Absent |
| Gradle configuration | Absent |
| Design assets and screen references | Absent |
| GHOST integration | Absent |
| Automated tests and CI | Absent |
| Open issues and pull requests | None found |

The repository is at the initialization stage. This provides an opportunity to establish architectural boundaries before implementation begins.

**Visual preservation limitation:** The approved visual designs are not present in the repository. Their fidelity cannot yet be audited. They should be treated as authoritative references when supplied during development.

No existing implementation requires migration or refactoring.

---

## 3. Google AI Studio compatibility

I verified the current [Google AI Studio Android development documentation](https://ai.google.dev/gemini-api/docs/aistudio-android).

| Environment constraint | Architectural decision |
|---|---|
| Single-module projects | Maintain one `:app` module with package-level boundaries |
| Single activity | Use `MainActivity` and Compose Navigation |
| Kotlin and Compose only | Avoid Java source and XML UI layouts |
| No NDK development | Use Android platform media APIs and Kotlin-compatible libraries |
| Client-side execution | Keep editing, persistence and engine management local |
| Browser-based emulator | Reserve hardware qualification for physical devices |
| ZIP-only Android export | Transfer reviewed project snapshots into GitHub |
| Optional Firebase integration | Keep Firebase and cloud AI integrations disabled |

### Recommended development strategy

Use a **single-module architecture with independently organized components**.

This supports Google AI Studio today while preserving a straightforward path toward separate Gradle modules if the project eventually moves to Android Studio.

GitHub should remain the authoritative version history. AI Studio exports should pass through reviewed branches and CI before merging.

Avoid introducing custom Gradle plugins, native build chains or complex dependency injection frameworks until their compatibility has been demonstrated.

### GHOST compatibility warning

If GHOST eventually requires custom C++ compilation, JNI development or unsupported native artifacts, Google AI Studio may become insufficient for production integration.

That decision depends on the actual GHOST runtime. It should be validated early without constraining the independent engine development team to a speculative implementation.

---

## 4. Recommended application architecture

### Architecture pattern

Use **MVVM with unidirectional data flow**, supported by domain use cases and repository interfaces.

```text
                    MainActivity
                         │
                 Compose Navigation
                         │
        ┌────────────────┼─────────────────┐
        │                │                 │
   Presentation     Design System     UI State
        │
     ViewModels
        │
   Domain Use Cases
        │
 ┌──────┼──────────┬──────────────┐
 │      │          │              │
Project Editing   GHOST       Processing
Store   Engine    Gateway     Coordinator
 │      │          │              │
Room   Media3    Independent   Services
Files  MediaCodec   GHOST      WorkManager
```

### Core architectural rules

1. Composables render state and emit user actions.
2. ViewModels manage screen state and delegate operations.
3. Domain components own editing rules and project behavior.
4. Repositories own persistent data access.
5. Media components own playback, rendering and codec resources.
6. GHOST communicates through an isolated integration boundary.
7. Long-running operations survive individual screen lifecycles.
8. Features communicate through shared domain interfaces.

No video decoding, database transactions, model loading or file processing should execute directly inside composables.

### Proposed package structure

The following is a conceptual structure only.

```text
app/
└── src/main/
    ├── AndroidManifest.xml
    ├── res/
    │   ├── font/
    │   ├── drawable/
    │   └── values/
    └── kotlin/<application-package>/
        ├── app/
        │   ├── MainActivity
        │   ├── navigation/
        │   └── di/
        ├── core/
        │   ├── designsystem/
        │   ├── common/
        │   ├── performance/
        │   └── diagnostics/
        ├── domain/
        │   ├── model/
        │   ├── repository/
        │   └── usecase/
        ├── data/
        │   ├── database/
        │   ├── preferences/
        │   ├── storage/
        │   └── repository/
        ├── media/
        │   ├── import/
        │   ├── playback/
        │   ├── timeline/
        │   ├── effects/
        │   └── export/
        ├── ghost/
        │   ├── api/
        │   ├── integration/
        │   └── management/
        ├── processing/
        │   ├── jobs/
        │   ├── recovery/
        │   └── service/
        └── feature/
            ├── home/
            ├── autostudio/
            ├── prostudio/
            ├── projects/
            ├── settings/
            └── ghostmanagement/
```

The application package identifier remains a product decision.

### Recommended technology stack

| Responsibility | Technology |
|---|---|
| Language | Kotlin |
| UI | Jetpack Compose |
| Architecture | ViewModel, StateFlow, unidirectional data flow |
| Navigation | Navigation Compose |
| Concurrency | Kotlin Coroutines and Flow |
| Structured persistence | Room |
| Preferences | Preferences DataStore |
| Serialization | Kotlinx Serialization |
| Playback | Media3 ExoPlayer |
| Composition and export | Media3 Transformer |
| Hardware codecs | MediaCodec |
| GPU effects | Media3 Effects and Android OpenGL APIs |
| Deferred processing | WorkManager |
| Active background export | Foreground service |
| Dependency injection | Constructor injection and application container |
| Performance analysis | Perfetto, Android Studio Profiler, Macrobenchmark |
| Testing | JUnit, coroutine testing, Compose UI tests |

Use stable, mutually compatible dependency versions pinned through Gradle configuration. Validate Room/KSP and the proposed Media3 stack against AI Studio's generated toolchain before committing to versions.

**Proposed minimum Android version:** Android 10, API 29, subject to audience and device testing. This simplifies storage handling, thermal monitoring and hardware capability detection.

Compile and target the current supported Android SDK required for distribution.

---

## 5. Obsidian 3D design system

**The approved visual design must remain unchanged.**

The design system should centralize its implementation so individual feature screens cannot gradually diverge from the approved appearance.

### Design system boundaries

| Component | Responsibility |
|---|---|
| `ObsidianTheme` | Centralized visual theme |
| `ObsidianColors` | Approved matte-black and orange palette |
| `ObsidianTypography` | Space Grotesk typography |
| `ObsidianSurfaces` | Matte materials, depth and bevel treatments |
| `ObsidianButtons` | Physical press and release behavior |
| `ObsidianControls` | Approved interactive controls |
| `ObsidianMotion` | Shared animation timing and easing |
| `ObsidianDimensions` | Approved spacing, shapes and dimensions |

### Rendering policies

- Bundle Space Grotesk locally, including applicable licensing information.
- Cache reusable gradients, outlines and bevel drawing resources.
- Use Compose drawing and graphics layers for efficient transformations.
- Avoid continuously recalculating static metallic effects.
- Avoid unnecessary full-screen blur and expensive overlapping transparency.
- Keep animation timing independent of refresh rate.
- Respect Android accessibility and reduced-motion settings.
- Preserve approved layouts, colors, shadows, icons and interactions.

Material 3 may provide underlying control and accessibility behavior while the approved Obsidian appearance remains authoritative.

### Visual acceptance criteria

- Approved reference screens are available as comparison baselines.
- No unapproved visual differences remain.
- Typography works without internet access.
- Physical button animations remain consistent across refresh rates.
- Controls maintain accessible semantics and touch targets.
- Layouts withstand supported screen sizes and font scaling without clipping essential controls.

---

## 6. Navigation and feature boundaries

Use one activity containing a centralized Compose navigation graph.

```text
Application
│
├── Home
├── Auto Studio
├── Pro Studio
├── Projects
├── Settings
└── GHOST Engine Management
```

This represents logical destinations only. Existing approved navigation placement and visual hierarchy should be preserved.

| Feature | Ownership |
|---|---|
| Home | Entry points and recent project access |
| Auto Studio | GHOST-assisted editing workflow |
| Pro Studio | Manual timeline editing and adjustments |
| Projects | Creation, opening, duplication, deletion and recovery |
| Settings | Application preferences and resource policies |
| GHOST Management | Verified engine availability, lifecycle and management capabilities |
| Shared processing | Import, preview, export, progress and cancellation |

### Navigation rules

- Pass project IDs and job IDs between destinations.
- Never pass complete timelines, media buffers or large objects through navigation arguments.
- Restore lightweight navigation state through `SavedStateHandle`.
- Reload durable project state from local storage.
- Keep processing jobs independent of navigation.
- Use one shared project representation for both studios.

### Auto Studio and Pro Studio interoperability

Both studios should operate on the same editing document.

```text
Imported Media
      │
      ▼
Shared Project Document
      │
      ├── Auto Studio ── GHOST integration
      │
      └── Pro Studio ─── Manual editing
      │
      ▼
Shared Preview and Export Pipeline
```

This prevents duplicate rendering engines, incompatible project formats and destructive conversions between editing modes.

Any future GHOST-generated edit changes must be applied through validated project operations once the real integration semantics are established.

---

## 7. Project architecture and local persistence

### Storage strategy

| Data category | Storage |
|---|---|
| Project metadata | Room |
| Editing timeline and revisions | Versioned local project representation |
| Imported media references | Persisted content URIs |
| Managed source copies | App-private persistent storage |
| User preferences | DataStore |
| Thumbnails | Bounded disk and memory caches |
| Proxy media | Regenerable disk cache |
| Long-running job records | Room |
| GHOST assets | Dedicated app-private storage when required |
| Completed exports | MediaStore or user-selected destination |

### Project document

A project should logically contain:

- Unique project identity and name.
- Creation and modification timestamps.
- Document format version.
- Media asset references.
- Timeline tracks and clips.
- Non-destructive editing operations.
- Applicable visual and audio adjustments.
- Export preferences.
- Current revision and recovery information.

Use integer microsecond timestamps internally for timeline positions. Avoid accumulated floating-point timing errors.

Source videos must remain unchanged during editing.

### Media ownership

Use Android's Storage Access Framework and supported media pickers.

Where supported, persist read permissions. When persistent access cannot be guaranteed, offer an explicitly managed local copy, subject to available storage.

If a source becomes unavailable:

- Preserve the project.
- Identify the missing media.
- Allow relinking.
- Prevent incomplete exports.
- Never silently discard affected edits.

### Offline-first requirements

Core functionality must work in airplane mode, including:

- Application startup.
- Project management.
- Manual editing.
- Preview and export.
- Settings.
- GHOST functionality when its required local runtime and assets are available.

The initial application should require no network permission unless a separately approved capability establishes a genuine need.

---

## 8. Autosave, undo and crash recovery

Project integrity is a release-critical requirement.

### Recommended autosave model

| Event | Behavior |
|---|---|
| Completed edit | Record a durable edit operation |
| Continuous adjustment | Coalesce intermediate changes |
| Adjustment completed | Commit final state immediately |
| Editing idle | Compact changes into a project snapshot |
| Application backgrounded | Request an immediate pending save |
| Project closed | Flush remaining changes |
| Export started | Pin an immutable project revision |
| Unexpected termination | Recover the latest consistent revision |

### Persistence policy

Use a serialized writer per project, transactional edit records and periodic versioned snapshots.

Suggested initial parameters:

- Autosave debounce of 500–1,000 ms.
- Maximum two-second interval for outstanding continuous edits under healthy storage conditions.
- Immediate persistence of important completed operations.
- Retain at least three verified recovery snapshots, subject to storage limits.

Maintain an undo/redo history using editing operations or compact state differences. Bound memory consumption and move older recoverable history to storage where appropriate.

When saving fails, keep unsaved state in memory, expose the failure and avoid falsely reporting that the project is saved.

### Recovery requirements

- Never overwrite the last valid snapshot with an incomplete save.
- Validate snapshots before accepting them.
- Reconcile interrupted jobs on startup.
- Restore committed edits after process death.
- Detect low storage before expensive operations.
- Never rely exclusively on lifecycle callbacks for persistence.

---

## 9. Hardware-accelerated media architecture

### Recommended pipeline

```text
Media Import
     │
Metadata and Capability Inspection
     │
     ├── Thumbnail Generation
     ├── Optional Proxy Generation
     │
     ▼
Shared Timeline
     │
     ├── Interactive Preview
     │       └── Media3 / Hardware Decoder
     │
     └── Export
             ├── Timeline Composition
             ├── GPU Effects
             ├── Hardware Encoding
             └── Output Validation
```

### Component responsibilities

| Component | Responsibility |
|---|---|
| Media importer | URI access, validation and metadata |
| Capability resolver | Supported codecs, resolutions and frame rates |
| Preview controller | Playback, seeking and player lifecycle |
| Timeline compiler | Convert project edits into media compositions |
| Effects processor | Supported visual transformations |
| Proxy manager | Lower-cost preview assets |
| Export coordinator | Immutable render requests and progress |
| Output validator | File integrity, duration and stream verification |

### Media processing principles

- Prefer hardware decoding and encoding using MediaCodec.
- Use surface-based processing to reduce CPU memory copies.
- Avoid converting full-resolution video frames into Kotlin bitmaps.
- Keep media buffers bounded.
- Use presentation timestamps for variable-frame-rate footage.
- Reuse editing semantics between preview and export.
- Release codecs and GPU resources deterministically.
- Prevent unsupported combinations from reaching expensive rendering operations.

### Preview strategy

Media3 ExoPlayer is appropriate for standard playback.

Media3 `CompositionPlayer` is a candidate for edited timeline previews. Google's [current documentation](https://developer.android.com/media/media3/transformer/compositionplayer) identifies it as experimental.

It must therefore sit behind a preview interface and pass a technical validation milestone. Complex compositions may require controlled proxy previews or a dedicated compositor later.

### Proposed format qualification order

| Priority | Format |
|---|---|
| P0 | MP4, H.264, AAC, SDR, 1080p30 |
| P0 | MP4, H.264, AAC, SDR, 1080p60 |
| P1 | HEVC on qualified devices |
| P1 | 4K30 on qualified devices |
| P2 | 4K60, high-frame-rate sources and advanced HDR workflows |

These are proposed qualification targets. Final format support should be advertised only after physical-device verification.

Hardware acceleration is device-dependent. A codec reporting support does not guarantee stable sustained throughput.

---

## 10. GHOST Intelligence integration

### Architectural position

GHOST is VYOMYN AI's independently developed intelligence engine. Its training, model architecture and inference implementation remain outside this Android architecture review.

The Android application should define an integration boundary sufficient to manage engine availability, lifecycle and processing coordination.

```text
Auto Studio
     │
Application Use Cases
     │
GHOST Integration Boundary
     │
GHOST Runtime Adapter
     │
Independent GHOST Engine
```

### Proposed application-side interfaces

These are responsibility boundaries, not model API definitions.

| Interface | Responsibility |
|---|---|
| `GhostEngineGateway` | Entry point for supported engine operations |
| `GhostLifecycleManager` | Coordinate initialization and resource release |
| `GhostAvailabilityProvider` | Expose verified engine availability |
| `GhostCapabilityProvider` | Publish capabilities confirmed by the runtime |
| `GhostOperationCoordinator` | Coordinate permitted execution and cancellation |
| `GhostAssetManager` | Manage required assets when the runtime specifies them |

### Explicitly deferred to the GHOST team

- Model architecture and file formats.
- Input and output schemas.
- Training methodology.
- Preprocessing requirements.
- Inference runtime.
- Quantization and acceleration strategy.
- Supported hardware.
- Memory requirements.
- Model distribution and update procedures.
- Cancellation and checkpoint capabilities.
- Interpretation of intelligence results.

No tensor structures, confidence scores, detection categories or inference method signatures should be invented during Android development.

### Behavior before GHOST becomes available

The application may implement genuine engine availability checks and approved unavailable states.

It must never manufacture intelligence results, simulate successful analysis or silently substitute another AI engine.

Pro Studio, project management and non-AI media processing should remain usable independently.

### Prohibited integrations

- Gemini.
- Groq.
- Firebase AI Logic.
- Hosted inference APIs.
- Substitute AI models.
- Unapproved external media uploads.

### GHOST acceptance criteria

- Application builds and launches without GHOST installed.
- Missing or incompatible engines produce accurate status information.
- No fabricated outputs are presented.
- Removing the integration does not break manual editing.
- Runtime compatibility is established using actual GHOST artifacts.
- GHOST processing cannot corrupt project revisions.
- Resource release, cancellation and failure behavior are verified against the real runtime.

---

## 11. Performance and resource management

Introduce a centralized `ResourcePolicyManager` that combines display capabilities, battery conditions, thermal state, memory pressure and current workload.

### 11.1 Adaptive refresh rate

**144 Hz is a supported-device target, not a universal performance guarantee.**

Android ultimately controls the display refresh rate.

| Application state | Preferred behavior |
|---|---|
| Static screens | System-managed refresh |
| Scrolling and navigation | High refresh when supported |
| Timeline dragging | Up to 144 Hz |
| Physical control animations | Up to 144 Hz when beneficial |
| Video playback | Source-compatible display cadence |
| Background export | No elevated UI refresh request |
| Battery saver | Prefer 60 Hz or system default |
| Thermal pressure | Reduce refresh demands |

Use supported Compose frame-rate preferences, Android surface frame-rate hints and compatible window-level preferences where appropriate.

Avoid permanently forcing the maximum display mode.

Google's [adaptive refresh rate documentation](https://developer.android.com/develop/ui/views/animations/adaptive-refresh-rate) identifies platform and hardware dependencies, including newer adaptive refresh behavior on compatible Android 15 QPR1 and later devices.

### UI frame budgets

| Refresh rate | Available time per frame |
|---:|---:|
| 60 Hz | 16.67 ms |
| 90 Hz | 11.11 ms |
| 120 Hz | 8.33 ms |
| 144 Hz | 6.94 ms |

A 144 Hz editing interface does not require decoding or exporting video at 144 frames per second.

### 11.2 Memory policies

- Use bounded thumbnail and preview caches.
- Default to one active preview pipeline.
- Default to one active heavy export.
- Derive cache limits from available application heap and device characteristics.
- Track native, codec and GPU allocations separately from managed heap.
- Release inactive players and rendering surfaces.
- Respond to memory-pressure callbacks.
- Avoid `largeHeap` as a foundational requirement.

A single uncompressed 4K RGBA frame consumes approximately **31.6 MiB**. Repeated full-resolution frame allocations can exhaust application memory quickly.

### 11.3 Battery policies

- Suspend unnecessary background previews.
- Avoid continuous animation when the interface is idle.
- Defer optional proxy generation during battery saver.
- Reduce speculative loading when battery is low.
- Use constrained background work for optional maintenance.
- Avoid long-lived wake locks.
- Warn users before resource-intensive operations under critically low battery conditions.

Charging status must not override thermal protection.

### 11.4 Thermal policies

Use Android's thermal status APIs and supported thermal headroom information.

| Thermal condition | Response |
|---|---|
| None or light | Normal operation |
| Moderate | Reduce preview cost and optional workloads |
| Severe | Stop speculative processing and reduce concurrency |
| Critical | Safely interrupt heavy processing where possible |
| Emergency or shutdown | Release resources and preserve recoverable state |

Apply recovery hysteresis so the application does not repeatedly switch between performance modes.

Never silently reduce the user's selected final export quality because of thermal pressure.

---

## 12. Background processing and cancellation

### Execution model

| Workload | Execution mechanism |
|---|---|
| Screen state and interaction | ViewModel coroutines |
| Interactive preview | Lifecycle-aware media controller |
| Metadata extraction | Bounded background dispatcher |
| Deferred thumbnails | WorkManager or bounded local queue |
| Optional proxy generation | Persistent scheduled work |
| User-initiated long export | Foreground service |
| GHOST execution | Dedicated coordinator, subject to actual runtime |
| Cache maintenance | Constrained WorkManager task |
| Autosave | Serialized application-owned persistence scope |

### Persistent job lifecycle

```text
Queued
   │
Preparing
   │
Running ────────────────┐
   │                    │
Finalizing         Cancellation Requested
   │                    │
Completed           Cancelled

Additional recoverable states
   ├── Interrupted
   ├── Waiting for Resources
   ├── Waiting for User
   └── Failed
```

Each durable job should record:

- Job ID and project ID.
- Immutable project revision.
- Operation type.
- Execution state.
- Progress where measurable.
- Temporary output references.
- Failure category.
- Retry and recovery information.

### Foreground service restrictions

For supported Android 15 and later devices, use the appropriate `mediaProcessing` foreground service type for media exports. On earlier Android versions, use the applicable supported service type and permissions for local export processing.

Android imposes foreground-service time limits. The documented media-processing allowance is normally six hours in a 24-hour period, shared across the application's applicable services.

Android 16 also introduces job quota implications for long-running WorkManager jobs.

Consequently:

- Start active exports from an eligible user action.
- Provide a progress notification and cancellation action.
- Handle timeouts and stop services promptly.
- Avoid assuming unlimited background execution.
- Persist recovery information continuously.

Official references include [foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types) and [long-running WorkManager tasks](https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running).

### Cancellation behavior

Cancellation must:

1. Update the application's job state immediately.
2. Signal the underlying operation.
3. Stop accepting new processing work.
4. Release codecs, surfaces and file handles.
5. Remove incomplete output where safe.
6. Preserve the project and original media.
7. Publish the final cancelled state.

### Recovery behavior

An interrupted export should restart from its pinned project revision unless the selected backend explicitly supports verified checkpoint recovery.

Do not promise arbitrary mid-file resume for MediaCodec or Media3 exports.

Use temporary output files or pending MediaStore entries. Publish completed files only after successful finalization and validation.

---

## 13. Security and privacy

VYOMYN AI's offline-first architecture should establish strong local media protection from the beginning.

- Request only necessary Android permissions.
- Avoid broad filesystem access.
- Keep project data in application-private storage.
- Exclude sensitive project media, engine artifacts and caches from automatic backup where appropriate.
- Prevent sensitive file paths and user media information from appearing in production logs.
- Validate imported file types, metadata and accessible resources.
- Verify engine artifacts against trusted integrity information when supplied by the GHOST team.
- Keep signing keys and credentials outside source control.
- Maintain dependency and third-party license records.

No user footage should leave the device without an explicitly approved user-facing capability.

---

## 14. Testing strategy

### Required test layers

| Layer | Coverage |
|---|---|
| Unit tests | Timeline calculations, editing operations, validation |
| Repository tests | Persistence, transactions, revisions and migrations |
| Coroutine tests | Cancellation, concurrency and job transitions |
| Compose UI tests | Navigation, controls, screen state and accessibility |
| Screenshot tests | Approved Obsidian visual fidelity |
| Media integration tests | Import, decoding, seeking, rendering and export |
| Recovery tests | Process death, interrupted saves and low storage |
| Performance tests | Startup, scrolling, timeline interaction and memory |
| Physical-device tests | Actual codecs, battery, thermal and refresh behavior |
| GHOST integration tests | Verified runtime lifecycle and approved contracts |

GHOST tests may verify application behavior when the engine is unavailable or fails. They should never introduce a substitute inference implementation.

### Proposed physical-device matrix

| Tier | Representative capability |
|---|---|
| Entry | 4 GB RAM, 60 Hz |
| Mid-range | 6–8 GB RAM, 90/120 Hz |
| Flagship | 8–12 GB RAM, 120 Hz |
| Gaming | 144 Hz supported display |
| Compatibility | Multiple Android versions and Qualcomm, MediaTek and Exynos hardware |

The cloud emulator is useful for UI and functional testing. It cannot establish sustained hardware acceleration, physical refresh behavior or thermal reliability.

### Initial release performance targets

These are proposed engineering acceptance targets. They have not been benchmarked against the application.

| Metric | Proposed target |
|---|---|
| Cold startup | P95 ≤ 2.5 seconds on reference mid-range hardware |
| Common UI interactions | ≤ 2% missed frame deadlines on qualified devices |
| Timeline interaction | P95 visible response ≤ 100 ms |
| Simple 1080p30 preview | < 1% dropped frames after warm-up |
| Export audio/video synchronization | Within 40 ms at measured checkpoints |
| Cancellation acknowledgement | ≤ 250 ms |
| Cancellation cleanup | ≤ 5 seconds for qualified cancellable operations |
| Completed edit recovery | No loss of acknowledged durable edits |
| Repeated project opening | No sustained memory growth across 30 cycles |
| Sustained editing | No ANR, crash or out-of-memory failure during a 30-minute reference session |
| Offline functionality | All supported local workflows pass in airplane mode |
| Release stability | ≥ 99.9% crash-free sessions once statistically meaningful measurements exist |

Performance targets should be evaluated using defined media fixtures and release-like builds.

---

## 15. GitHub CI and engineering workflow

### Recommended branch strategy

- `main` — protected, buildable application.
- `feature/*` — incremental feature development.
- `fix/*` — isolated defect corrections.
- `release/*` — release stabilization when necessary.

Avoid maintaining a separate long-lived AI Studio branch that gradually diverges from production.

### Pull request pipeline

```text
Pull Request
     │
     ├── Gradle Wrapper Validation
     ├── Dependency and Policy Checks
     ├── Kotlin Formatting
     ├── Android Lint
     ├── Unit Tests
     ├── Debug Build
     ├── Emulator Integration Tests
     └── Visual Regression Checks
                │
                ▼
          Review and Merge
```

### GitHub Actions workflows

| Workflow | Trigger | Purpose |
|---|---|---|
| `android-ci` | Pull request and main push | Build, lint and unit tests |
| `android-instrumentation` | Pull request and scheduled runs | Emulator testing |
| `visual-regression` | UI changes | Approved design comparison |
| `dependency-review` | Dependency changes | Security and architecture compliance |
| `performance` | Scheduled and release candidates | Performance regression checks |
| `release` | Approved release tag | Protected signed release build |

Additional CI safeguards should reject:

- Unauthorized cloud AI dependencies.
- Unexpected network permissions in the merged manifest.
- Committed credentials or signing keys.
- Destructive Room migration configurations.
- Unapproved screenshot baseline replacements.
- Unsupported dependency or Gradle configuration changes.

Use minimal GitHub Actions permissions and protected signing environments. Production signing material must never be exposed to untrusted pull requests.

---

# 16. Incremental development roadmap

Each phase should pass its acceptance criteria before dependent work is considered complete.

## Phase 0 — Foundation and feasibility

**Deliverables**

- Google AI Studio-compatible Android project.
- Kotlin and Compose configuration.
- Package boundaries and dependency container.
- GitHub CI foundation.
- Media3 and Room feasibility checks.
- Approved design reference collection.

**Acceptance criteria**

- [ ] Project builds in Google AI Studio.
- [ ] Exported project builds independently through the Gradle wrapper.
- [ ] GitHub CI passes on a clean checkout.
- [ ] Single-module and single-activity architecture is maintained.
- [ ] No unauthorized AI or cloud dependencies exist.
- [ ] Room and Media3 compatibility is demonstrated.
- [ ] GHOST packaging requirements are recorded as either verified or outstanding.
- [ ] Approved visual references are identified before visual implementation proceeds.

## Phase 1 — Obsidian design system and navigation

**Deliverables**

- Approved Obsidian components.
- Local Space Grotesk typography.
- Physical controls and animations.
- Navigation destinations.
- Screen state restoration.

**Acceptance criteria**

- [ ] All available approved screens pass visual comparison.
- [ ] No unapproved design modifications exist.
- [ ] Every required destination is reachable through its approved navigation.
- [ ] Back navigation works consistently.
- [ ] Rotation and recreation preserve appropriate screen state.
- [ ] Main interactions meet initial frame performance targets.

## Phase 2 — Project management and persistence

**Deliverables**

- Room database.
- Project document format.
- Local media access.
- Preferences.
- Autosave, revisions and recovery.
- Project management operations.

**Acceptance criteria**

- [ ] Create, open, duplicate, rename and delete operations are verified.
- [ ] Projects survive application restart and process death.
- [ ] Completed edits persist correctly.
- [ ] Missing source files can be relinked.
- [ ] Low storage cannot overwrite the last valid project state.
- [ ] Database migration and recovery tests pass.
- [ ] Project management works offline.

## Phase 3 — Media engine

**Deliverables**

- Media import.
- Hardware capability inspection.
- Playback and seeking.
- Timeline compilation.
- Initial proxy processing.
- Validated 1080p export pipeline.

**Acceptance criteria**

- [ ] Reference H.264/AAC media imports correctly.
- [ ] Hardware codec selection is verified on physical devices.
- [ ] Preview playback meets the qualified device targets.
- [ ] Supported preview edits correspond to exported results.
- [ ] Exported videos play successfully in independent players.
- [ ] Audio/video synchronization meets the agreed tolerance.
- [ ] Unsupported formats fail gracefully.
- [ ] Experimental composition preview limitations are documented and isolated.

## Phase 4 — Pro Studio

**Deliverables**

- Approved manual editing workflows.
- Timeline interaction.
- Supported editing tools.
- Undo and redo.
- Preview and export integration.

**Acceptance criteria**

- [ ] Every approved Pro Studio operation produces a valid project revision.
- [ ] Editing remains non-destructive.
- [ ] Undo and redo restore expected results.
- [ ] Timeline movement remains responsive under reference workloads.
- [ ] Closing and reopening preserves edits.
- [ ] An edited project exports successfully without GHOST.

## Phase 5 — Background processing and resource management

**Deliverables**

- Persistent processing coordinator.
- Foreground export service.
- Job cancellation and recovery.
- Memory and thermal management.
- Adaptive refresh policies.

**Acceptance criteria**

- [ ] Eligible exports continue when navigating away or backgrounding.
- [ ] Cancellation releases processing resources.
- [ ] Interrupted exports recover without corrupting projects.
- [ ] Partial exports are never presented as completed files.
- [ ] Thermal and battery policies activate correctly.
- [ ] 60/90/120/144 Hz behavior is verified on available supported devices.
- [ ] Sustained processing passes memory and stability tests.

## Phase 6 — GHOST and Auto Studio

This phase has two independently verifiable milestones.

### Phase 6A — Integration readiness

- [ ] GHOST responsibilities are isolated behind application interfaces.
- [ ] GHOST Management reflects genuine availability.
- [ ] Auto Studio handles missing intelligence capabilities accurately.
- [ ] No artificial inference results exist.
- [ ] Manual workflows remain fully operational.

### Phase 6B — Actual GHOST integration

Dependent on the independently developed engine and its official integration specification.

- [ ] Real runtime packaging is validated.
- [ ] Actual supported engine capabilities are integrated.
- [ ] GHOST execution works offline.
- [ ] Engine resource usage is measured.
- [ ] Cancellation and error handling follow verified runtime capabilities.
- [ ] Resulting edits can be safely reviewed and opened in Pro Studio.
- [ ] No unauthorized external inference service is involved.

Phase 6B cannot be certified until the actual GHOST runtime and integration documentation are available.

## Phase 7 — Commercial hardening and release

**Deliverables**

- Performance optimization.
- Extended device qualification.
- Visual regression review.
- Stability and recovery testing.
- Release signing and distribution preparation.

**Acceptance criteria**

- [ ] All required preceding milestones pass.
- [ ] No unresolved release-blocking or high-severity defects remain.
- [ ] Supported device and media capability matrix is published internally.
- [ ] Performance and stability targets pass on qualified hardware.
- [ ] Offline workflows receive complete end-to-end verification.
- [ ] No unapproved visual regressions remain.
- [ ] Signing, privacy, licensing and Play requirements are verified.
- [ ] Production release can be reproduced from a reviewed GitHub revision.

---

## 17. Technical risk register

| Risk | Severity | Mitigation |
|---|---|---|
| GHOST runtime incompatible with AI Studio | Critical | Validate runtime packaging early and retain Android Studio migration path |
| GHOST contract unavailable | Critical | Develop independent application boundaries and defer real inference |
| Approved visual assets absent | High | Establish authoritative design references before visual sign-off |
| Project corruption or lost edits | Critical | Transactional persistence, snapshots and recovery testing |
| Media3 composition preview limitations | High | Isolate experimental API and qualify supported editing operations |
| Device-specific codec failures | High | Physical testing and capability-based format selection |
| Thermal throttling | High | Adaptive resource management and workload scheduling |
| Excessive memory consumption | High | Surface processing, bounded caches and proxies |
| Background execution termination | High | Persistent jobs, foreground services and recovery |
| Restricted storage access | High | Persist URI grants and support relinking |
| AI Studio and GitHub divergence | High | Reviewed ZIP imports and GitHub-controlled history |
| 144 Hz unavailable or restricted | Medium | Adaptive preferences and graceful fallback |
| Native library compatibility | High | Avoid unsupported native dependencies and verify future runtime packaging |
| Unverified advanced export formats | High | Incremental format qualification |
| Dependency-generated cloud integration | High | CI dependency checks and merged-manifest inspection |

---

## 18. Architecture decisions to establish before implementation

| Decision | Recommendation |
|---|---|
| Application platform | Native Android |
| Development environment | Google AI Studio with GitHub version control |
| UI framework | Jetpack Compose |
| Visual identity | Preserve approved Obsidian 3D |
| Typography | Locally bundled Space Grotesk |
| Initial module count | One |
| Activity count | One |
| Application architecture | MVVM and unidirectional data flow |
| Editing representation | Shared non-destructive project document |
| Persistence | Room, DataStore and local files |
| Media foundation | AndroidX Media3 and hardware codecs |
| Intelligence | Independent GHOST integration exclusively |
| Connectivity | Offline-first |
| Maximum preferred UI refresh | 144 Hz on supported hardware |
| Background exports | Persistent job coordinator and foreground service |
| Minimum Android version | API 29 proposed, pending qualification |
| Source of truth | GitHub |
| Production distribution | Controlled release process through Google Play Console |

---

# Final architectural verdict

**APPROVED FOR PHASED DEVELOPMENT — WITH COMPATIBILITY CONDITIONS**

The proposed architecture is suitable for VYOMYN AI's initial Android development and provides a maintainable foundation for a commercial esports montage editor.

Three conditions deserve particular attention:

1. **Validate the media pipeline early.** Hardware-accelerated editing and preview accuracy are the largest immediate engineering challenges.
2. **Keep GHOST independent.** Production integration must follow its genuine runtime specifications.
3. **Protect the approved design.** Establish visual regression baselines before implementing feature screens.

Google AI Studio is a viable starting environment under its documented limitations. Its suitability for final production development remains dependent on GHOST packaging, advanced media requirements and physical-device performance results.

The minimum Android version, performance thresholds, recovery intervals and initial format targets in this proposal are architectural recommendations awaiting validation. No benchmarks could be executed because the repository contains no application implementation.

**Repository integrity confirmed.** No files were modified, no features were implemented, no branches or commits were created, and no external AI integrations were added.

— **Astro**  
Lead Architecture Reviewer · VYOMYN AI
