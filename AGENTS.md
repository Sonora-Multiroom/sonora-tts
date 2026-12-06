# sonora-tts Agent Knowledge

## What this repository is

**One multiroom extension**: a drop-in JAR that adds text-to-speech announcements to a running
`multiroom-core`. It accepts a text message and a target (an audio output or an output group),
synthesizes speech through a configured provider, caches the audio on disk, and plays it by
registering an ephemeral input and routing it.

- **Language**: Java 17 LTS
- **Framework**: Spring Boot 3.5.x — **supplied by the host, never bundled** (every Spring
  dependency is `provided`)
- **Artifact**: `ai.multiroom:multiroom-tts`, package `multiroom.tts`, extension id `tts`
- **Build**: Maven (`mvn`), no module list — this repository is a single module

## Upstream: multiroom-ai (D:\projects-sonora\sonora-multiroom)

This repository builds one extension; the host, the contract and the parent POM live in the sibling
repository, which is available locally. **Read it when you need to know how the core behaves. Never
edit it from here.**

| What | Where | Role here |
|---|---|---|
| `multiroom-api` | `multiroom-ai/multiroom-api/` | The only dependency (`provided`). Source of truth for `RouteService`, `DeviceRegistryService`, `DeviceQueryService`, `InputEndpointResolver`, `TargetType`, `RouteDestroyedEvent`, `FormatConverter` |
| `multiroom-extension-starter` | `multiroom-ai/multiroom-extension-starter/pom.xml` | Parent POM: shading, JAR manifest, enforcer gates, `local`/`remote` deploy profiles |
| `multiroom-core` | `multiroom-ai/multiroom-core/` | The runtime host. Read it; never depend on it — the enforcer fails the build |
| Extension guides | `multiroom-ai/docs/extensions/` | The loading contract; key documents are snapshotted in `docs/upstream/` |
| Extraction playbook | `multiroom-ai/docs/extensions/extracting-an-extension-to-its-own-repo.md` | Why this repository is split out, and the cross-repo rules |
| Feature archive | `multiroom-ai/.specify/archive/` | 019 (shared classloader), 015 (DeviceService split), 013/016 (resolver SPI) — the spec cites these constantly |

**Rules across the repo boundary:**

1. A change to `multiroom-api` is a **multiroom-ai** change: its own branch there, full-reactor
   `mvn verify` there, version bump, then
   `mvn -pl multiroom-api,multiroom-extension-starter -am install`, and only then raise
   `multiroom.require_api_version` here. Never work around it by copying classes.
2. Artifacts resolve from the **local `~/.m2` only** — nothing is published to a remote repository.
   `Could not resolve ai.multiroom:*` means "go install it upstream", never "add a `<repository>`".
3. After the host is rebuilt, rebuild and redeploy this JAR. Incompatibility shows up only at
   runtime (`Require-API-Version` → `SemanticVersion.isCompatibleWith`), and a stale JAR beside a
   rebuilt core is a known silent failure (2026-09-13: all four extensions dropped out at once).
4. The extension requires `multiroom-api` 0.1.35 (`multiroom.require_api_version`). Since 0.1.35 (HUB-041,
   TTS 0.1.14) the announcement's route sets `RouteOptions.removeInputIfStartFails`, so the hub removes its
   input when the start fails and `abandon` no longer unregisters it. A speak request's
   `chime` and the `tts.playback.chime` default reach the hub as `RouteOptions.chime` (HUB-040, TTS
   0.1.13); a requested id is checked against `ChimeService` when the request arrives, because the route
   is created later on the queue worker, and a configured one the hub has not loaded is dropped. A speak
   request's
   `routeVolume` and `duckingLevelDb`, and the `tts.playback` defaults for both, reach the hub through
   `RouteService.createRoute(…, RouteOptions)` (0.1.29). A ducking level is sent only for `duck-others`.
   Since 0.1.33 (hub feature 037, TTS 0.1.12) an announcement overtaken by a newer command or by the end
   of its source arrives as `ExpectedRouteRefusalException`: `TtsService` logs `TTS_PLAYBACK_OVERTAKEN` at
   DEBUG without a stack trace and abandons it. Any other `RuntimeException` is still `TTS_PLAYBACK_FAILED`
   at ERROR. Verified on the Pi 2026-11-05.
