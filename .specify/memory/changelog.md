# Changelog: Sonora TTS

## Merged Features Log

Newest first.

### The Hub Removes A Failed Announcement's Input (no feature number) — 2026-12-06
**Branch:** `backlog-adopt-hub-041-remove-input` (adopts hub feature HUB-041)
**Release:** `multiroom-tts` 0.1.14, requires `multiroom-api` 0.1.35 (HUB-041)

**What changed:**

- The announcement's route sets `RouteOptions.removeInputIfStartFails`; when `createRoute` fails the hub
  removes the input under the lock a stored-input promotion uses, so `abandon` no longer deletes an input
  a client promoted meanwhile. `abandon` still unregisters when `createRoute` was never reached
- Starter parent and `multiroom.require_api_version` raised to 0.1.35 (manifest `[0.1.35,0.2.0)`), CI
  `HUB_REF` moved to the hub's 0.1.35 commit; backlog item `remove-input-if-start-fails.md` deleted

**Verification:** `mvn verify` 756 tests, 0 failures (2026-12-06)

### A Chime Before An Announcement (no feature number) — 2026-11-15
**Branch:** `backlog-adopt-hub-040-chime` (adopts hub feature HUB-040)
**Release:** `multiroom-tts` 0.1.13, requires `multiroom-api` 0.1.34 (HUB-040)

**What changed:**

- Optional `chime` on `POST /api/tts/speak` (a chime id from the hub's `GET /api/v2/chimes`, or
  `none`), and `multiroom.tts.playback.chime` as its default; the request wins; with neither the target's
  own chime setting decides. Passed to the hub as `RouteOptions.chime`
- A requested id the hub has not loaded is 400 `INVALID_REQUEST` (`Unknown chime '<id>'. Loaded: …`)
  before synthesis, checked against `ChimeService` because the route is created later on the queue worker
- A configured id the hub has not loaded logs `TTS_DEFAULT_CHIME_UNKNOWN` at WARN at start-up and is not
  sent; a blank one aborts start-up
- Starter parent and `multiroom.require_api_version` raised to 0.1.34 (manifest `[0.1.34,0.2.0)`), CI
  `HUB_REF` moved to the hub's 0.1.34 commit; backlog item `adopt-route-chime.md` deleted

**Verification:** `mvn verify` 756 tests, 0 failures (2026-11-15); on the Pi 2026-11-15 with
`piper-local` on `office`: an unknown chime answered 400, `tritone` played from the call level, `none`
played without one

### Overtaken Announcements Logged Quietly (no feature number) — 2026-11-06
**Branch:** `hub-037-expected-refusal-logs` (follows hub feature HUB-037)
**Release:** `multiroom-tts` 0.1.12, requires `multiroom-api` 0.1.33 (HUB-037)

**What changed:**

- An announcement whose route the hub refuses with `ExpectedRouteRefusalException` (a newer command
  stopped it, or its source ended, while it started) logs `TTS_PLAYBACK_OVERTAKEN announcementId=
  target= kind=` at DEBUG without a stack trace, instead of `TTS_PLAYBACK_FAILED` at ERROR. It still
  ends through `abandon`: one failed playback counted, input unregistered, queue signalled once
- Every other `RuntimeException` from `createRoute` is still `TTS_PLAYBACK_FAILED` at ERROR
- Starter parent and `multiroom.require_api_version` raised to 0.1.33 (manifest
  `[0.1.33,0.2.0)`), CI `HUB_REF` moved to a 0.1.33 hub commit; `docs/metrics.md` notes the new log
  line under `tts_playbacks_total`

**Verification:** `mvn verify` 743 tests, 0 failures (2026-11-06); behaviour checked on the Pi
2026-11-05

