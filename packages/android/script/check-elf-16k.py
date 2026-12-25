#!/usr/bin/env python3
"""Verify that an ELF64 executable/library is loadable on 16 KB page devices.

Checks every PT_LOAD segment for Android's 16 KB requirement:
  * p_align >= 0x4000 (16 KB) and a power of two;
  * p_vaddr - p_offset congruent modulo 0x4000, so the segment can be mapped
    at the required alignment without breaking the virtual layout;
and checks PT_GNU_RELRO (when present) does not leave a sub-16 KB tail
overlapping the following writable data: its end must either sit on a 16 KB
boundary or coincide with the end of its containing RW load (the linker then
maps the whole data segment read-only after relocation).

Usage: check-elf-16k.py <elf> [<elf> ...]
Expected e_machine is inferred from the path (arm64-v8a -> 0xb7, x86_64 -> 0x3e).
"""
import os
import struct
import sys

PT_LOAD = 1
PT_GNU_RELRO = 0x6474E552
EM_AARCH64 = 0xB7
EM_X86_64 = 0x3E
PAGE = 0x4000


def expected_machine(path: str) -> int | None:
    norm = path.replace("\\", "/")
    if "/arm64-v8a/" in norm or "/aarch64/" in norm:
        return EM_AARCH64
    if "/x86_64/" in norm:
        return EM_X86_64
    return None


def check(path: str) -> list[str]:
    errors: list[str] = []
    data = open(path, "rb").read()
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return ["not a little-endian ELF64 file"]
    e_type, e_machine = struct.unpack_from("<HH", data, 16)
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
    want = expected_machine(path)
    if want is not None and e_machine != want:
        errors.append(f"e_machine 0x{e_machine:x} does not match expected 0x{want:x}")
    loads = []
    relro = None
    for index in range(e_phnum):
        off = e_phoff + index * e_phentsize
        p_type, p_flags = struct.unpack_from("<II", data, off)
        p_offset, p_vaddr, _paddr, p_filesz, p_memsz, p_align = struct.unpack_from("<QQQQQQ", data, off + 8)
        if p_type == PT_LOAD:
            loads.append(dict(offset=p_offset, vaddr=p_vaddr, filesz=p_filesz, memsz=p_memsz, align=p_align, flags=p_flags))
        elif p_type == PT_GNU_RELRO:
            relro = dict(vaddr=p_vaddr, memsz=p_memsz)
    if not loads:
        errors.append("no PT_LOAD segments")
    for seg in loads:
        align = seg["align"]
        if align < PAGE or (align & (align - 1)) != 0:
            errors.append(f"PT_LOAD vaddr 0x{seg['vaddr']:x}: p_align 0x{align:x} < 0x{PAGE:x}")
        if (seg["vaddr"] - seg["offset"]) % PAGE != 0:
            errors.append(
                f"PT_LOAD off 0x{seg['offset']:x} vaddr 0x{seg['vaddr']:x}: "
                f"vaddr-offset not congruent modulo 0x{PAGE:x}"
            )
    relro_mode = "absent"
    if relro is not None:
        end = relro["vaddr"] + relro["memsz"]
        owner = None
        for seg in loads:
            if seg["memsz"] and seg["vaddr"] <= relro["vaddr"] < seg["vaddr"] + seg["memsz"] and seg["flags"] & 2:
                owner = seg
        if end % PAGE == 0:
            relro_mode = "end-16k-aligned"
        elif owner is not None and owner["vaddr"] + owner["memsz"] == end:
            relro_mode = "covers-rw-load"
        else:
            relro_mode = "misaligned"
            errors.append(f"GNU_RELRO end 0x{end:x} is not 16 KB aligned and leaves an overlapping tail")
    aligns = ",".join(hex(seg["align"]) for seg in loads)
    print(f"{'FAIL' if errors else 'PASS'} {path} machine=0x{e_machine:x} load-aligns=[{aligns}] relro={relro_mode}")
    return errors


def main() -> int:
    files = sys.argv[1:]
    if not files:
        print(__doc__.strip().splitlines()[-2], file=sys.stderr)
        return 2
    failed = False
    for path in files:
        if not os.path.isfile(path):
            print(f"FAIL {path}: missing")
            failed = True
            continue
        errors = check(path)
        for error in errors:
            print(f"  - {error}", file=sys.stderr)
        failed = failed or bool(errors)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
