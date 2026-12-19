[app]
title = NoDoomScroll
package.name = nodoomscroll
package.domain = org
source.dir = .
source.include_exts = py,otf,txt,json
source.exclude_patterns = gallery*
source.exclude_dirs = shots,tools,java,res,bin,tests
version = 0.0.1
requirements = python3,kivy==2.3.1,pyjnius
orientation = portrait

android.api = 36
android.minapi = 29
android.ndk_api = 29
android.ndk = 28c
android.archs = arm64-v8a
android.permissions = RECEIVE_BOOT_COMPLETED,POST_NOTIFICATIONS,android.permission.QUERY_ADVANCED_PROTECTION_MODE
android.allow_backup = False
android.add_src = java
android.release_artifact = apk

p4a.branch = v2026.05.09
p4a.hook = hook.py

[buildozer]
log_level = 2