### 010 Warm The Cache Without Playback — archived 2026-11-01
**Branch:** `010-cache-warm-without-playback`
**Spec:** [.specify/archive/010-cache-warm-without-playback/spec.md](../archive/010-cache-warm-without-playback/spec.md)
**Release:** `multiroom-tts` 0.1.11 (tag `v0.1.11`, PR #10), still requires `multiroom-api` 0.1.29

**What was added:**

- `POST /api/tts/cache/warm`: synthesizes and stores a phrase and plays nothing; answers
  `{"cacheHit": bool}`; a stored phrase is a free hit that counts as just used, so a caller keeps a
  list ahead of eviction by re-warming it
- A later speak of the same text and resolved settings is a cache hit on any target, with no provider
  call, because warm and speak share one cache identity step
- `CACHE_WRITE_FAILED` (503) when the audio could not be stored, including an entry evicted by its
  own store; no temporary-file fallback
- `tts_cache_warm_total` (outcome, error, provider), separate from the announcement and cache lookup
  metrics
- Caller guidance in `docs/configuration.md` and the metric in `docs/metrics.md`

**New Components:**

- `WarmCommand`, `WarmRequest`, `WarmResponse`; `TtsService.warm`; `TtsMetrics.cacheWarmed` and
  `cacheWarmFailed`; the `TtsCacheApi` branch in `TtsExceptionHandler`

**Superseded:** none

**Tasks Completed:** 40/40 tasks (T038-T040 on production: deploy check, silent warm-up and refusals,
audible check on `office`; recorded in the feature's `verification.md`)

### 009 Announcement Route Volume And Ducking Level — archived 2026-10-25
**Branch:** `034-route-volume-ducking-level` (named after hub feature 034)
**Spec:** [.specify/archive/009-route-volume-ducking-level/spec.md](../archive/009-route-volume-ducking-level/spec.md)
**Release:** `multiroom-tts` 0.1.10, requires `multiroom-api` 0.1.29 (hub feature 034)

**What was added:**

- `routeVolume` (0-100) and `duckingLevelDb` (-60.0 to 0.0) on `POST /api/tts/speak`; out-of-range
  values and a level with `mix` answer 400 `INVALID_REQUEST` before synthesis
- `playback.route-volume` and `playback.ducking-level-db` defaults, validated at start-up; the
  ducking default is never sent for `mix`; both resolved when the request is accepted
- The values reach the hub through `RouteService.createRoute(..., RouteOptions)`

**New Components:**

- No new classes: `SpeakRequest`, `AnnounceCommand`, `AnnouncementTask`, `PlaybackProperties`,
  `TtsProperties` and `TtsService` carry two more fields

**Tasks Completed:** none recorded (009 kept no tasks document; verification in its
`verification.md`)

### 008 Answer A Malformed Target Name With 400, Not 500 — archived 2026-10-15
**Branch:** `008-malformed-target-name`
**Spec:** [.specify/archive/008-malformed-target-name/spec.md](../archive/008-malformed-target-name/spec.md)
**Release:** `multiroom-tts` 0.1.7, still requires `multiroom-api` 0.1.21 (adapts to hub 026)

**What was added:**

- A `targetName` that breaks the hub's ID rule answers 400 `TARGET_NOT_FOUND` ("… (not a valid
  ID)") in the contract's `ErrorResponse` shape and is counted under `TARGET_NOT_FOUND`, instead of
  escaping as a 500 counted as `INTERNAL` once hub 026 removed its global exception mapper
- The ID rule is stated in the `targetName` OpenAPI description

**New Components:**

- `TtsService.parseTargetId` (private); no new class, code, field or metric

No `tasks.md`: the fix skipped plan and tasks; its `plan.md` was written afterwards for archival,
and what was run is in its `verification.md`.

### 007 An Announcement That Fails To Start Ends Once, As A Failure — archived 2026-10-15
**Branch:** `007-failed-start-cleanup`
**Spec:** [.specify/archive/007-failed-start-cleanup/spec.md](../archive/007-failed-start-cleanup/spec.md)
**Release:** `multiroom-tts` 0.1.6, still requires `multiroom-api` 0.1.21 (no bump; identical on a
0.1.22 hub)

**What was added:**

- An announcement whose route the hub admitted and then failed to start is reported once, as
  `TTS_PLAYBACK_FAILED` (ERROR, with the exception), with one failed playback and one queue signal —
  no longer also as `TTS_PLAYBACK_COMPLETED` with a second queue signal, which hub 024's end-of-route
  notice for failed starts had caused
- The extension keeps removing a refused or failed start's input itself (the hub auto-removes only
  after a route went live); an "is not registered" answer is DEBUG, any other failure stays WARN
