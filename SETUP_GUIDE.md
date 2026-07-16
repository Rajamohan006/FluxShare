# FluxShare — CI/CD Setup Guide

This guide covers every manual step required **outside the repo** to make
`android-ci.yml` and `android-cd.yml` work end-to-end.
Follow the steps in order — later steps depend on values produced by earlier ones.

---

## Step 1 — Validate the build locally first

Before pushing any workflow, do one local clean build to catch environment-specific issues
that CI will also hit:

```bash
cd /path/to/FluxShare
./gradlew clean assembleDebug testDebugUnitTest lintDebug jacocoTestReport --stacktrace
```

**Common issues on an AGP 8.5 → 8.13 + Kotlin 1.9 → 2.0 jump:**

| Symptom | Cause | Fix |
|---|---|---|
| `Unresolved reference: composeOptions` | Old `composeOptions` block still present | Removed in this PR — K2 Compose compiler plugin handles this |
| KSP errors | KSP version mismatch | Updated to `2.0.21-1.0.28` in catalog |
| `kapt` task not found | Any `kapt` dependency left in build file | Project already uses KSP; nothing to do |
| Android Studio shows old AGP | Stale cache | Invalidate Caches / Restart in AS |

---

## Step 2 — Encode your release keystore

You need a release keystore. If you already have one, encode it for GitHub Secrets:

```bash
# macOS — copies base64 string to clipboard
base64 -i /path/to/your-release.keystore | pbcopy

# Linux — writes to file (use -w0 to avoid line breaks that corrupt the decode)
base64 -w0 /path/to/your-release.keystore > keystore.b64
```

> **Warning:** Do NOT commit the `.jks` / `.keystore` file to the repo.
> Delete `keystore.b64` after pasting the value into the GitHub secret.

If you don't have a keystore yet, create one:
```bash
keytool -genkey -v \
  -keystore release.keystore \
  -alias fluxshare-key \
  -keyalg RSA -keysize 2048 \
  -validity 10000
```

---

## Step 3 — Create the Firebase project (FluxShare has none yet)

Firebase App Distribution needs the app registered as a Firebase project, even though
FluxShare doesn't otherwise use Firebase backend services.