5. `multiroom.lan` is **production**. Read-only inspection over SSH is pre-authorised (config, logs,
   `systemctl status`, `jcmd`), for example
   `ssh -o BatchMode=yes -o ConnectTimeout=10 tiger@multiroom.lan 'cat /home/tiger/multiroom.yml'`.
   Anything that writes, restarts, deploys or controls the service needs the user's permission each time.

## Commands

```powershell
mvn verify                      # build + tests (the first half of the merge gate)
mvn test -Dtest=ClassName       # one test class
mvn clean package -DskipTests   # just build the JAR

mvn deploy -Plocal              # copy the JAR into the local multiroom-ai checkout's extensions/
mvn deploy                      # `remote` profile is active by default: scp to multiroom.lan
```

`mvn deploy` with no profile uploads to **production**. Use `-Plocal` while developing, and treat a
bare `mvn deploy` as a deliberate production action.

There is no `-pl` here: this repository is one module, unlike `multiroom-ai`.

## The extension contract (what the host enforces)

These come from `019-extension-shared-classloader` and are the terms on which the JAR is admitted:

- **`multiroom-api` only**, `provided` scope. `multiroom-core` is banned by the inherited
  `bannedDependencies` enforcer rule
- **The entry point is** `src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`,
  naming `multiroom.tts.TtsAutoConfiguration`. There is no `Extension` interface to implement and no
  `Extension-Class` manifest attribute — 019 deleted both
- **No root `application.yml` / `application.properties`** in the JAR: it would shadow the host's
  own on the shared classpath. The inherited antrun gate fails the build. Defaults live in
  `@ConfigurationProperties` field initialisers
- **No network or subprocess work during bean construction**: construct a provider, do not contact
  it; locate Piper, do not run it. An unreachable provider at boot must not abort host start-up
- **Configuration faults DO abort start-up**: a missing API key or a non-existent binary path is
  operator-fixable, so fail fast naming the extension
- **`multiroom.tts.enabled=false`** must leave the host starting normally with no beans contributed

## Specification Sources (Speckit)

| Where | What |
|---|---|
| `.specify/memory/constitution.md` | The non-negotiable rules. Read first |
| `.specify/memory/spec.md` | **Master spec**: what the extension does today — stories, requirements, entities, lifecycle, success criteria, merged from every archived feature |
| `.specify/memory/plan.md` | **Master plan**: how it is built as implemented — package layout, dependencies, configuration keys, HTTP surface, architecture decisions, testing strategy |
| `.specify/memory/changelog.md` | One entry per archived feature: what it added, its components, open tasks |
| `specs/` | Features in progress, or merged but not yet archived |
| `.specify/archive/` | Archived features: the original spec, plan, research, data model, contracts and tasks — the *why* behind the master documents |

After a feature merges, `/speckit-archive-run` folds it into the master spec and plan, and its folder
moves from `specs/` to `.specify/archive/`.

**Lookup order**: `specs/` (for a feature not yet archived) → the master spec and plan →
`.specify/archive/` (for the reasoning behind a decision). Never assume behaviour — read the spec.

### Features