- Refusals and normally completed announcements unchanged; `docs/metrics.md` states that an admitted
  route that failed to start counts as `failed`

**New Components:**

- No new class. `PlaybackCompletionListener.onRouteDestroyed` ignores a route with no `startedAt`;
  `cancel` returns whether it removed the entry; `TtsService.abandon` is idempotent and signals the
  queue only when `cancel` removed it

**Tasks Completed:** 31/31 tasks — T030 closed without a hub backlog item: sonora-multiroom
`d7f3b46` already documents that `startedAt == null` means the route never went live

### 006 Announcements Over What Is Playing (Ducking) — archived 2026-10-15
**Branch:** `006-announcement-ducking`
**Spec:** [.specify/archive/006-announcement-ducking/spec.md](../archive/006-announcement-ducking/spec.md)
**Release:** `multiroom-tts` 0.1.5, requires `multiroom-api` 0.1.21 (multiroom-ai 023; host first)

**What was added:**

- An announcement joins its target beside whatever plays there instead of stopping the target's
  routes and recreating them afterwards: in `duck-others` (default; the host lowers the rest and
  restores it) or `mix` (equal level). Accepting it into the queue changes nothing audible
- The playback mode per request (`playbackMode`) and by configuration
  (`multiroom.tts.playback.default-mode`); only `duck-others` and `mix`, case-insensitive; anything
  else is 400 `INVALID_REQUEST` before any synthesis, or a start-up fault. Not part of the cache key
- A route the host refuses (route limit) releases everything the announcement reserved, unregisters
  its input, is logged `TTS_PLAYBACK_REFUSED` at WARN with the host's reason and output, counts as a
  failed playback and is not retried; the queue moves on
- Group announcements stay one route; queues stay per target, so overlapping targets may play at
  once, the newer on top
- README, `docs/configuration.md`, `docs/metrics.md` and REST contract v0.1.5 updated

**New Components:**

- `PlaybackMode` and `PlaybackProperties` in `multiroom.tts.config`; `playbackMode` on
  `SpeakRequest`, `AnnounceCommand` and `AnnouncementTask` (which lost its route snapshot)
- Removed: `TtsService.snapshotAndStopExistingRoutes`, `PlaybackCompletionListener.restoreRoutes` and
  the listener's `RouteService` dependency
- Starter parent and `multiroom.require_api_version` raised to 0.1.21

**Superseded:**

- RETIRED: 001/SC-006 (from .specify/archive/001-tts-extension/spec.md) → replaced by 006/SC-002. Reason: the route restore it timed no longer exists (006/FR-002); the host's ducking release, measured by 006/SC-002, took its place
- RETIRED: entity "Announcement task" — 001's definition (from .specify/archive/001-tts-extension/data-model.md; directory-level ref only) → replaced by 006's definition of "Announcement task". Reason: the task carries the playback mode instead of a route snapshot; the bounded-queue sentence was kept

**Tasks Completed:** 36/36 tasks — including T035 (local-core smoke run against the 023 host) and
T036 (production verification, results recorded in the pull request)

### 005 TTS Metrics — archived 2026-10-15

**Branch:** `005-tts-metrics`
**Spec:** [.specify/archive/005-tts-metrics/spec.md](../archive/005-tts-metrics/spec.md)
**Release:** `multiroom-tts` 0.1.4, still requires `multiroom-api` 0.1.18 (no upstream change)

**What was added:**

- `tts_*` metrics in the host's Micrometer registry, on the host's existing `/actuator/prometheus`:
  announcements by outcome, error code, rejection reason and (configured) provider; synthesis time
  per provider as a histogram reaching the longest timeout; characters sent by part and billing
  tier, and seconds of audio returned; cache hits and misses, size, entries and limit; queue depth
  per target; playbacks started and failed
- Billable usage defined and measured once, in `TtsService.synthesize` before the provider call,
  with the billing tier — groundwork for a later monthly character budget
- A queue rejection carries `queue_full` or `shutting_down` without changing the caller's
  `PROVIDER_ERROR`
