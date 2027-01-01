# OriginOS releases

The daily sync on `main` checks both Revera sources at 09:23 UTC. A new merge triggers tests and an ARM64 build of the Spotify profile. A second runner must reproduce the same source tree, upstream revisions and build number before updating `feature/originos-edition`. GitHub uses a temporary signing key. The staging artifact cannot update the installed release.

The GitHub Actions publisher signs and releases the new build without using a local machine. It starts when **Sync Revera into OriginOS** completes, checks again every 30 minutes, and can be dispatched manually. The workflow runs only from `main` in the `originos-release` environment.

The publisher accepts the current branch tree only after both jobs succeed in the fork's sync workflow. It verifies the archive digest and package metadata, signs with the existing release key, checks the existing certificate, and uploads the APK and SHA-256 file to a new stable release at the matching commit. It skips already released commits. If several syncs occur before the publisher runs, only the latest verified branch tip is published.

The series starts with `originos-1.1.0-16` for the public updater. Build N uses version name `1.1.0-originos.N` and Android code 100105 + N. Keep release tags and build numbers in step. Each release includes the source and credits. The Android prompt checks at launch or resume (hourly limit) and every six hours while open. Users can also check in Settings > About. Installation requires user confirmation.

## Secrets and environment

The workflow reads the signing keystore and its password from GitHub environment secrets for `originos-release`:

- `ORIGINOS_KEYSTORE_BASE64`: base64 of the PKCS#12 signing keystore.
- `ORIGINOS_KEYSTORE_PASSWORD`: keystore and key password. The alias is fixed in `.github/originos/sign.py` as `revera-personal`.

Limit the environment to the `main` branch and keep these secrets out of repository-level secrets. Do not commit the keystore or password to the repository. GitHub cannot show stored secret values again, so keep the original keystore in a secure offline backup. Never replace a published tag or use a different signing key.

The workflow pins its actions, disables checkout credential persistence, requests write access only for the publisher job, and passes the signing secrets only to the signing step. Pull-request workflows cannot read environment secrets.

## Testing and recovery

Run **Publish OriginOS release** manually with `dry_run` enabled to download the latest trusted staging artifact, sign it, verify the existing certificate and stop before creating a release. A normal manual run publishes the next verified build or reports `Already released`.

GitHub Actions scheduled runs may be delayed under load; the sync-completion trigger is the primary path, with the 30-minute schedule as a fallback. If an unreleased tip has no current artifact (for example after 30 days offline), run **Sync Revera into OriginOS** on `main` with **stage_current** selected. Resolve failed checks first. A draft from a failed upload needs review before retrying.

Run the publisher unit tests from the repository root:

```text
python -B .github/originos/test_publish.py
```
