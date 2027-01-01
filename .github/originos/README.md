# OriginOS releases

The daily sync on `main` checks both Revera sources at 09:23 UTC. A new merge triggers tests and an ARM64 build of the Spotify profile. A second runner must reproduce the same source tree, upstream revisions and build number before updating `feature/originos-edition`. GitHub uses a temporary signing key. The staging artifact cannot update the installed release.

The Windows publisher checks every 15 minutes while the owner is signed in. It accepts the current branch tree only after both jobs succeed in the fork's sync workflow. It verifies the archive digest and package metadata, signs locally, checks the existing certificate and uploads the APK and SHA-256 file to a new stable release at the matching commit. It skips already released commits. If several syncs occur while offline, only the latest verified branch tip is published.

The series starts with `originos-1.1.0-16` for the public updater. Build N uses version name `1.1.0-originos.N` and Android code 100105 + N. Keep release tags and build numbers in step. Each release includes the source and credits. The Android prompt checks at launch or resume (hourly limit) and every six hours while open. Users can also check in Settings > About. Installation requires user confirmation.

## Windows setup

Use the Windows account that owns the existing OriginOS signing key and protected password. Install Python 3.10+, GitHub CLI, a JDK and Android build tools 37.0.0. Set ANDROID_HOME and JAVA_HOME. Authenticate gh as the owner. Do not upload the keystore or password to the repository or CI.

Review the scripts on `main`, then run in Windows PowerShell from the repository root.

```powershell
python -B .github/originos/test_publish.py
& ./.github/originos/install.ps1
Get-ScheduledTaskInfo -TaskName 'Sonolyth OriginOS Publisher'
Get-Content "$env:LOCALAPPDATA/SonolythPublisher/last-run.log"
```

The installer copies the publisher outside the checkout. Run it again after reviewing updates to the scripts. Disable it with `Disable-ScheduledTask -TaskName 'Sonolyth OriginOS Publisher'`.

If an unreleased tip has no current artifact (for example after 30 days offline), run **Sync Revera into OriginOS** on `main` with **stage_current** selected. Resolve failed checks first. A draft from a failed upload needs review before retrying. Never replace a published tag or use a different signing key.