- An unreadable speak body now answers the contract's `ErrorResponse` with `INVALID_REQUEST`
- Bounded tags only; no metrics, and no failure, when the host has no Micrometer; none with
  `multiroom.tts.enabled=false`
- Operator guide `docs/metrics.md`, linked from the README and `docs/configuration.md`

**New Components:**

- `multiroom.tts.metrics`: `TtsMetrics`, `MicrometerTtsMetrics`, `NoopTtsMetrics`, `SynthesisUsage`
- `QueueRejectedException`; `TtsProvider.type()` and `billingTier(settings)`;
  `ProviderType.configName()`; `ProviderRegistry.isConfigured(name)`;
  `AnnouncementQueueManager.depth(key)`
- Dependencies: `micrometer-core` (`provided`), `micrometer-registry-prometheus` (`test`)

**Tasks Completed:** 49/49 tasks — including T048 (local-core run) and T049 (production Pi check,
performed by the user)

### 004 Gemini TTS Provider — 2026-09-26 (archived 2026-09-26)

**Branch:** `004-gemini-tts-provider`
**Spec:** .specify/archive/004-gemini-tts-provider
**Release:** `multiroom-tts` 0.1.3, still requires `multiroom-api` 0.1.18 (no upstream change)
**Commit:** `d7bf31f`

**What was added:**

- A `google-gemini` provider type: Gemini-TTS through Google's Text-to-Speech `v1` endpoint with a
  service account token (route A), with a required model, voice and language per entry
- A style prompt per entry (`style-prompt`) and per request (`stylePrompt`, `""` turns the default
  off), stripped, sent separately from the text, and part of the cache key only when in effect —
  every existing cache entry stays a hit
- Speaking rate on 002's rules; pitch, `engine`, `extra-params` and an API key rejected at start-up;
  a warning when a Gemini entry is the default provider, since it has no free tier
- Voice listing for `google-gemini` from Google's own voice list (model as engine, no language,
  never used to check an announcement); listed voices of both Google types now show gender
- Setup guide, configuration reference, README and REST contract v0.1.3 updated; the Gemini planning
  note moved to `docs/archive/`

**New Components:**

- `GoogleGeminiTtsProvider`; in `provider.cloud.google`: `GoogleTtsClient` (shared Google
  plumbing extracted from `GoogleCloudTtsProvider`), `GeminiSettingsResolver`, `GeminiVoice`,
  `GeminiModel`, `GoogleSpeakingRate`
- `ProviderType.GOOGLE_GEMINI`; `model` and `stylePrompt` on `TtsProviderConfig`; `stylePrompt` on
  `SpeakRequest`, `AnnounceCommand`, `RequestedSettings`, `SynthesisSettings` and `CacheKey`
- A voice selector on `GoogleVoiceCatalogue`; `gender` on `CatalogueVoice` and `VoiceDescriptor`

**Tasks Completed:** 67/67 tasks — including T053 (local-core smoke run with a real key, merge gate
part 2) and T054 (production Pi check of the Gemini 24 kHz path and the unedited classic entry)

### 003 Google Cloud Service Account Authentication — 2026-09-25 (archived 2026-09-25)

**Branch:** `003-google-service-account-auth`
**Spec:** .specify/archive/003-google-service-account-auth
**Release:** `multiroom-tts` 0.1.2, still requires `multiroom-api` 0.1.18 (no upstream change)
**Commits:** `750e1f2` (feature), `ef9612a` and `f308964` (docs)

**What was added:**

- `service-account-key-file` on a `google-cloud` entry, as the alternative to `api-key` (exactly one
  of the two). Synthesis and the voice catalogue then carry a short-lived bearer token
- The key file is read and validated once at start-up; every credential fault aborts start-up
  naming the entry and the resolved path, and start-up still contacts nothing
- One token per entry, renewed 5 minutes before expiry, one fetch for concurrent requests, a
  single renew-and-resend on 401, and the voice catalogue's back-off for an unreachable token
  service
- Google's explanation — including the OAuth error shape — in every token failure, with no new
  error code and no secret in any output
- Setup guide: a service account in the API's own project needs no role; Service Usage Consumer
  fixes a cross-project 403

**New Components:**

