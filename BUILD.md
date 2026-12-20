# How to build the APK

You do not need Android Studio. Pick one route.

## Route A: GitHub, no installs (easiest, works from Windows, Mac or phone)
1. Create a free GitHub account and a new **private** repository.
2. Upload everything in this folder to the repository root, including the hidden `.github` folder
   (on Windows turn on "Hidden items" in File Explorer; or use `git push` instead of the web uploader).
   `buildozer.spec` must be at the top level of the repository.
3. Open the **Actions** tab, choose **build**, press **Run workflow**. The first run takes 30 to 60 minutes
   (it downloads the Android SDK and NDK); later runs are faster.
4. When it turns green, open the run and download the artifact **nodoomscroll**. It holds the debug APK.
   The run first executes rule/recovery and real Kivy UI tests (including large text), then builds the APK
   and runs Android compatibility lint. The artifact also includes lint reports.
5. Copy the APK to your phone and install it (allow "Install unknown apps" for your file manager).

Signed release builds are optional: add the secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
`KEY_PASSWORD` and the same run also produces a signed APK and AAB. See RELEASE.md.

## Route B: your own Linux machine or WSL2 (Ubuntu), JDK 17
    sudo apt-get install -y git zip unzip openjdk-17-jdk python3-pip autoconf automake libtool \
        libtool-bin pkg-config zlib1g-dev cmake libffi-dev libssl-dev libltdl-dev
    pip install buildozer==1.6.0 cython setuptools
    python3 tools/patch_buildozer.py   # buildozer 1.6.0 picks an uninstallable pre-release build-tools
    buildozer android debug
    python3 tools/lint_android.py
The APK appears in `bin/`. Run the tests first (see README.md, "Tests").
Compatibility lint fails unsupported API calls for the API 29 minimum. Reports are copied to
`reports/android-lint/`, including when lint fails. The helper expects Bash and the generated Buildozer project.

## After installing on the phone
1. Open the app and follow setup. Choose one unimportant app to protect first.
2. When Android says the Accessibility switch is greyed out: App info > menu > **Allow restricted settings**.
3. Work through the numbered list under "Check on a real phone" in README.md. Nothing here has ever run on
   a device, so steps 2 to 8 are the real test. Note any failure and its Android version and phone model.

## If the build fails
- Open the failed step in the Actions log and read the last 40 lines.
- "manifest layout changed" comes from `hook.py`: the python-for-android template moved. The hook was
  checked against p4a 2026.5.9, the version pinned in `buildozer.spec`; keep that pin.
- "Failed to find package build-tools;38.0.0rc2" or "Aidl not found": buildozer 1.6.0 chose a pre-release
  SDK component. `tools/patch_buildozer.py` fixes it (the workflow runs it for you; on your own machine run it once).
- Licence or SDK download errors are usually a network hiccup: run the workflow again.