| Feature | What it delivered | Version | Spec |
|---|---|---|---|
| `001-tts-extension` | The extension itself: announcements to an output or group, four providers (OpenAI, Google Cloud, Piper, local HTTP), on-disk LRU cache, per-target playback queue, `/api/tts/**` | 0.1.0 | [.specify/archive/001-tts-extension/](.specify/archive/001-tts-extension/) |
| `002-google-voice-selection` | Google voices by full name or engine + language + short name, checked against a per-entry voice catalogue (`INVALID_VOICE` lists the alternatives); Google's error message surfaced; pitch and speaking rate; `GET /api/tts/providers/{name}/voices` | 0.1.1 | [.specify/archive/002-google-voice-selection/](.specify/archive/002-google-voice-selection/) |
| `003-google-service-account-auth` | `service-account-key-file` as the alternative to `api-key` for `google-cloud`: a JDK-only JWT exchange for per-entry bearer tokens, validated once at start-up, no new error code | 0.1.2 | [.specify/archive/003-google-service-account-auth/](.specify/archive/003-google-service-account-auth/) |
| `004-gemini-tts-provider` | A `google-gemini` provider type through Google's Text-to-Speech endpoint with a service account (route A): model + voice + language, a style prompt per entry and per request, speaking rate honoured (pitch rejected), start-up faults, a default-provider cost warning, and Gemini voice listing from Google's list (with gender, also added for `google-cloud`) | 0.1.3 | [.specify/archive/004-gemini-tts-provider/](.specify/archive/004-gemini-tts-provider/) |
| `005-tts-metrics` | `tts_*` metrics in the host's Micrometer registry (`/actuator/prometheus`): announcements by outcome, error code, queue reason and bounded provider; per-provider synthesis time (histogram up to the longest timeout), characters sent by part and tier, audio seconds; cache hits and occupancy; queue depth per target; playbacks. Billable usage measured once in `TtsService.synthesize`, before the provider call. An unreadable body now gets the contract's `INVALID_REQUEST` `ErrorResponse`. `docs/metrics.md` | 0.1.4 | [.specify/archive/005-tts-metrics/](.specify/archive/005-tts-metrics/) |
| `006-announcement-ducking` | Announcements join their target in `duck-others` (default) or `mix` instead of stopping it and restoring it afterwards: `playbackMode` per request and `playback.default-mode`; the snapshot/restore machinery is gone; a host refusal (`RouteAdmissionException`) is logged as `TTS_PLAYBACK_REFUSED`, counted as a failed playback and not retried. Requires multiroom-api 0.1.21 | 0.1.5 | [.specify/archive/006-announcement-ducking/](.specify/archive/006-announcement-ducking/) |
| `007-failed-start-cleanup` | An announcement that fails to start ends once, as `TTS_PLAYBACK_FAILED`, with one queue signal: the listener leaves a destroyed route that never went live (`startedAt == null`) to the failure path, `cancel` reports whether it removed the entry, and `abandon` signals the queue only then. No API bump (still 0.1.21) | 0.1.6 | [.specify/archive/007-failed-start-cleanup/](.specify/archive/007-failed-start-cleanup/) |
| `008-malformed-target-name` | A `targetName` that breaks the hub's ID rule (`"living room"`) answers 400 `TARGET_NOT_FOUND` instead of escaping as a 500 once hub 026 removed the global v1 exception mapper; only the ID construction is caught; the rule is stated in the OpenAPI description. No API bump (still 0.1.21) | 0.1.7 | [.specify/archive/008-malformed-target-name/](.specify/archive/008-malformed-target-name/) |
| `009-route-volume-ducking-level` | `routeVolume` and `duckingLevelDb` on a speak request, and `playback.route-volume` / `playback.ducking-level-db` defaults, reach the hub through `RouteService.createRoute(…, RouteOptions)`; a level with `mix` is 400. Requires multiroom-api 0.1.29 (hub feature 034) | 0.1.10 | [.specify/archive/009-route-volume-ducking-level/](.specify/archive/009-route-volume-ducking-level/) |
| `010-cache-warm-without-playback` | `POST /api/tts/cache/warm` stores a phrase's audio without playing it, so a later speak is a cache hit with no provider call; a hit is free and counts as just used; a failed store answers `CACHE_WRITE_FAILED` (503) with no temp-file fallback; `tts_cache_warm_total`, separate from announcement metrics. No API bump (still 0.1.29) | 0.1.11 | [.specify/archive/010-cache-warm-without-playback/](.specify/archive/010-cache-warm-without-playback/) |

