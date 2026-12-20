"""p4a hook: adds what buildozer.spec cannot express (components inside <application>)."""
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parent

COMPATIBILITY_LINT = """
android {
    lintOptions {
        abortOnError true
        checkOnly 'NewApi', 'InlinedApi'
    }
}
"""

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

WIDGET = """    <receiver android:name="org.nodoomscroll.StatusWidget"
        android:process=":enforcement" android:exported="false" android:label="NoDoomScroll status">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data android:name="android.appwidget.provider" android:resource="@xml/nds_widget_info" />
    </receiver>
"""

EMERGENCY = """    <receiver android:name="org.nodoomscroll.EmergencyReceiver"
        android:process=":enforcement" android:exported="false" />
"""


def patch_manifest(text):
    if text.count("</application>") != 1:
        raise RuntimeError("manifest layout changed: cannot insert service")
    if "org.nodoomscroll.BlockerService" not in text:
        text = text.replace("<application", QUERIES + "<application", 1)
        text = text.replace("</application>", SERVICE + "    </application>")
    if "org.nodoomscroll.StatusWidget" not in text:
        text = text.replace("</application>", WIDGET + "    </application>")
    if "org.nodoomscroll.EmergencyReceiver" not in text:
        text = text.replace("</application>", EMERGENCY + "    </application>")
    return text


def patch_gradle(text):
    """The Java here uses records, switch expressions and var, which need source level 16 or higher.
    Raises older templates to Java 17 and makes unsupported platform API calls fail compatibility lint."""
    text = text.replace("JavaVersion.VERSION_1_8", "JavaVersion.VERSION_17")
    if COMPATIBILITY_LINT not in text:
        text += COMPATIBILITY_LINT
    return text


def pin_debug_key(home=None):
    """Android only updates an app in place when the new APK is signed with the same key as the installed one.
    A debug build otherwise gets a new random key on every clean build machine, so each APK then fails to install
    over the last with "package conflicts with an existing package". Every build here uses signing/debug.keystore."""
    key = ROOT / "signing" / "debug.keystore"
    if not key.exists():
        raise RuntimeError("signing/debug.keystore is missing: builds would not update over each other")
    target = Path(home or Path.home()) / ".android" / "debug.keystore"
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists() and target.read_bytes() != key.read_bytes():
        shutil.copyfile(target, target.with_name("debug.keystore.bak"))
    shutil.copyfile(key, target)
    return target


def before_apk_assemble(toolchain):
    pin_debug_key()
    # p4a runs this from the dist directory, just before Gradle
    main = Path("src/main")
    manifest = main / "AndroidManifest.xml"
    manifest.write_text(patch_manifest(manifest.read_text()))
    shutil.copytree(ROOT / "res", main / "res", dirs_exist_ok=True)
    gradle = Path("build.gradle")
    if gradle.exists():
        gradle.write_text(patch_gradle(gradle.read_text()))
