# HeadlessRestore: SDK-Owned Debug Integration

**Experimental fork branch only. Not production-tested or approved for shipping.
No upstream Android SDK PR is intended.**

Package `com.salesforce.samples.headlessrestore`. This is a thin
consumer of the actual SalesforceSDK and SalesforceAnalytics source projects,
not a standalone provider implementation. Real Salesforce authentication is
blocked. Synthetic metadata recovery ends in `AUTH_BLOCKED`, not a session.
SDK main/release dependency changes are deliberate research integration only;
they have no production or shipping approval.
Restore code sends no network requests, verifies no real assertion, and makes no
Auth, DPoP, App Attestation, REST or refresh calls. SDK dependencies may contribute
INTERNET permission; that is not evidence of a restore request.

## Build

From the Android repository root using its wrapper and JDK 17:

```bash
./gradlew -p native/NativeSampleApps/HeadlessRestore \
  :app:testDebugUnitTest :libs:SalesforceSDK:testDebugUnitTest \
  :app:assembleDebug :app:assembleDebugAndroidTest \
  :libs:SalesforceSDK:assembleRelease :app:lintDebug
```

The isolated settings map only SDK and Analytics, reuse the repository version
catalog, and map the root `buildSrc` publishing convention. They do not include
the root settings or downgrade SDK dependencies. Normal dependency downloads
are permitted; `--offline` is optional after caches are populated. SDK host tests
live in `libs/SalesforceSDK/unit-tests`, debug support in
`libs/SalesforceSDK/debug`, both outside the legacy recursive main `src` tree.

