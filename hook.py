"""p4a hook: adds what buildozer.spec cannot express (components inside <application>)."""
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parent

SERVICE = """    <service
        android:name="org.nodoomscroll.BlockerService"
        android:process=":enforcement"
        android:exported="false"
        android:label="NoDoomScroll"
        android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
        <intent-filter>
            <action android:name="android.accessibilityservice.AccessibilityService" />
        </intent-filter>
        <meta-data
            android:name="android.accessibilityservice"
            android:resource="@xml/nds_accessibility" />
    </service>
    <provider
        android:name="org.nodoomscroll.Bridge"
        android:authorities="org.nodoomscroll.enforcement"
        android:process=":enforcement"
        android:exported="false" />
    <receiver
        android:name="org.nodoomscroll.Health"
        android:process=":enforcement"
        android:exported="false">
        <intent-filter>
            <action android:name="android.intent.action.BOOT_COMPLETED" />
            <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
            <action android:name="android.intent.action.TIME_SET" />
            <action android:name="android.intent.action.TIMEZONE_CHANGED" />
        </intent-filter>
    </receiver>
"""

QUERIES = """<queries>
        <intent>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
        </intent>
        <intent>
            <action android:name="android.intent.action.VIEW" />
            <category android:name="android.intent.category.BROWSABLE" />
            <data android:scheme="https" />
        </intent>
    </queries>
    """


def patch_manifest(text):
    if "org.nodoomscroll.BlockerService" in text:
        return text
    if text.count("</application>") != 1:
        raise RuntimeError("manifest layout changed: cannot insert service")
    text = text.replace("<application", QUERIES + "<application", 1)
    return text.replace("</application>", SERVICE + "    </application>")


def patch_gradle(text):
    """The Java here uses records, switch expressions and var, which need source level 16 or higher.
    p4a's template has pinned 1.8; this raises it, and does nothing if the template already moved on."""
    return text.replace("JavaVersion.VERSION_1_8", "JavaVersion.VERSION_17")


def before_apk_assemble(toolchain):
    # p4a runs this from the dist directory, just before Gradle
    main = Path("src/main")
    manifest = main / "AndroidManifest.xml"
    manifest.write_text(patch_manifest(manifest.read_text()))
    shutil.copytree(ROOT / "res", main / "res", dirs_exist_ok=True)
    gradle = Path("build.gradle")
    if gradle.exists():
        gradle.write_text(patch_gradle(gradle.read_text()))