- `provider.cloud.google`: `GoogleCredential`, `ServiceAccountKey`, `ServiceAccountAssertion`,
  `GoogleTokenExchange`, `GoogleAccessTokenCache`, `TokenFailure`; `GoogleErrorBody` reads OAuth
  errors
- Test helper `TestServiceAccountKeys` (key pairs generated per test, none committed)

**Tasks Completed:** 39/39 tasks

### 002 Google Cloud Voice Selection — 2026-09-25 (archived 2026-09-25)

**Branch:** `002-google-voice-selection`
**Spec:** .specify/archive/002-google-voice-selection
**Release:** `multiroom-tts` 0.1.1, still requires `multiroom-api` 0.1.18 (no upstream change)
**Commit:** `25f8b35`

**What was added:**

- Google's own error message in every `google-cloud` failure, and the language taken from a full
  voice name — fixes the 2026-09-24 Ukrainian announcement that failed with a bare `HTTP 400`
- Google voices by full name or by engine + language + short name, case-insensitive, with a
  default engine and language per entry; pre-002 configurations start unchanged
- A per-entry voice catalogue (24 h TTL, 60 s failure back-off, never fetched at start-up) that
  rejects an unknown voice with `INVALID_VOICE` and the list of valid ones, and is skipped when
  unreachable
- Pitch and speaking rate for `google-cloud`, per entry and per request, in the cache key
- `GET /api/tts/providers/{name}/voices`, filterable by language and engine

**New Components:**

- `provider.cloud.google`: `GoogleEngine`, `GoogleLanguage`, `GoogleVoiceName`,
  `GoogleVoiceResolver`, `GoogleVoiceCatalogue`, `CatalogueVoice`, `GoogleErrorBody`
- `TtsProvider.resolveSettings`, `RequestedSettings`, `SynthesisSettings`,
  `DefaultSettingsResolution`, `VoiceCatalogueProvider`
- `VoiceQueryService`, `TtsVoiceController`, `VoiceListResponse`, `VoiceCatalogueProperties`
- Error codes `INVALID_VOICE` (400) and `VOICE_CATALOGUE_UNAVAILABLE` (503)
- JaCoCo 80 % coverage gate in `mvn verify`

**Breaking for operators:** a `google-cloud` `engine` used as a free-text cache label now aborts
start-up unless it names a recognized engine; `extra-params` on `google-cloud` must be empty.

**Tasks Completed:** 70/70 tasks

### 001 TTS Extension — 2026-09-24 (archived 2026-09-25)

**Branch:** `001-tts-extension` (`021-tts-extension` in `multiroom-ai` before the move)
**Spec:** .specify/archive/001-tts-extension
**Release:** `multiroom-tts` 0.1.0, requires `multiroom-api` 0.1.18
**Commit:** `7967629`

**What was added:**

- Spoken announcements on one output (`SINGLE_OUTPUT`) or an output group (`OUTPUT_GROUP`), with
  the target's prior routes restored when the announcement's route is destroyed
- Several named providers with a default and per-request provider, voice and language overrides
- A persistent on-disk LRU cache keyed by text, provider, engine, voice, language and target format
- An in-memory per-target queue that orders playback; synthesis and conversion stay in the request,
  so every failure is reported synchronously with a code and a 400/503
- Fail-fast on configuration faults; no provider contacted at start-up

**New Components:**

- `TtsAutoConfiguration` (the entry point) and `TtsProperties`
- Providers: `OpenAiTtsProvider`, `GoogleCloudTtsProvider`, `PiperTtsProvider` (piper1-gpl),
  `LocalHttpTtsProvider`, behind `TtsProvider` + `ProviderRegistry`
- `AudioConverter`, `WavFileWriter`, `TtsInputResolver` (`tts://` → `file://`)
- `FilesystemAudioCache`, `AnnouncementQueueManager`, `TtsService`, `PlaybackCompletionListener`
- REST: `POST /api/tts/speak`, `DELETE /api/tts/cache`, `GET /api/tts/cache/stats`, with the
  scoped `TtsExceptionHandler`

**Tasks Completed:** 70/74 tasks — open: T028a (SC-001 timing), T032a (SC-002 on the Pi), T041a
(SC-007 timing), T058 (quickstart end to end on a live host, SC-004/SC-006)
