# Release checklist (actions only you can take)

## Build
1. Create a key once and back it up with its passwords:
   `keytool -genkeypair -keystore release.keystore -alias nds -keyalg RSA -keysize 4096 -validity 10000`
2. Add GitHub secrets KEYSTORE_BASE64 (`base64 -w0 release.keystore`), KEYSTORE_PASSWORD,
   KEY_ALIAS, KEY_PASSWORD. Never commit the key.
3. Run the workflow. Confirm portable/UI checks, Android compatibility lint, and the 16 KB check pass;
   confirm the merged manifest has no INTERNET permission. Save the APK/AAB and lint reports.
4. Set `version` in buildozer.spec for every upload.
5. Run TESTING.md on the signed build.

## Reliability gate
- Record the commit, app version, artifact, signing identity, test date, device model, and Android version.
- Complete the release matrix in TESTING.md on the oldest supported Android version and representative
  recent devices, including Samsung/Xiaomi when those are supported deployment targets.
- Verify update-in-place from the previous signed version without clearing app data.
- Verify all health states and diagnostic copy. Confirm reports omit app lists, schedules, and usage history.
- Do not treat portable tests or desktop renders as evidence that Android enforcement passed.

## Google Play
- Check the current target API requirement in Play Console (spec: 36).
- Put the completed PRIVACY.md at a public URL.
- Accessibility declaration: not an accessibility tool. Purpose: block user-chosen apps outside
  user-set windows. Data accessed: package names of visible windows. Not shared, not sent.
- Record a video: disclosure, "No thanks", disclosure again, "I agree", enabling the service, the block screen.
- Data safety: no data collected or shared off the device.
- Complete content rating, target audience, store listing and any testing track Play asks of your account.
- Do not claim blocking cannot be bypassed or that the app improves mental health.

## Outside Google Play
Verify your identity and register org.nodoomscroll with your signing key (Android developer verification).

## Dependencies
Kivy 2.3.1, pyjnius, Python (via python-for-android v2026.05.09), NDK 28c, API 36, min API 29,
Inter font (ui/fonts/LICENSE.txt). KivyMD is not used. The Python and pyjnius versions and Gradle
dependencies are those python-for-android picks: record them from the first build log.
