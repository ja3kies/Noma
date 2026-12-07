# Noma Preview updates

## What the user sees

In **Appearance → App Updates**, tap **Check for updates**. This optional check,
on the signed Preview only, sends no notes or device identifiers to GitHub. It
lists a newer build only if the official repository has a published prerelease
tagged `noma-preview-<versionCode>` with an uploaded `noma-preview.apk`. The app
opens that release in the browser; Android handles installation and enforces
the same package and signing key. No background checks or install permissions.

Noma Stable stays offline and unchanged. The new `dev.juuri.noma.preview`
runs alongside both `dev.juuri.noma` and the old
`dev.juuri.noma.designpreview`. Their keys may not match this new channel.
Do not uninstall either old app to switch. In the old app, export the complete
JSON backup through Import/Export, check the export was verified, and import
the file in the new Preview. Compare important notes before considering
the old copy disposable. JSON is plain text; keep the file private.

## Starting the channel

- Validation on `fix/noma-signed-preview-updates` uses an ephemeral test key;
  it never publishes an APK. The old and new builds run on an isolated Android
  emulator, saving then reopening a real note across the signed in-place update.
- Store the dedicated, securely backed-up Preview P12 key in the protected
  GitHub environment **noma-preview-signing**, with deployment restricted
  to `preview/noma-publication`. Do not reuse the app's Stable key or a CI
  debug key. Set the environment secrets `NOMA_PREVIEW_KEYSTORE_B64`,
  `NOMA_PREVIEW_STORE_PASSWORD`, `NOMA_PREVIEW_KEY_ALIAS`,
  `NOMA_PREVIEW_KEY_PASSWORD`, and the lowercase certificate SHA-256
  environment variable `NOMA_PREVIEW_CERT_SHA256`. Keep all key material out of
  commits, artifacts, logs and chat. The validation environment needs no secrets.
- Once the workflow is recognized on the default branch and the signed Preview
  candidate is reviewed, run **Noma signed Preview** manually on
  `preview/noma-publication`. No Stable or branch push can publish.
  The publication job requires successful signature, package, monotonic build
  and app-level retention checks. The first run tests a synthetic predecessor
  with the same signer; later runs test an upgrade from the latest published
  Preview. It uploads the tested artifact to a draft, checks GitHub's SHA-256,
  then publishes the prerelease without changing the Stable tag.
- Confirm the public release matches the tested SHA-256 and is discoverable in
  an installed prior Noma Preview. For the first release there is no prior
  public Preview; the manual JSON bridge is the first-install path.
