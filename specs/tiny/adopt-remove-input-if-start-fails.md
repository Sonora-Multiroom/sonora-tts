# TinySpec: Let the hub remove the announcement's input when its start fails (adopts HUB-041)

**Branch**: backlog-adopt-hub-041-remove-input
**Date**: 2026-12-06
**Status**: implemented and deployed to the Pi as 0.1.14
**Complexity**: small

## What

HUB-041 (API 0.1.35) adds `RouteOptions.removeInputIfStartFails`: core removes a route's auto-remove input
when the start fails, under the lock that promotion to a stored input uses. `TtsService.abandon` now
unregisters the input itself, which can delete an input a client promoted meanwhile. Set the option and
stop unregistering after a failed `createRoute`. Replaces the backlog item `remove-input-if-start-fails.md`.

## Context

| File | Role |
|------|------|
| `pom.xml` | Parent and `multiroom.require_api_version` 0.1.35; version 0.1.14 |
| `.github/workflows/test.yml` | `HUB_REF` to `d5b5952f3a34d7beaa0c371cff42c3161fc2907d` (last hub commit at 0.1.35) |
| `service/TtsService.java` | `activate` sets the option; `abandon` stops unregistering after `createRoute` was called |
| `service/TtsServiceTest.java` | Tests that expect `unregisterInput` after a failed start |
| `AGENTS.md`, `.specify/memory/{spec,plan,changelog}.md` | Rule 4, the "Never Unregister" gotcha, master docs |
| `docs/backlog/remove-input-if-start-fails.md`, `INDEX.md` | Delete the item and its row |

## Requirements

1. The announcement's route is created with `removeInputIfStartFails(true)`.
2. When `createRoute` throws (refusal, overtaken or any other failure), `abandon` does not call
   `unregisterInput`; it still counts the failure, cancels tracking and signals the queue once.
3. A failure before `createRoute` is reached (input registered, route not requested) still unregisters
   the input, since the hub has no route start to clean up after.
4. A route that went live still ends through `autoRemove` only; no `unregisterInput` call.
5. The JAR declares `Require-API-Version: [0.1.35,0.2.0)`.

## Plan

1. Raise parent, `require_api_version` (0.1.35) and version (0.1.14); move `HUB_REF`.
2. In `activate`, add `.removeInputIfStartFails(true)` to the options; record whether `createRoute` was
   reached and pass that to `abandon`.
3. In `abandon`, call `unregisterInput` only when `createRoute` was not reached; reword its Javadoc.
4. Update tests, `AGENTS.md`, master spec/plan/changelog; delete the backlog item and index row.

## Tasks

- [X] Raise POM parent, `require_api_version` and version; move CI `HUB_REF`
- [X] Set the option; skip `unregisterInput` after a `createRoute` failure; reword Javadoc
- [X] Tests: option is set on the route; refusal, overtaken and failed starts do not unregister; failure before `createRoute` still does; one queue signal each
- [X] Docs, `AGENTS.md`, master spec/plan/changelog; delete backlog item and index row
- [X] `mvn verify`; check the manifest
- [X] On the Pi (with permission): deploy 0.1.14, then a `piper-local` announcement on `office` that the hub refuses (route cap or input already on the output), and confirm no `tts-` input is left

## Done When

- [X] All tasks checked off
- [X] `mvn verify` passes (756 tests, 0 failures, 2026-12-06), no `w/crlf` in `git ls-files --eol`
- [X] Manifest reads `Require-API-Version: [0.1.35,0.2.0)`
- [X] On the Pi (2026-12-06): 0.1.14 deployed, hub restarted, `tts` ACTIVE requiring `[0.1.35,0.2.0)`.
      `office` (volume 25, restored to 30; the restart had set it to 75), `piper-local`: a normal
      announcement started and completed. With `office` disabled (re-enabled afterwards) the hub refused
      it (`TTS_PLAYBACK_REFUSED reason=OUTPUT_DISABLED`), removed the input itself ("Auto-removing input
      tts-…: nothing uses it"), and no unregister warning followed. Afterwards: no routes, no `tts-` input,
      no ALSA device open, `audio.output.routes` 0 for `office`