Artifacts:

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`
- `app/build/reports/tests/testDebugUnitTest/index.html`
- `../../../libs/SalesforceSDK/build/reports/tests/testDebugUnitTest/index.html`
- `../../../libs/SalesforceSDK/build/outputs/aar/SalesforceSDK-release.aar`
- `app/build/reports/lint-results-debug.html`

## Behavior And Safety

Debug Application calls `SalesforceSDKManager.initNative` with the actual
`MainActivity : SalesforceActivity`. The normal delegate requests a REST client;
the app never disables `isBuildRestClientOnResumeEnabled` or substitutes a login
destination. SDK's no-account path checks host `FLAG_DEBUGGABLE` and explicit
boolean manifest metadata `com.salesforce.androidsdk.DEBUG_SYNTHETIC_RESTORE`.
Other hosts remain opt-out by default and valid existing accounts take their
unchanged client path before the gate. Every enabled outcome suppresses automatic
login, including no credential, error, timeout, cancellation and subsequent
resume. No session or authenticated callback is fabricated.

The SDK owns one process-scope get-only attempt shared by startup, debug queries
and the debug backup agent. Observers await the same result; rotation or observer
cancellation does not cancel the operation. Explicit debug cancellation does.
Ordinary resumes retain the immutable original startup attempt and never retry it.
Gated enroll/clear operations wait for active work to terminate (including cancelled
work) without inheriting its cancellation, and supersede the destination-query
cache. Mutation caller cancellation still propagates. Explicit destination queries
after mutation read the provider again; query status never reports a source-operation
status or stale pre-mutation recovery. Non-triggering `started`, `status` and
`awaitExisting` debug observers cannot initialize or start a provider query. Provider
work has an eight-second cooperative timeout; an uncooperative provider or stalled
filesystem cannot be forcibly interrupted. Results distinguish `AUTH_BLOCKED`,
`NO_CREDENTIAL`, `METADATA_ERROR`, `ERROR`, `TIMEOUT`, `CANCELLED`, and
`EVIDENCE_ERROR`. The internal observable result retains the parsed synthetic
domain for assertions, but evidence retains only its SHA-256 hash.

`RestoreBackupAgent` and its manifest registration exist only in app debug. It
uses synchronous `runBlocking(Dispatchers.IO)` into SDK debug support without an
SDK singleton or custom Application dependency. Restricted restoration contexts
use `applicationContext ?: context`. No default SDK backup agent is installed.

All synthetic create, write and clear helpers live in SDK debug sources, absent
from the release AAR. Public debug support exposes query/status/cancel/enroll/clear
and sanitized evidence. Mutation requires the exact selected instrumentation
method plus matching operation/gate arguments; launcher extras cannot mutate.
An attempted marker is written before creation. Existing local markers or any
provider response block repeated enrollment unless replacement is explicitly
authorized. Cloud is tried first; only `E2eeUnavailableException` permits D2D-only
fallback. Source verifies boolean support/write, identical credential ID and exact
payload readback. Writes select exactly one `allowCredentials` descriptor.

The fixed RP is `restore.example.com`; runtime fixture metadata contains only
`version`, random `syntheticMyDomain` under `example.com`, and random
`sourceMarker`. Parsing bounds responses and decoded blobs (16 KiB) and rejects
trailing content, invalid UTF-8 and real Salesforce hosts. Assertions never enter
files or logs. Source fixture, attempted/verified markers and sanitized bounded
evidence remain private in `noBackupFilesDir`. Only the exact nonsecret
`files/restore-sentinel.txt` is included in cloud/D2D/legacy backup rules; its text
is `synthetic app-data callback sentinel v1\n`. It does not transfer the key.

## Instrumentation Status

Physical-device Studio D2D simulation passed on 2026-12-17. Pixel 8 Pro
(Android 17/API 37, GMS 26.49.65) source enrollment returned `SOURCE_VERIFIED`
using the E2EE-unavailable D2D-only fallback. Studio export/import to Samsung
SM-S938U1 (Android 17/API 37, GMS 26.49.34) recovered the same 157-byte payload,
domain hash and credential-ID hash in the background callback, destination
get-only test and foreground launcher. Both selected destination tests passed.
Source fixture/markers were absent on destination; launcher recreation requested
no LoginActivity intents, created no LoginActivity, and published no SDK account.
All recovery outcomes were `AUTH_BLOCKED`, not authenticated sign-in.

The fresh-process launcher test proves the SDK delegate starts work, recreates
the actual activity and observes existing work without initiating retrieval.
This measured run does not cover real assertion signature verification, real
Auth/DPoP/App Attestation, consumer setup-wizard transfer, cloud recovery, or the
entire timeout/cancellation/failure matrix. Prior host tests/build evidence is
separate from these device results. The companion Workspace spike execution
record contains sanitized correlations and exact artifact hashes.

An earlier Pixel 4 XL (Android 13) source enrollment passed, but Studio rejected
backup because its parser reads `pkgFlags` while that device exposes application
debug flags under `flags`. No transfer pass is claimed for that device. No phone
was reset, and no account, lock or backup setting was deliberately changed by
the operator/agent; Studio manages temporary simulation configuration itself.

Keep Studio `.backup` exports private and outside version control. The local
`application.backup` is ignored and retained only for this test, not a PR artifact.

After separate device and mutation approval, select a single provider test with
these exact instrumentation arguments (do not run the whole provider class):

| Method on `com.salesforce.samples.headlessrestore.ProviderLifecycleTest` | operation | gate |
| --- | --- | --- |
| `sourceEnroll` | `source` | `I_UNDERSTAND_SYNTHETIC_CREATE` |
| `destinationGetOnly` | `destination` | `GET_ONLY` |
| `clearSource` | `clear` | `I_AUTHORIZE_SYNTHETIC_CLEAR` |

The runner `class` argument must be the full `Class#method`. Replacement additionally
requires `replace=I_AUTHORIZE_REPLACEMENT`. Expected source status is
`SOURCE_VERIFIED`; destination metadata recovery is `AUTH_BLOCKED`.

Destination selection additionally requires independently recorded source values:
`expectedPayloadSha256`, `expectedDomainSha256`, `expectedCredentialSha256`
(64 lowercase hex characters each), and `expectedPayloadBytes` (decimal size).
These nonsecret expectations must come from verified source evidence, not from
the destination response. All four must match both the returned SDK query's
sanitized evidence and its correlated durable run snapshot. The destination must
have no `source-fixture.json`, `source-attempted` or `source-verified` before or
after retrieval. No expected hash, raw domain or fixture is injected into provider
requests. Missing/malformed expectations or any marker fail closed.

The opt-out positive launcher test requires a separately built
`-PsyntheticRestoreOptIn=false` debug APK and exact selection
`com.salesforce.samples.headlessrestore.LauncherRestoreTest#optOutRequestsRealLoginButSafeInterceptorPreventsItsCreation`
with `gate=SAFE_LOGIN_INTERCEPT`. It installs an Espresso intent interceptor before
launch, proves the real configured LoginActivity intent was requested and blocks
creation so real login cannot run. Never manually launch the opt-out APK as a
synthetic restore test. Default builds remain opted-in.

Real integration still requires approved server registration/challenge/assertion
contracts, RP/native origin and org/user/client binding, destination DPoP/PKCE
continuation, SDK background-safe completion and account publication, revocation
and deregistration policies. Nothing here claims those stages work. Workspace
Q3/runbook documentation is maintained separately.