Add a row when a feature merges, and change its path when it is archived.

**Do not cite spec IDs in code.** `FR-`, `SC-`, user-story (`US`) and research (`R`) numbers are
local to one feature's `spec.md` / `research.md`, so every feature reuses them (002's `SC-004` is
not 001's). State the rule or the reason itself in the comment. A feature number (`001`, `019`) or a
constitution principle is unambiguous and may be named.

## Backlog (`docs/backlog/`)

The default place for proposed features, deferred work and ideas that are not yet a spec.

- **When to use:** when the user describes a future feature or asks to note something "for the
  backlog" or "for later", write it here as one Markdown file per item, not as a spec or a code
  TODO. When a spec, plan or review defers work to a follow-up, record that work here and link it
  from where it was deferred.
- **Format:** follow the existing files. Start with a header block giving Status, Origin, Depends on
  and Effort, followed by Problem, Proposal and Open questions sections. Link related items to each
  other. Name the file in kebab-case after the change, not a number.
- **Rules:** a backlog item is a proposal, not a requirement. Once its feature ships, delete the
  item, or update it if part of the work remains. Work that belongs to another repository goes in
  that repository's backlog — a hub change goes to `multiroom-ai`'s `docs/backlog/`.
- **Becoming a spec:** items have no feature number. `/speckit-specify` assigns one when an item is
  specified; the item then links to its `specs/NNN-*/` folder until the feature ships and the item
  is deleted.
- `docs/backlog/INDEX.md` lists every item with a priority (P1–P4); keep it in sync when you add,
  ship or delete one.

## Known Issues & Gotchas

### ⚠️ Never Hold Key Material In A `@ConfigurationProperties` Bean
**Issue:** A private key or token shows up in a log line or in `/actuator/configprops`.
**Root Cause:** `TtsProviderConfig` is Lombok `@Data`, so its generated `toString` prints every
field, and Spring's actuator can print the whole bound configuration.
**Prevention Rule:** Configuration holds only the key file's **path**. Read the file in
`TtsAutoConfiguration` while building the provider, keep the key in `ServiceAccountKey` (whose
`toString` prints only the email and path), and build exception messages from classified reasons,
never from a request or a raw response.

### ⚠️ `resolveSettings` Must Stay Free Of I/O
**Issue:** Cache hits slow down, or fail while Google is unreachable, although nothing needed
synthesizing.
**Root Cause:** `TtsService` calls `TtsProvider.resolveSettings` on every request, before the cache
lookup, because the cache key is built from its result. Any network work there lands on the hit
path.
**Prevention Rule:** Keep resolution pure. Anything that needs the network — the Google voice
catalogue check included — belongs in `synthesize`, which runs only on a miss.

### ⚠️ Only Google Voice Keys Are Case-Folded
**Issue:** Two voices of a local engine start sharing one cache entry and the wrong audio plays.
**Root Cause:** Google voice names are unique regardless of case, so the `google-cloud` resolver
case-folds its `voiceKey`, and the `google-gemini` resolver canonicalizes to `Kore` form (which
is also what Google receives); a local HTTP engine may be case-sensitive.
**Prevention Rule:** Put cache-key normalization in the provider's resolver (`voiceKey`, `pitchKey`,
`speakingRateKey`), never in `TtsService`, and never fold case for a provider whose names can
differ only by case.

### ⚠️ A New Cache-Key Dimension Must Not Change Existing Hashes
**Issue:** After an upgrade every announcement is a miss, and Google is billed again for audio
already on disk.
**Root Cause:** `CacheKey.toHash()` hashes a joined string; adding a component unconditionally
changes the string, and so the hash, of every existing entry.
**Prevention Rule:** Append a new dimension only when it is set (`|p=`, `|r=`, `|s=`), after the
existing ones, and leave it out at its neutral value. Pin the pre-change hashes in `CacheKeyTest`.

