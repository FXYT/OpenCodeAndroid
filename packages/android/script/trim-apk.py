#!/usr/bin/env python3
"""Copy an APK while dropping one ABI's native libraries.

Usage: trim-apk.py <source.apk> <destination.apk> <entry-prefix-to-drop>

The result is unsigned/unaligned relative to the original; run zipalign and
apksigner afterwards. Used by the release workflow to produce per-ABI APKs
from the universal build.
"""
import os
import sys
import zipfile

source, destination, drop_prefix = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(source, "r") as zin, zipfile.ZipFile(destination, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        if item.filename.startswith(drop_prefix):
            continue
        zout.writestr(item, zin.read(item.filename))
print(f"trimmed -> {destination} ({os.path.getsize(destination)} bytes)")
