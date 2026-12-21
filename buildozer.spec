[app]
title = NoDoomScroll
package.name = nodoomscroll
package.domain = org
source.dir = .
source.include_exts = py,otf,txt,json,png
source.exclude_patterns = gallery*
source.exclude_dirs = shots,tools,java,res,bin,tests,signing
version = 0.0.6
requirements = python3,kivy==2.3.1,pyjnius
orientation = portrait
icon.filename = %(source.dir)s/icons/icon.png
presplash.filename = %(source.dir)s/icons/icon.png
android.presplash_color = #0E0F13
icon.adaptive_foreground.filename = %(source.dir)s/icons/icon_fg.png
icon.adaptive_background.filename = %(source.dir)s/icons/icon_bg.png

android.api = 36
android.minapi = 29
android.ndk_api = 29
android.ndk = 28c
android.archs = arm64-v8a
android.permissions = RECEIVE_BOOT_COMPLETED,POST_NOTIFICATIONS,android.permission.QUERY_ADVANCED_PROTECTION_MODE,android.permission.WRITE_SECURE_SETTINGS
android.allow_backup = False
android.add_src = java
android.release_artifact = apk

p4a.branch = v2026.05.09
p4a.hook = hook.py

[buildozer]
log_level = 2