### ⚠️ Google's Voice List Is Not A Gemini Voice Check
**Issue:** A valid Gemini voice is refused, or a voice the model lacks is accepted and then fails
at Google.
**Root Cause:** `GET v1/voices` lists Gemini voices as bare names tagged `en-US` only, with no
model, and Google rejects a model filter on it.
**Prevention Rule:** Use the `google-gemini` catalogue for listing only; never check an
announcement against it, never filter it by language, and let Google's refusal (with its
explanation) report an unknown voice.

### ⚠️ Metrics: One Micrometer Class, One Tag-Key Set, No Caller Text
**Issue:** The host fails to load the extension on a host without Micrometer; a series silently
disappears from `/actuator/prometheus`; or the host's registry grows without bound.
**Root Cause:** Micrometer is `provided` by the host, not guaranteed. `PrometheusMeterRegistry`
drops (without an error) any meter whose tag keys differ from the first meter of the same name.
And every distinct tag value is a new series that lives until restart.
**Prevention Rule:** Only `MicrometerTtsMetrics` imports `io.micrometer`; everything else talks to
`TtsMetrics`. Every series of one metric carries the same tag keys, with `none`/`unknown` for a
value that does not apply, never a missing tag (`PrometheusNamesTest` checks the scrape). Tags
never come from caller free text: not the message, voice, language, style prompt, announcement id,
an unconfigured provider name, an exception message, or a secret.

### ⚠️ The Playback Mode Is A String Until `PlaybackMode.fromName` Parses It
**Issue:** `duck_others` or `DuckOthers` is accepted, `replace` slips through, or a bad mode answers
the generic "Request body could not be read" instead of naming the mode.
**Root Cause:** Spring's lenient enum binding accepts `duck_others`, `DuckOthers` and `duckothers`
and fails without this module's `multiroom-tts:` prefix; an enum-typed DTO field fails in Jackson
before the service sees it; `RouteJoinMode` can represent `REPLACE`.
**Prevention Rule:** Bind `playback.default-mode` and `SpeakRequest.playbackMode` as `String`, parse
both with `PlaybackMode.fromName` (exactly `duck-others`/`mix`, case-insensitive) — at start-up in
`TtsProperties.validate()`, per request in `TtsService` before the target lookup and any synthesis —
and carry the extension's own `PlaybackMode`, never `RouteJoinMode`, until the route is created.

### ⚠️ Never Unregister The Announcement's Ephemeral Input
**Issue:** `IllegalArgumentException("Input '…' is not registered")` when an announcement ends.
**Root Cause:** The input is registered with `autoRemove = true`, so core's `AutoRemoveInputListener`
unregisters it on the same `RouteDestroyedEvent` this module listens for. A second unregister finds
nothing.
**Prevention Rule:** Let `autoRemove` own the input. On completion, clean up only what is this
module's: the cache pin, the resolver entry, any temp file.
A route the host refused, or admitted and then failed to start, carries `removeInputIfStartFails`
(HUB-041, API 0.1.35), so the hub removes the input itself, under the lock a client's promotion to a
stored input uses; `abandon` must not, or it can delete a promoted input. Only a failure before
`createRoute` is reached (the input registered, no route requested) is unregistered by `abandon`. On hub 0.1.22+ a `RouteDestroyedEvent` with no `startedAt` arrives first;
`PlaybackCompletionListener` leaves it tracked for that path, so the end is handled once. An
"is not registered" answer from `unregisterInput` is tolerated at DEBUG.