1. Go to [Firebase Console](https://console.firebase.google.com/) → **Add project**
   - Name: `FluxShare` (or any name you prefer)
   - Disable Google Analytics if you don't need it
2. Inside the project → **Add app → Android**
   - Package name: `com.rajamohan.fluxshare`
   - You do **not** need to download `google-services.json` or add the Firebase SDK to the
     app — App Distribution authenticates via a service account, not the app itself
3. Note the **App ID** shown — format: `1:1234567890:android:abcdef123456`
   → This is your `FIREBASE_APP_ID` secret
4. Go to **Project Settings → Service Accounts → Generate new private key**
   → Downloads a JSON file — its **full contents** become your `FIREBASE_SERVICE_ACCOUNT` secret
5. Go to **Release & Monitor → App Distribution → Testers & Groups**
   - Create a group named exactly `internal-testers` (must match the workflow's `groups:` value)
   - Add tester email addresses

---

## Step 4 — Import the project into SonarCloud

1. Go to [SonarCloud](https://sonarcloud.io/) → Sign in with GitHub
2. **+ → Analyze new project** → select the `FluxShare` repo
3. Note the **organization key** shown (usually your GitHub username lowercased, e.g. `rajamohan006`)
   - If it differs from `rajamohan006`, update `sonar.organization` in root `build.gradle.kts`
4. Note the **project key** shown (usually `Rajamohan006_FluxShare`)
   - If it differs, update `sonar.projectKey` in root `build.gradle.kts`
5. When asked for analysis method, select **"With GitHub Actions"**
6. **My Account → Security → Generate Token** → This is your `SONAR_TOKEN` secret
7. In SonarCloud project settings → **Administration → Analysis Method**
   → **Disable "Automatic Analysis"** to prevent conflicts with CI-based analysis

---

## Step 5 — Google Play service account

> Skip this step if you don't yet have a Play Console listing for FluxShare.
> The CD workflow's `deploy-play-store` job only fires on `v*.*.*` tags, so you can
> configure this later without blocking CI setup.

1. [Play Console](https://play.google.com/console) → **Setup → API access**
2. Link to a Google Cloud project (or create one)
3. **Create new service account** → follow the Google Cloud Console prompt
   - Role: **Service Account User** at minimum; then in Play Console grant **Release manager**
4. Back in Play Console → grant the service account **Release manager** access to FluxShare
5. In Google Cloud Console → **IAM & Admin → Service Accounts** → find the account
   → **Keys → Add key → JSON** → download
6. The full JSON contents → `PLAY_SERVICE_ACCOUNT_JSON` secret

---

## Step 6 — Add all GitHub Secrets

Repo → **Settings → Secrets and variables → Actions → New repository secret**

| Secret | Value | Source |
|---|---|---|
| `KEYSTORE_BASE64` | Base64-encoded keystore | Step 2 |
| `KEYSTORE_PASSWORD` | Keystore store password | Your keystore |
| `KEY_ALIAS` | Key alias inside keystore | Your keystore |
| `KEY_PASSWORD` | Key (alias) password | Your keystore |
| `SONAR_TOKEN` | SonarCloud personal token | Step 4.6 |
| `FIREBASE_APP_ID` | Firebase Android app ID | Step 3.3 |
| `FIREBASE_SERVICE_ACCOUNT` | Firebase Admin SDK JSON (full contents) | Step 3.4 |
| `PLAY_SERVICE_ACCOUNT_JSON` | Play service account JSON (full contents) | Step 5.6 |

`GITHUB_TOKEN` is automatic — GitHub injects it; you don't create it.

---

## Step 7 — Branch protection rules

Repo → **Settings → Branches → Add branch protection rule**

| Branch pattern | Rules |
|---|---|
| `main` | Require PR before merging · Require `Android CI / Build · Test · Lint · Coverage · SonarCloud` status check to pass · Require branches to be up to date · No direct pushes |
| `develop` | Same as main, optionally allow admins to bypass for emergency hotfixes |
| `release/**` | Require CI check to pass before merge back into `main`/`develop` |
| `hotfix/**` | Same as release |

---

## Step 8 — First-run verification checklist

Work through these in order, not all at once:

1. **CI only (no secrets yet)**
   - Push a small commit to `feature/ci-setup`
   - ✅ Confirm `Android CI` triggers and passes `assembleDebug` + `testDebugUnitTest` + `lintDebug`
   - ✅ SonarCloud steps are skipped gracefully (no `SONAR_TOKEN`)

2. **SonarCloud enabled** (after Step 4 + adding `SONAR_TOKEN`)
   - Open a PR from `feature/ci-setup` → `develop`
   - ✅ SonarCloud comment appears on the PR within ~2 min after CI passes

3. **CD — Firebase only** (after Steps 2, 3, 6)
   - Push to `release/1.0.0`
   - ✅ `Android CD` → `build-sign` completes with a signed APK/AAB artifact
   - ✅ `distribute-firebase` fires and testers receive an install link/email

4. **CD — Play Store** (after Steps 5, 6)
   - Merge `release/1.0.0` → `main`, then tag:
     ```bash
     git checkout main && git pull
     git tag v1.0.0
     git push origin v1.0.0
     ```
   - ✅ `deploy-play-store` fires; AAB appears in Play Console → Internal testing

---

## Step 9 — Rollback strategy

| Layer | Rollback action |
|---|---|
| **Play Store** | Play Console → your app → track → Release overview → find previous release → **Rollback to this release** |
| **Firebase distribution** | Re-install previous build from tester's install link, or re-run CD workflow from prior commit/tag via `workflow_dispatch` (add to CD workflow trigger if needed) |
| **GitHub artifacts** | All release builds retained for 90 days — download and manually re-upload to Play/Firebase if needed |

---

## Step 10 — Troubleshooting reference

| Symptom | Likely cause | Fix |
|---|---|---|
| `Keystore was tampered with, or password was incorrect` | Wrong secret value, or base64 had line wrapping | Re-encode with `base64 -w0` (Linux) or `base64 -i` (macOS) — avoid line breaks |
| `lintDebug` fails in CI but not locally | Missing `lint-baseline.xml`, or different lint config | Either commit a baseline (`./gradlew lintDebug -PwriteLintBaseline`) or fix the issues |
| SonarCloud gate hangs > 5 min | First-time analysis can be slow; `sonar.qualitygate.wait=true` polls | Wait; if consistently slow, check SonarCloud project status directly |
| Firebase `401`/`403` | Service account JSON truncated during paste, or App ID mismatch | Re-paste full JSON; verify `FIREBASE_APP_ID` in Firebase Console matches exactly |
| Play upload `403` | Service account not yet granted Release manager permission in Play Console | Re-check Step 5.4; permission propagation can take a few minutes |
| `No files were found with the provided path` (artifact download) | APK/AAB filename differs from expected pattern | Check `app/build/outputs/` locally — if AGP changed the naming, update the `file:` path in the workflow |
| KSP compilation errors after pulling | KSP and Kotlin versions out of sync | Ensure `ksp = "2.0.21-1.0.28"` matches `kotlin = "2.0.21"` in `libs.versions.toml` |
