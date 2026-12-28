#!/usr/bin/env python3
"""Recompress an APK, optionally dropping one ABI's native libraries.

Usage: trim-apk.py <source.apk> <destination.apk> [<entry-prefix-to-drop>]

Deflated entries are recompressed at zlib level 9 and stored entries
(resources.arsc, already-compressed assets) keep their storage method. The
result is unsigned and unaligned; run zipalign and apksigner afterwards.
Used by the release workflow to produce the universal APK and the per-ABI
APKs from the same Gradle output; releasing level 9 shrinks every APK a few
hundred KB without touching any entry contents.
"""
import os
import sys
import zipfile

source, destination = sys.argv[1], sys.argv[2]
drop_prefix = sys.argv[3] if len(sys.argv) > 3 else ""
with zipfile.ZipFile(source, "r") as zin, zipfile.ZipFile(
    destination, "w", zipfile.ZIP_DEFLATED
) as zout:
    for item in zin.infolist():
        if drop_prefix and item.filename.startswith(drop_prefix):
            continue
        data = zin.read(item.filename)
        if item.compress_type == zipfile.ZIP_STORED:
            zout.writestr(item, data, compress_type=zipfile.ZIP_STORED)
        else:
            zout.writestr(item, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
print(f"recompressed -> {destination} ({os.path.getsize(destination)} bytes)")