### ⚠️ A Custom Input Scheme Must Resolve To One Core Already Plays
**Issue:** A `tts://` URI reaches the pipeline and fails with `UnsupportedSchemeException`.
**Root Cause:** An `InputEndpointResolver` only rewrites a URI; core then needs an `InputHandler` for
the resulting scheme, and `InputHandler` is in `multiroom.core.io`, which an extension cannot touch.
**Prevention Rule:** `TtsInputResolver` must return a `file://` URI to a real WAV on disk. Never
hold audio in memory expecting a resolver to stream it.

### ⚠️ An Unscoped `@RestControllerAdvice` Hijacks Other Extensions' Errors
**Issue:** `multiroom-rest` endpoints start answering in this module's `{error, message}` shape.
**Root Cause:** Every extension's controllers share the host's one `DispatcherServlet`, so an advice
with no scope applies to all of them.
**Prevention Rule:** Keep `TtsExceptionHandler` scoped with `assignableTypes` to this module's
API interfaces (`multiroom.tts.rest.api`). A new controller implements one of them, or its new
interface is added to that list.

### ⚠️ Piper Has No Binary, And `python-executable` Is Not A Path
**Issue:** Start-up validation rejects `python-executable: python3`, or an operator looks for a
`piper` executable that does not exist.
**Root Cause:** `rhasspy/piper` is archived; piper1-gpl (`pip install piper-tts`) ships only
`python3 -m piper`. The interpreter is normally a bare `PATH`-resolved command.
**Prevention Rule:** Validate `model-path` and its `.onnx.json` sidecar for existence; never
path-check or spawn `python-executable` during start-up.

### ⚠️ A Cache `put` Can Return A Path To A File It Already Evicted
**Issue:** A warm-up answers success, yet the phrase is not in the cache.
**Root Cause:** `FilesystemAudioCache.evictIfNeeded` walks the whole index, so an entry larger than the
cap, or a new entry in a cache otherwise full of pinned entries, is evicted by its own `put`, which
still returns the path. An announcement does not notice until activation.
**Prevention Rule:** After `put`, `TtsService.warm` checks that the returned path exists and answers
`CACHE_WRITE_FAILED` if not. Keep that check, and never report a warm-up as stored on the strength of
`put` returning.

### ⚠️ `extension.id` Is Not Derived From The Artifact Id
**Issue:** The extension loads but its enable/disable switch does nothing, or the inventory reports
`INERT` where `DISABLED` was expected.
**Root Cause:** `<extension.id>` is a POM property written into the manifest as `Extension-Id`.
`multiroom-tts` passes the scanner's `^[a-z0-9-]+$` check and then splits the switch in two:
`@ConditionalOnProperty` reads `multiroom.tts.enabled` while the inventory reads
`multiroom.multiroom-tts.enabled`. Nothing fails loudly.
**Prevention Rule:** `tts`, everywhere — the POM property, the `@ConditionalOnProperty` name and the
configuration key are the same string.

### ⚠️ The Parent POM Needs An Empty `<relativePath/>`
**Issue:** The build fails immediately with a non-resolvable parent.
**Root Cause:** Maven looks for `../multiroom-extension-starter` by default, which exists only
inside the monorepo.
**Prevention Rule:** Keep `<relativePath/>` empty so the parent resolves from `~/.m2`, and keep the
starter installed there.

### ⚠️ A Successful Upstream `install` Can Leave An Empty JAR In `.m2`
**Issue:** Compilation fails with `package multiroom.api.model does not exist` although the API
plainly has it, right after an upstream install reported success.
**Root Cause:** Observed 2026-09-20 upstream: the installed `multiroom-api-<version>.jar` contained
only its 7 `META-INF` entries. A reactor build there keeps working because it reads
`target/classes`; this repository has no such fallback.
**Prevention Rule:** Inspect the artifact before debugging imports —
`unzip -l ~/.m2/repository/ai/multiroom/multiroom-api/<version>/multiroom-api-<version>.jar` should
list ~70 entries, not 7. Re-run the upstream install.
