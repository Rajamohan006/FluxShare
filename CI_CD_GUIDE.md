# FluxShare CI/CD Pipeline — Complete Documentation & Interview Guide

> **Project:** FluxShare (P2P LAN File-Sharing Android App)
> **Repo:** https://github.com/Rajamohan006/FluxShare
> **Stack:** Kotlin · Jetpack Compose · Hilt · Room · GitHub Actions

---

## Table of Contents

1. [What is CI/CD?](#1-what-is-cicd)
2. [Pipeline Architecture Overview](#2-pipeline-architecture-overview)
3. [File Structure](#3-file-structure)
4. [The Version Catalog (`libs.versions.toml`)](#4-the-version-catalog-libsversionstoml)
5. [Build Configuration Changes](#5-build-configuration-changes)
6. [CI Workflow Deep Dive (`android-ci.yml`)](#6-ci-workflow-deep-dive-android-ciyml)
7. [CD Workflow Deep Dive (`android-cd.yml`)](#7-cd-workflow-deep-dive-android-cdyml)
8. [Secrets & Security](#8-secrets--security)
9. [Gradle Build Cache & Performance](#9-gradle-build-cache--performance)
10. [Code Coverage with JaCoCo](#10-code-coverage-with-jacoco)
11. [Code Quality with SonarCloud](#11-code-quality-with-sonarcloud)
12. [GitFlow Branch Strategy](#12-gitflow-branch-strategy)
13. [Interview Questions & Answers](#13-interview-questions--answers)

---

## 1. What is CI/CD?

**CI (Continuous Integration)** means every time a developer pushes code, an automated
system immediately builds it, runs tests, and checks quality. Problems are caught within
minutes — not days.

**CD (Continuous Delivery / Deployment)** means once code is ready, the system
automatically packages it, signs it, and distributes it to testers or users — without
manual steps.

```
Developer writes code
        ↓
git push
        ↓
CI: Build → Test → Lint → Coverage → Quality Gate
        ↓ (if all green)
CD: Sign → Distribute to Testers / Deploy to Play Store
```

**Without CI/CD (the old way):**
- Developer builds manually on their machine
- "It works on my machine" — different environments produce different results
- Testing is forgotten or done manually before release
- Releases are stressful, manual, and error-prone

**With CI/CD (FluxShare's way):**
- Every commit is automatically validated
- Releases are one `git tag` command
- Signing keys never touch a developer's machine
- Every build is reproducible and traceable

---

## 2. Pipeline Architecture Overview

FluxShare uses **two workflows** — intentionally separated by responsibility:

```
┌─────────────────────────────────────────────────────────────────┐
│                    ANDROID CI WORKFLOW                          │
│  Triggers: push to feature/*, develop  |  Any Pull Request      │
│                                                                 │
│  Step 1: Checkout (full git history)                            │
│  Step 2: JDK 17 setup                                           │
│  Step 3: Gradle setup + cache                                   │
│  Step 4: assembleDebug          ← does it compile?             │
│  Step 5: testDebugUnitTest      ← do tests pass?               │
│  Step 6: lintDebug              ← any code smells?             │
│  Step 7: jacocoTestReport       ← how much is tested?          │
│  Step 8: SonarCloud scan        ← deep quality analysis        │
│  Step 9: Quality Gate check     ← pass or BLOCK the PR?        │
└─────────────────────────────────────────────────────────────────┘

┌─────────────────────────────────────────────────────────────────┐
│                    ANDROID CD WORKFLOW                          │
│  Triggers: push to release/**, hotfix/**  |  Tags v*.*.*        │
│                                                                 │
│  Job 1: build-sign                                              │
│    - Compute version (tag → semver, branch → pre-release)      │
│    - Decode keystore from secret                                │
│    - bundleRelease + assembleRelease (signed)                   │
│    - Delete keystore immediately                                │
│    - Upload AAB + APK as artifacts (90 days)                    │
│                          ↓                        ↓             │
│  Job 2: distribute-firebase        Job 3: deploy-play-store     │
│    (release/**, hotfix/** only)      (v*.*.* tags only)         │
│    - APK → Firebase testers          - AAB → Play internal track│
│                                      - GitHub Release created   │
└─────────────────────────────────────────────────────────────────┘
```

### Branch → Pipeline Mapping

| Branch | CI Runs? | CD Runs? | Distributed To |
|---|---|---|---|
| `feature/*` | ✅ on push + PR | ❌ | — |
| `develop` | ✅ full CI + SonarCloud | ❌ | — |
| `release/*` | ✅ via PR | ✅ | Firebase App Distribution |
| `hotfix/*` | ✅ via PR | ✅ | Firebase App Distribution |
| `main` (via tag) | ✅ via PR | ✅ | Google Play Internal Track |

---

## 3. File Structure

```
FluxShare/
├── .github/
│   └── workflows/
│       ├── android-ci.yml        ← CI pipeline (build, test, lint, coverage, quality)
│       └── android-cd.yml        ← CD pipeline (sign, distribute, deploy)
│
├── gradle/
│   └── libs.versions.toml        ← Single source of truth for all versions
│
├── build.gradle.kts              ← Root: plugin declarations for all modules
├── app/
│   └── build.gradle.kts          ← App module: all build config, deps, signing, JaCoCo
│
├── gradle.properties             ← JVM heap, parallel builds, build cache
└── SETUP_GUIDE.md                ← Manual setup steps (secrets, Firebase, SonarCloud)
```

---

## 4. The Version Catalog (`libs.versions.toml`)

### What is it?

A TOML file that acts as the **single source of truth** for every library version in the
project. Defined in `gradle/libs.versions.toml`, referenced in all `build.gradle.kts`
files via type-safe aliases.

### Structure

```toml
[versions]
# Declare versions here — one place to update them
kotlin = "2.0.21"
room   = "2.6.1"

[libraries]
# Map a short alias to a full Maven coordinate
androidx-room-runtime = { group = "androidx.room", name = "room-runtime", version.ref = "room" }

[plugins]
# Same for Gradle plugins
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }
```

### How it's used in build files

```kotlin
// In app/build.gradle.kts — type-safe, IDE-autocompleted
implementation(libs.androidx.room.runtime)   // no string, no version number
alias(libs.plugins.kotlin.android)           // same for plugins
```

### Why we migrated

Before migration, versions were **hardcoded strings scattered everywhere**:
```kotlin
// Before — error-prone, hard to keep in sync:
implementation("androidx.room:room-runtime:2.6.1")
implementation("androidx.room:room-ktx:2.6.1")       // easy to miss one!
```

After migration — update **one line** in `libs.versions.toml` and everything syncs.

---

## 5. Build Configuration Changes

### 5.1 compileSdk Bug Fix

```kotlin
// BEFORE — INVALID. AGP rejects this. You cannot target APIs
// you haven't compiled against.
compileSdk = 34
targetSdk  = 36   // ← higher than compileSdk — CRASH

// AFTER — both 36. Rule: compileSdk >= targetSdk always.
compileSdk = 36
targetSdk  = 36
```

### 5.2 Kotlin 2.0 — Removing `composeOptions`

```kotlin
// BEFORE — Kotlin 1.9 way of managing Compose compiler:
composeOptions {
    kotlinCompilerExtensionVersion = "1.5.12"
}

// AFTER — completely removed. The kotlin-compose plugin
// (part of Kotlin 2.0) manages the Compose compiler automatically.
// No block needed.
```

### 5.3 CI-Driven Versioning

```kotlin
// BEFORE — static, someone has to remember to bump this manually:
versionCode = 1
versionName = "1.0"

// AFTER — CI overrides these via Gradle properties:
versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
versionName = project.findProperty("versionName") as String? ?: "1.0"
```

The CD workflow then passes:
```bash
./gradlew bundleRelease \
  -PversionCode=$GITHUB_RUN_NUMBER \   # e.g. 42 — always increases
  -PversionName=1.2.0                  # from git tag v1.2.0
```

### 5.4 Release Signing from Environment Variables

```kotlin
signingConfigs {
    create("release") {
        val ksPath = System.getenv("KEYSTORE_PATH")
        if (!ksPath.isNullOrBlank()) {
            storeFile     = file(ksPath)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias      = System.getenv("KEY_ALIAS")
            keyPassword   = System.getenv("KEY_PASSWORD")
        }
        // If env vars absent (local machine) → signing is skipped
        // → release build fails intentionally rather than producing
        //   an improperly signed or unsigned artifact silently
    }
}
```

### 5.5 gradle.properties Performance

```properties
org.gradle.jvmargs=-Xmx4096m   # 4 GB heap (was 2 GB — AGP 8.13 needs more)
org.gradle.parallel=true        # compile modules in parallel
org.gradle.caching=true         # reuse task outputs across builds
kotlin.incremental=true         # only recompile changed Kotlin files
```

---

## 6. CI Workflow Deep Dive (`android-ci.yml`)

### Trigger

```yaml
on:
  push:
    branches: ['feature/**', 'develop']
  pull_request:
    branches: ['**']   # All PRs, regardless of target branch
```

### Concurrency — Smart Cancellation

```yaml
concurrency:
  group: ci-${{ github.workflow }}-${{ github.ref }}
  cancel-in-progress: true
```

If you push 3 commits in 30 seconds, only the **last** commit's CI run continues.
The first two are cancelled automatically. This saves GitHub Actions minutes.

### Step-by-Step Explanation

#### Step 1 — Checkout with full history
```yaml
- uses: actions/checkout@v4
  with:
    fetch-depth: 0   # Full history, not just the last commit
```
`fetch-depth: 0` is required because SonarCloud needs the full git history to:
- Know which code is "new" (only gates on new issues by default)
- Show git blame annotations in the SonarCloud UI

#### Step 2 — JDK 17
```yaml
- uses: actions/setup-java@v4
  with:
    distribution: temurin
    java-version: '17'
```
AGP 8.x requires **JDK 17** to run its build tooling, even though the app bytecode
targets Java 11. The `jvmTarget = "11"` in Kotlin options controls the *output*
bytecode level, not the JDK running the build.

#### Step 3 — Gradle Setup + Cache
```yaml
- uses: gradle/actions/setup-gradle@v4
```
This action:
- Validates the `gradlew` wrapper checksum (security — prevents a tampered wrapper)
- Caches `~/.gradle/caches` and `~/.gradle/wrapper` between runs
- Can take a 5-minute build down to 30 seconds on cache hits

#### Step 4 — Debug Build
```bash
./gradlew assembleDebug --stacktrace
```
Fastest validation that the code compiles. If this fails, later steps are pointless.

#### Step 5 — Unit Tests
```bash
./gradlew testDebugUnitTest --stacktrace
```
Runs all JUnit4 tests in `src/test/`. These are **JVM-only** — no emulator, no device.
Fast (seconds to minutes) and fully reliable in CI.

#### Step 6 — Android Lint
```bash
./gradlew lintDebug --stacktrace
```
Lint checks for:
- API usage that doesn't exist on `minSdk` (would crash on old devices)
- Missing null checks on platform APIs
- Accessibility violations in layouts
- Performance anti-patterns

The SARIF report is uploaded to GitHub Code Scanning so lint warnings appear as
**inline annotations on the PR diff**.

#### Step 7 — JaCoCo Coverage
```bash
./gradlew jacocoTestReport --stacktrace
```
Generates:
- `jacocoTestReport.xml` → consumed by SonarCloud
- `jacocoTestReport/html/` → human-readable browser report

#### Step 8 — SonarCloud Analysis
```bash
./gradlew :app:sonar -Dsonar.token=$SONAR_TOKEN
```
Sends to SonarCloud:
- Source code (for static analysis)
- JaCoCo XML (for coverage display)
- Lint XML (for issue import)

SonarCloud then analyses: bugs, vulnerabilities, code smells, duplications, coverage.

#### Step 9 — Quality Gate
```yaml
- uses: sonarsource/sonarqube-quality-gate-action@master
  timeout-minutes: 5
```
Polls SonarCloud's API and **fails the CI run** (blocking the PR merge) if the
quality gate is breached. Default gate: new code must have >80% coverage, zero
new critical issues.

---

## 7. CD Workflow Deep Dive (`android-cd.yml`)

### Trigger

```yaml
on:
  push:
    branches: ['release/**', 'hotfix/**']
    tags: ['v*.*.*']
```

### No cancellation in CD

```yaml
concurrency:
  cancel-in-progress: false   # NEVER cancel a release build mid-flight
```

A partial artifact upload to Play Store is far worse than a slightly stale run.

### Job 1 — `build-sign`

#### Version Computation

```bash
CODE="${{ github.run_number }}"          # e.g. 42 — monotonically increasing

if [[ "$GITHUB_REF" == refs/tags/v* ]]; then
  NAME="${GITHUB_REF#refs/tags/v}"       # "v1.2.0" → "1.2.0"
else
  BRANCH_SLUG=$(echo "$GITHUB_REF#refs/heads/" | tr '/' '-')
  NAME="0.0.${CODE}-${BRANCH_SLUG}"     # "0.0.42-release-1-0-0"
fi
```

`GITHUB_RUN_NUMBER` is always increasing and unique per repo — perfect for
`versionCode` because Play Store **rejects** a new upload with the same or lower
`versionCode` as an existing one.

#### Keystore Handling

```bash
# Decode the base64-encoded keystore from the secret
echo "${{ secrets.KEYSTORE_BASE64 }}" | base64 --decode > "${{ runner.temp }}/release.keystore"

# ... build and sign ...

# ALWAYS delete it, even if the build failed
- name: Remove decoded keystore
  if: always()
  run: rm -f "${{ runner.temp }}/release.keystore"
```

The keystore **never exists as a file in the repo**. It lives as a base64 string
in a GitHub Secret, decoded to a temporary runner directory, and deleted immediately.

#### Build

```bash
./gradlew bundleRelease assembleRelease \
  -PversionCode=42 \
  -PversionName=1.2.0
```

- **AAB (Android App Bundle)** → required by Google Play Store
- **APK** → used by Firebase App Distribution (direct install by testers)

### Job 2 — `distribute-firebase`

Runs only when `release/**` or `hotfix/**` branches are pushed.

```yaml
- uses: wzieba/Firebase-Distribution-Github-Action@v1
  with:
    appId: ${{ secrets.FIREBASE_APP_ID }}
    serviceCredentialsFileContent: ${{ secrets.FIREBASE_SERVICE_ACCOUNT }}
    groups: internal-testers
    file: dist/apk/release/app-release.apk
```

Testers in the `internal-testers` group get an email notification with a direct
install link.

### Job 3 — `deploy-play-store`

Runs only when `v*.*.*` tags are pushed (i.e. a human has decided this is a release).

```yaml
- uses: r0adkll/upload-google-play@v1
  with:
    serviceAccountJsonPlainText: ${{ secrets.PLAY_SERVICE_ACCOUNT_JSON }}
    packageName: com.rajamohan.fluxshare
    releaseFiles: dist/bundle/release/*.aab
    track: internal    # NOT production — a human promotes it manually
    status: completed
```

**Why `internal` track and not `production`?** Auto-promoting to production is
dangerous — a human must review, test, and make a deliberate decision to go live.
The pipeline gets the build *to* internal; a human takes it further.

---

## 8. Secrets & Security

### The 8 Required GitHub Secrets

| Secret | What It Stores | Why It's a Secret |
|---|---|---|
| `KEYSTORE_BASE64` | Release keystore, base64-encoded | Compromise = anyone can publish as you |
| `KEYSTORE_PASSWORD` | Keystore password | Required to use the keystore |
| `KEY_ALIAS` | Key alias inside keystore | Identifies which key to sign with |
| `KEY_PASSWORD` | Key password | Required to use the signing key |
| `SONAR_TOKEN` | SonarCloud auth token | Allows posting analysis results |
| `FIREBASE_APP_ID` | Firebase Android App ID | Identifies the app in Firebase |
| `FIREBASE_SERVICE_ACCOUNT` | Firebase Admin SDK JSON | Auth for App Distribution API |
| `PLAY_SERVICE_ACCOUNT_JSON` | Play Developer API service account | Auth for Play Console API |

`GITHUB_TOKEN` is injected **automatically** by GitHub Actions — you never create it.

### Security Principles Applied

1. **Secrets never in source code** — all credentials are GitHub Secrets
2. **Keystore decoded to temp dir** — `${{ runner.temp }}` is an ephemeral directory
3. **Keystore always deleted** — `if: always()` ensures deletion even on build failure
4. **Least privilege** — Play service account gets only "Release Manager" permission,
   not full Play Console admin access
5. **`apply false` in root** — plugins declared but not active in root; only activated
   in the module that actually needs them

### How to Encode Your Keystore

```bash
# macOS
base64 -i release.keystore | pbcopy   # copies to clipboard

# Linux
base64 -w0 release.keystore > keystore.b64   # -w0 = no line breaks (important!)
```

Line breaks in base64 will **corrupt the decode** on the CI runner. Always use `-w0`
on Linux.

---

## 9. Gradle Build Cache & Performance

### What is the Build Cache?

Gradle computes a **hash of every task's inputs** (source files, classpath, flags).
If the same hash was seen before, it reuses the cached output instead of re-running.

```
First run:  compileDebugKotlin → runs for 2 min → stores result
Second run: compileDebugKotlin → inputs unchanged → FROM-CACHE (0 seconds)
```

### FluxShare Build Cache Results

On our third local build attempt:
```
BUILD SUCCESSFUL in 24s
67 actionable tasks: 34 executed, 33 FROM-CACHE
```

33 tasks served from cache — taking what would be a 3+ minute build down to 24 seconds.

### CI Cache via `setup-gradle@v4`

The `gradle/actions/setup-gradle@v4` action caches:
- `~/.gradle/caches/` (downloaded jars, metadata)
- `~/.gradle/wrapper/` (the Gradle distribution itself)

Between CI runs, these are restored from GitHub's cache. The first CI run for a new
branch might take 5 minutes. Subsequent runs: 1-2 minutes.

---

## 10. Code Coverage with JaCoCo

### What is JaCoCo?

JaCoCo (Java Code Coverage) is a library that instruments your bytecode to track
which lines are executed during tests. After tests run, it produces a report showing
exactly which lines, branches, and methods were (or weren't) tested.

### How it Works in FluxShare

1. `enableUnitTestCoverage = true` in the debug build type instructs AGP to
   instrument the bytecode with JaCoCo tracking hooks
2. When `testDebugUnitTest` runs, every executed line writes to an `.exec` data file
   at: `build/outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec`
3. `jacocoTestReport` reads the `.exec` file + class files → produces XML + HTML reports

### The Exclusion List

Generated code inflates coverage metrics unfairly — we exclude it:

```kotlin
val fileFilter = listOf(
    "**/R.class",                    // Resource IDs — auto-generated
    "**/BuildConfig.*",              // Build config — auto-generated
    "**/*_Hilt*.*", "**/Hilt_*.*",  // Hilt DI wiring — auto-generated
    "**/*_Factory.*",                // Dagger factories — auto-generated
    "**/*ComposableSingletons*.*",   // Compose compiler output — auto-generated
    "**/di/**"                       // DI modules — wiring only, not business logic
)
```

### Gradle 8 Compatibility Fix

Gradle 8 introduced **strict implicit dependency checking**. Our original task used:
```kotlin
// WRONG for Gradle 8 — scans the entire build dir, creating
// undeclared dependencies on compressDebugAssets, extractProguardFiles:
fileTree(layout.buildDirectory.get()) { include("**/*.exec") }
```

Fixed to:
```kotlin
// CORRECT — narrowed to the exact directory AGP 8.x writes exec files to:
fileTree(".../outputs/unit_test_code_coverage/debugUnitTest") {
    include("**/*.exec")
}
// + explicit ordering declaration:
mustRunAfter("compressDebugAssets", "extractProguardFiles")
```

---

## 11. Code Quality with SonarCloud

### What is SonarCloud?

SonarCloud is a cloud-based static analysis platform. It analyses your code for:
- **Bugs** — code that will likely produce incorrect behaviour
- **Vulnerabilities** — security weaknesses
- **Code Smells** — maintainability issues (complex methods, duplication, etc.)
- **Coverage** — using the JaCoCo XML report
- **Quality Gate** — a pass/fail threshold that can block PRs

### How it Integrates with GitHub Actions

```
CI Run
  ↓
./gradlew :app:sonar  (sends data to SonarCloud)
  ↓
SonarCloud analyses asynchronously
  ↓
Quality Gate Action polls SonarCloud API
  ↓
Gate PASS → CI green → PR can be merged
Gate FAIL → CI red → PR is blocked until issues fixed
```

### The sonarqube{} Configuration

```kotlin
sonarqube {
    properties {
        property("sonar.host.url", "https://sonarcloud.io")
        property("sonar.organization", "rajamohan006")
        property("sonar.projectKey", "Rajamohan006_FluxShare")
        property("sonar.sources", "src/main/java")
        property("sonar.tests",   "src/test/java")
        property("sonar.coverage.jacoco.xmlReportPaths",
                 ".../jacocoTestReport.xml")      // connects coverage to SonarCloud
        property("sonar.android.lint.report",
                 ".../lint-results-debug.xml")    // imports lint issues into SonarCloud
    }
}
```

### Why `apply false` in Root?

The SonarQube plugin creates a `sonarqube { }` Gradle extension. This extension is
**only available in the script where the plugin is applied (not `apply false`)**.

```kotlin
// Root build.gradle.kts:
alias(libs.plugins.sonarqube) apply false   // declared but NOT active here

// app/build.gradle.kts:
alias(libs.plugins.sonarqube)   // active here → sonarqube{} extension available
```

---

## 12. GitFlow Branch Strategy

```
main ─────────────────────────────────────────────────── (production)
  ↑ merge via PR + tag v1.0.0
release/1.0.0 ─────────────────────────────────────────
  ↑ branch from develop when feature-complete
develop ────────────────────────────────────────────────
  ↑ merge from feature branches
feature/my-feature ─────────────────────────────────────
```

| Branch | Purpose | CI | CD |
|---|---|---|---|
| `feature/*` | Individual feature development | ✅ | ❌ |
| `develop` | Integration branch | ✅ full | ❌ |
| `release/*` | Stabilisation + QA | ✅ | ✅ Firebase |
| `hotfix/*` | Emergency production fixes | ✅ | ✅ Firebase |
| `main` | Production code | ✅ via PR | ✅ Play Store |

---

## 13. Interview Questions & Answers

---

### 🟢 BEGINNER — Foundations

---

**Q1. What is CI/CD and why do Android developers need it?**

**A:** CI (Continuous Integration) automatically builds and tests your code every time
you push. CD (Continuous Delivery/Deployment) automatically signs and distributes your
app to testers or stores. Android developers need it because: manual builds are
error-prone, "works on my machine" bugs are common, and release processes are slow and
stressful without automation.

---

**Q2. What is GitHub Actions?**

**A:** GitHub Actions is a CI/CD platform built into GitHub. You define workflows in
YAML files inside `.github/workflows/`. GitHub runs these workflows on cloud servers
(called "runners") automatically when events happen — like pushes or pull requests.

---

**Q3. What is a GitHub Actions workflow?**

**A:** A YAML file in `.github/workflows/` that defines when to run (`on:`), what
machines to use (`runs-on:`), and a sequence of steps to execute. FluxShare has two:
`android-ci.yml` for quality checks and `android-cd.yml` for building and distributing.

---

**Q4. What is a GitHub Actions runner?**

**A:** A cloud virtual machine that executes your workflow steps. FluxShare uses
`ubuntu-latest` — a fresh Ubuntu Linux VM provisioned by GitHub. It's isolated per run
and discarded after.

---

**Q5. What is a GitHub Secret?**

**A:** An encrypted variable stored in your GitHub repository settings
(Settings → Secrets → Actions). Secrets are injected as environment variables into
workflow runs. They're never visible in logs and never stored in the repo. FluxShare
uses 8 secrets for keystore, SonarCloud, Firebase, and Play Store credentials.

---

**Q6. What does `on: push: branches: ['feature/**']` mean in a workflow?**

**A:** The `**` is a glob wildcard matching any path segments. `feature/**` matches any
branch that starts with `feature/` — like `feature/login`, `feature/file-transfer/v2`,
etc. The workflow triggers whenever code is pushed to any such branch.

---

**Q7. What is a GitHub Actions Job?**

**A:** A job is a group of steps that run on the same runner. Jobs can run in parallel
by default or depend on each other using `needs:`. FluxShare's CD workflow has 3 jobs:
`build-sign`, `distribute-firebase`, and `deploy-play-store`.

---

**Q8. What is a GitHub Actions Step?**

**A:** A single unit of work inside a job. A step is either a shell command (`run:`) or
a reusable action (`uses:`). Steps in the same job share the same filesystem and run
sequentially.

---

**Q9. What does `actions/checkout@v4` do?**

**A:** It clones your repository onto the runner so the workflow has access to your
source code. Without it, the runner would have no files to work with. The `@v4` pins to
a specific major version of this action for stability.

---

**Q10. Why is `fetch-depth: 0` used in the CI workflow?**

**A:** By default, `actions/checkout` does a shallow clone (only the latest commit).
`fetch-depth: 0` fetches the **full git history**. SonarCloud requires this to determine
which code is "new" (for new-code analysis) and to show git blame annotations.

---

**Q11. What is the Gradle wrapper (`gradlew`)?**

**A:** A shell script bundled with the project that downloads and runs a specific Gradle
version. Using `./gradlew` ensures everyone — developers and CI — uses the **exact same
Gradle version**, regardless of what's installed locally. The version is defined in
`gradle/wrapper/gradle-wrapper.properties`.

---

**Q12. What does `./gradlew assembleDebug` do?**

**A:** Compiles all Kotlin/Java source code, processes resources, and packages everything
into a debug APK. It's the fastest way to verify the project compiles. "debug" means the
APK is signed with the Android debug key (not your release key) and has debugging enabled.

---

**Q13. What is the difference between an APK and an AAB?**

**A:** An APK (Android Package) is the traditional format — a complete, self-contained
install file. An AAB (Android App Bundle) is a publishing format that lets Google Play
generate optimised APKs for each device (smaller download sizes). Play Store requires
AABs for new apps; Firebase App Distribution works with APKs for direct installs.

---

**Q14. What is `compileSdk` vs `targetSdk`?**

**A:**
- `compileSdk` — the Android API version your code is compiled *against*. Determines
  which APIs are available to your code at compile time. Must be ≥ `targetSdk`.
- `targetSdk` — tells Android which version's behaviour changes you've opted into.
  FluxShare had `compileSdk=34` and `targetSdk=36` — invalid because you can't target
  APIs you haven't compiled against. Fixed to both = 36.

---

**Q15. What is `minSdk`?**

**A:** The minimum Android API level the app will run on. FluxShare's `minSdk=29`
(Android 10). Devices below Android 10 cannot install the app. Setting this too low
requires more compatibility code; too high limits your user base.

---

### 🟡 INTERMEDIATE — Tools & Configuration

---

**Q16. What is the Gradle Version Catalog (`libs.versions.toml`)?**

**A:** A TOML file (at `gradle/libs.versions.toml`) that centralises all dependency
versions and coordinates. Instead of writing `"androidx.room:room-runtime:2.6.1"` in
build files, you declare it once in the catalog and reference it as `libs.androidx.room.runtime`
everywhere. One place to bump a version — all build files update automatically.

---

**Q17. What is the difference between `apply false` and applying a plugin normally?**

**A:** `alias(libs.plugins.foo) apply false` in the root build file **declares** the
plugin (so its version is known to all modules) but does **not activate** it. In a
submodule's build file, `alias(libs.plugins.foo)` (without `apply false`) **activates**
it. This pattern prevents the root project from accidentally including plugin extensions
it doesn't need.

---

**Q18. What is KSP and why must its version match Kotlin exactly?**

**A:** KSP (Kotlin Symbol Processing) is a framework for annotation processors (like Room
and Hilt use). It operates on the Kotlin compiler's internal representation, which changes
between Kotlin versions. A mismatch (e.g. KSP built for Kotlin 1.9 used with Kotlin 2.0)
causes crashes during annotation processing. FluxShare uses `ksp = "2.0.21-1.0.28"` to
match `kotlin = "2.0.21"`.

---

**Q19. What is the Kotlin Compose compiler plugin (`kotlin-compose`)?**

**A:** Introduced with Kotlin 2.0, this plugin manages the Compose compiler automatically.
In Kotlin 1.9, you had to manually specify the Compose compiler extension version in
`composeOptions { kotlinCompilerExtensionVersion = "..." }`. With Kotlin 2.0 and the
`kotlin-compose` plugin applied, that block is no longer needed — the plugin handles
version alignment internally.

---

**Q20. What is `concurrency: cancel-in-progress: true` in CI and why use it?**

**A:** If you push 3 commits quickly, 3 CI runs start. The first two are now pointless —
only the third matters. `cancel-in-progress: true` cancels the older runs automatically,
saving GitHub Actions minutes and giving you faster feedback on the latest commit. The
`group:` key ensures cancellation is scoped to the same branch, so a push to
`feature/a` doesn't cancel CI for `feature/b`.

---

**Q21. Why is `cancel-in-progress: false` used in the CD workflow?**

**A:** A CD workflow is building and uploading a release artifact. If you cancel
mid-upload, you could end up with a partial release in Firebase or Play Console.
`false` ensures any in-flight release build always completes, even if a new push
arrives. A slightly stale release run is far better than a corrupted one.

---

**Q22. What is JaCoCo and what does it measure?**

**A:** JaCoCo (Java Code Coverage) instruments your compiled bytecode to track which
lines, branches, and methods are executed when tests run. It produces:
- **Line coverage** — percentage of executable lines tested
- **Branch coverage** — percentage of if/else/when branches tested
- **Method coverage** — percentage of methods called by tests

---

**Q23. What is `enableUnitTestCoverage = true` in the debug build type?**

**A:** This flag tells AGP to instrument the debug variant's bytecode with JaCoCo
tracking hooks when compiling for unit tests. Without it, tests run but no execution
data (`.exec` file) is produced, so JaCoCo has nothing to measure. Only needed for
the build variant you run tests against (debug in this case).

---

**Q24. What is SonarCloud and how is it different from Android Lint?**

**A:**
- **Android Lint** — Google's built-in static analyser, focused on Android-specific
  issues (API compatibility, resource problems, deprecated APIs, accessibility)
- **SonarCloud** — cloud-based multi-language analyser, focused on code quality metrics
  (bugs, security vulnerabilities, maintainability), coverage tracking, and PR quality
  gates that can block merges

Both are complementary. FluxShare runs both — lint findings are even imported into
SonarCloud for a unified view.

---

**Q25. What is a SonarCloud Quality Gate?**

**A:** A set of conditions that new code must satisfy — e.g. "new code must have >80%
coverage" and "no new critical bugs". The `sonarqube-quality-gate-action` polls
SonarCloud's API after analysis and fails the CI run if any condition is violated,
which blocks PR merges via GitHub's branch protection rules.

---

**Q26. What is `versionCode` and why use `GITHUB_RUN_NUMBER` for it?**

**A:** `versionCode` is an integer used internally by Android and Play Store to order
releases. Play Store **rejects** an upload with a `versionCode` equal to or less than
an existing one. `GITHUB_RUN_NUMBER` is an integer that GitHub increments by 1 for
every workflow run in a repo — it's monotonically increasing and unique, making it
perfect for `versionCode`.

---

**Q27. What is `versionName` and how is it set in the CD workflow?**

**A:** `versionName` is a human-readable string shown to users (e.g. "1.2.0"). In the
CD workflow, it's derived from the git tag: pushing tag `v1.2.0` produces
`versionName = "1.2.0"`. For pre-release branch builds, it becomes
`"0.0.<run_number>-release-1-0-0"` so testers can identify exactly which branch and
run produced the build.

---

**Q28. What does `if: always()` do on the "Remove keystore" step?**

**A:** By default, steps are skipped if a previous step in the job failed. `if: always()`
overrides this — the step runs **regardless** of whether earlier steps succeeded or
failed. This ensures the decoded keystore file is always deleted from the runner's
temporary directory, even if the build step crashed.

---

**Q29. What is Firebase App Distribution?**

**A:** A Firebase service that lets you distribute pre-release APKs directly to testers
without going through Google Play. Testers get an email with a download link. It's ideal
for internal/beta testing because it's faster than the Play Store review process and
doesn't require the app to be published on Play.

---

**Q30. What is the Google Play `internal` testing track?**

**A:** Play Console has four distribution tracks: internal → closed → open → production.
The `internal` track allows up to 100 testers and releases are available instantly
(no review). FluxShare's CD workflow uploads to `internal` only — a human then reviews
and manually promotes to `closed` or `production` in the Play Console UI.

---

### 🔴 ADVANCED — Deep Dives

---

**Q31. What is Gradle's implicit dependency validation in Gradle 8 and how did it affect FluxShare?**

**A:** Gradle 8 enforces that if Task B reads from a directory where Task A writes, B
must explicitly declare that it runs after A (via `dependsOn` or `mustRunAfter`). In
FluxShare, the original `jacocoTestReport` task used `fileTree(layout.buildDirectory.get())`
— scanning the *entire* build directory. Gradle 8 detected that `compressDebugAssets`
and `extractProguardFiles` also write to that directory and threw a build error. Fixed
by narrowing `executionData` to the exact subdirectory AGP writes exec files to.

---

**Q32. Why did the JaCoCo exec file path change from `jacoco/` to `outputs/unit_test_code_coverage/`?**

**A:** AGP changed the exec file output location when `enableUnitTestCoverage = true` was
introduced. In the old AGP approach, you applied the `jacoco` plugin yourself and the
exec was at `jacoco/testDebugUnitTest.exec`. With the new AGP-native coverage flag,
AGP writes to `outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec`.
Using the old path produces an empty coverage report without any error.

---

**Q33. What is the difference between `dependsOn` and `mustRunAfter` in Gradle?**

**A:**
- `dependsOn("taskA")` — Task B **requires** Task A to have run. If you ask Gradle to
  run B, it will automatically run A first. Creates a hard data dependency.
- `mustRunAfter("taskA")` — If both tasks are scheduled in the same build, B runs after
  A. But if only B is requested, A is not automatically triggered. This is an ordering
  constraint, not a dependency. Used in FluxShare's JaCoCo task to satisfy Gradle 8's
  validation without creating unnecessary task dependencies.

---

**Q34. How does the release keystore get from a GitHub Secret to the signing config?**

**A:** Multi-step chain:
1. Your `.jks` file is base64-encoded → stored as `KEYSTORE_BASE64` GitHub Secret
2. CD workflow runs: `echo "${{ secrets.KEYSTORE_BASE64 }}" | base64 --decode > runner.temp/release.keystore`
3. The keystore file path is set as env var: `KEYSTORE_PATH=${{ runner.temp }}/release.keystore`
4. In `app/build.gradle.kts`, the signing config reads: `System.getenv("KEYSTORE_PATH")`
5. AGP uses the keystore to sign the APK/AAB during `assembleRelease`/`bundleRelease`
6. The keystore file is deleted: `rm -f "${{ runner.temp }}/release.keystore"`

---

**Q35. What is a service account and why does Play Store/Firebase need one?**

**A:** A service account is a non-human Google account used for machine-to-machine
authentication via API. Instead of using your personal Google credentials (which would
require a browser login), the CI runner authenticates with a JSON key file. The service
account is granted only the minimum permissions needed — Firebase App Distribution upload
or Play Console Release Manager — following the principle of least privilege.

---

**Q36. What is the SARIF format and why is Android Lint output uploaded as SARIF?**

**A:** SARIF (Static Analysis Results Interchange Format) is a JSON-based standard for
static analysis tool output. GitHub Code Scanning understands SARIF — when you upload
a SARIF file, GitHub displays lint warnings as **inline annotations directly on PR diff
lines**, making it easy for reviewers to see issues without downloading the lint report.
`lintDebug` produces `lint-results-debug.sarif` which is uploaded via
`github/codeql-action/upload-sarif@v3`.

---

**Q37. What happens to the CI workflow if `SONAR_TOKEN` secret hasn't been set yet?**

**A:** The SonarCloud steps use a conditional:
```yaml
if: ${{ env.SONAR_TOKEN != '' }}
```
If the secret doesn't exist, `SONAR_TOKEN` is an empty string — the condition is false
and both the scan and quality gate steps are **skipped gracefully**. The rest of CI
(build, test, lint, coverage) continues to work. This is a deliberate design decision
so the pipeline is useful from day one, before all external services are configured.

---

**Q38. What is the Gradle build cache and how is it different from dependency caching?**

**A:**
- **Dependency cache** (`~/.gradle/caches/`) — stores downloaded JARs and metadata from
  Maven Central/Google. Avoids re-downloading library files on every run.
- **Build cache** (`org.gradle.caching=true`) — stores the *output* of Gradle tasks
  (compiled classes, processed resources, etc.). If a task's inputs haven't changed,
  Gradle reuses the cached output instead of re-executing the task. Far more powerful
  than dependency caching — can skip entire compilation steps.

---

**Q39. How does `gradle/actions/setup-gradle@v4` validate the Gradle wrapper?**

**A:** Every `gradlew` download has a SHA-256 checksum. The action verifies that the
`gradlew` file's checksum matches what's recorded in `gradle-wrapper.properties`. This
prevents a supply-chain attack where someone replaces `gradlew` with a malicious version
that exfiltrates secrets. GitHub maintains a list of known-good checksums.

---

**Q40. What is the `needs:` keyword in a GitHub Actions workflow?**

**A:** `needs:` creates an explicit job dependency. A job with `needs: [build-sign]`
won't start until `build-sign` completes successfully. In FluxShare's CD workflow, both
`distribute-firebase` and `deploy-play-store` have `needs: build-sign` — they wait for
the signed artifact to be produced before trying to distribute it. Jobs without `needs:`
run in parallel by default.

---

**Q41. How do the `if:` conditions work in the CD workflow to route to Firebase vs Play Store?**

**A:**
```yaml
# distribute-firebase job:
if: startsWith(github.ref, 'refs/heads/release/') ||
    startsWith(github.ref, 'refs/heads/hotfix/')

# deploy-play-store job:
if: startsWith(github.ref, 'refs/tags/v')
```
`github.ref` is the full git ref of the push — `refs/heads/release/1.0.0` for a branch
push or `refs/tags/v1.0.0` for a tag push. The `startsWith()` function routes the right
artifact to the right destination based on what triggered the workflow.

---

**Q42. What is `actions/upload-artifact` and `actions/download-artifact`?**

**A:** These actions transfer files between jobs in a workflow. Jobs run on separate
runners (isolated VMs) so they can't share a filesystem directly. `upload-artifact`
stores a file in GitHub's temporary storage; `download-artifact` retrieves it in a later
job. FluxShare uses this to pass the signed APK/AAB from `build-sign` to
`distribute-firebase` and `deploy-play-store`.

---

**Q43. Why does FluxShare not auto-promote from internal to production on Play Store?**

**A:** Auto-promoting to production is a high-risk automated action — a regression bug
in production affects all users. The pipeline is designed so:
1. `v*.*.*` tag → AAB uploaded to **internal track** (up to 100 testers, instant)
2. A human tests on the internal track
3. A human manually promotes to closed/open/production in Play Console

This provides a human checkpoint before affecting real users. "Automate everything
except the decision to ship to production" is a standard enterprise practice.

---

**Q44. What is the `softprops/action-gh-release` action and what does it create?**

**A:** This action creates a GitHub Release — a tagged snapshot in the GitHub UI with
release notes and attached binary files. FluxShare's CD workflow uses
`generate_release_notes: true` which automatically compiles release notes from PR titles
and commit messages since the previous tag. The AAB and APK are attached as downloadable
assets. This gives a permanent, traceable record of every production release.

---

**Q45. What is `kotlin.daemon.jvm.options` in `gradle.properties`?**

**A:** The Kotlin compiler runs in a separate JVM process called the "Kotlin daemon" for
performance. This property sets the JVM arguments for that daemon process — specifically
the heap size. We set it to 2048m so the Kotlin compiler has enough memory for large
projects with many composable functions. Separate from `org.gradle.jvmargs` which
controls the Gradle daemon JVM.

---

**Q46. What is AGP (Android Gradle Plugin) and what does it actually do?**

**A:** AGP is the Gradle plugin that understands Android projects. It defines all the
Android-specific Gradle tasks: `assembleDebug`, `bundleRelease`, `lintDebug`,
`testDebugUnitTest`, etc. It handles: compiling Kotlin/Java, processing resources
(AAPT2), merging manifests, running the D8/R8 dexer, packaging the APK/AAB, and
integrating with the Android build system. Without AGP, Gradle would have no idea
what an Android project is.

---

**Q47. What does `isMinifyEnabled = false` mean and should it be `true` for production?**

**A:** Minification (via R8) shrinks your code by: removing unused classes/methods,
renaming identifiers to short names, and optimising bytecode. FluxShare has it `false`
for now — meaning release APKs are larger and contain unobfuscated code. For production,
`isMinifyEnabled = true` (along with `isShrinkResources = true`) is strongly recommended.
It reduces APK size (sometimes 50%+) and makes reverse-engineering harder. Left as a
follow-up improvement.

---

**Q48. What is the Room schema export warning in the build log?**

**A:**
```
Schema export directory was not provided to the annotation processor
so Room cannot export the schema.
```
Room can export your database schema as a JSON file for version history and migration
testing. The warning means `room.schemaLocation` wasn't configured. Fix: apply the
`androidx.room` Gradle plugin and set:
```kotlin
room { schemaDirectory("$projectDir/schemas") }
```
Not critical for CI to pass, but important for production database migrations.

---

**Q49. What is branch protection and why is it needed alongside CI?**

**A:** Branch protection rules (in GitHub Settings → Branches) enforce policies before
code can be merged into protected branches. Without them, CI is optional — a developer
can merge a failing PR by clicking "Merge anyway." With branch protection:
- "Require status checks to pass" → CI must be green
- "Require branches to be up to date" → can't merge stale code
- "Require pull request before merging" → no direct pushes to main/develop

This makes CI mandatory — the pipeline has teeth.

---

**Q50. How would you debug a CI failure that only happens in GitHub Actions but not locally?**

**A:** Systematic approach:
1. **Read the full log** — GitHub Actions truncates failures; expand the failing step
2. **Check the environment** — CI uses JDK 17, Linux, no `local.properties` — compare
   with your local environment
3. **Add `--info` or `--debug`** to Gradle commands for more verbose output
4. **Check secrets** — a missing or wrong secret produces cryptic errors; verify names
   exactly match what the workflow expects
5. **Run the exact same command locally** — copy the `run:` command from the workflow
   and paste it in your terminal
6. **Use `tmate` action** for SSH debugging** — temporarily add
   `mxschmitt/action-tmate@v3` to SSH into the running runner
7. **Check caching** — `gradle/actions/setup-gradle` cache can rarely serve stale
   cached outputs; try adding `--rerun-tasks` to force re-execution

---

**Q51. What would you do if the Play Store upload fails with `versionCode` already exists?**

**A:** The `versionCode` must be higher than any existing upload in Play Console.
Since FluxShare uses `GITHUB_RUN_NUMBER`, this happens when:
- The workflow is re-run manually (same run number)
- You deleted and re-ran a run

Fix: use `GITHUB_RUN_NUMBER * 10 + GITHUB_RUN_ATTEMPT` — the attempt number
increments on re-runs, guaranteeing uniqueness. Or check Play Console for the current
max `versionCode` and add an offset.

---

**Q52. How would you add a new module to the CI/CD pipeline?**

**A:**
1. Add the new module to `settings.gradle.kts`: `include(":core:network")`
2. Create `core/network/build.gradle.kts` — use `alias(libs.plugins.*)` for any
   plugins and `libs.*` for all dependencies
3. The CI workflow tasks (`assembleDebug`, `testDebugUnitTest`, `lintDebug`) run on all
   modules by default when invoked from the root — no workflow changes needed
4. If the module needs a separate JaCoCo report, extend the `jacocoTestReport` task
   to merge execution data from multiple modules' exec files
5. Add module source paths to the SonarCloud `sonar.sources` property

---

**Q53. What is a GitHub Actions `output` and how does the CD workflow use it?**

**A:** Outputs allow one job to pass data to another. In FluxShare's CD:
```yaml
# build-sign job declares outputs:
outputs:
  version-name: ${{ steps.version.outputs.name }}

# The 'version' step sets it:
echo "name=${NAME}" >> "$GITHUB_OUTPUT"

# distribute-firebase job reads it:
name: release-build-${{ needs.build-sign.outputs.version-name }}
```
This allows the `distribute-firebase` job (running on a different runner) to know
the version name computed by `build-sign` and download the correctly named artifact.

---

**Q54. What is `retention-days: 90` on the artifact upload and what happens after?**

**A:** GitHub stores workflow artifacts for a configurable period. After 90 days, the
signed APK and AAB are automatically deleted. 90 days is chosen to:
- Cover any hotfix period where you might need to re-submit an artifact
- Keep storage costs reasonable (GitHub charges for large artifact storage)

For permanent storage, use a dedicated artifact repository (GitHub Packages, Artifactory)
or Google Cloud Storage.

---

**Q55. If you had to add automated UI tests (Espresso/Compose UI tests) to this pipeline, what would change?**

**A:** UI tests require a physical device or emulator — they can't run as JVM-only tests.
Changes needed:
1. Add an emulator step using `reactivecircus/android-emulator-runner@v2` action
   (starts an AVD in the runner)
2. Run `connectedDebugAndroidTest` instead of (or in addition to) `testDebugUnitTest`
3. The emulator step is slow (3-5 min startup) — consider running it only on PRs to
   `develop` / `main`, not every `feature/**` push, using separate CI job conditions
4. Handle emulator flakiness with retry logic or `--tests` filtering
5. Collect and upload the `androidTest` results and coverage separately

---

*End of document.*

---

> **Files in this project related to the CI/CD pipeline:**
> - [`.github/workflows/android-ci.yml`](.github/workflows/android-ci.yml) — CI workflow
> - [`.github/workflows/android-cd.yml`](.github/workflows/android-cd.yml) — CD workflow
> - [`gradle/libs.versions.toml`](gradle/libs.versions.toml) — Version catalog
> - [`app/build.gradle.kts`](app/build.gradle.kts) — App build config
> - [`build.gradle.kts`](build.gradle.kts) — Root build config
> - [`gradle.properties`](gradle.properties) — Build performance settings
> - [`SETUP_GUIDE.md`](SETUP_GUIDE.md) — Manual setup steps
