#!/usr/bin/env python3
"""16 KB page-size gate for shipped APKs.

Android 15+ devices may run a 16 KB-page kernel, and an app
targeting SDK 35+ must ship native libraries whose ELF LOAD
segments are 16 KB aligned, stored uncompressed in the APK at
a 16 KB-aligned offset. A 4 KB-aligned transitive .so (the
QuickJS and Conscrypt libraries on the playback path are the
known unknowns) fails to load on such a kernel, which reads
as a crash on play. CI had no check for this at all.

Pure stdlib, no Android SDK needed: for every lib/**/*.so in
each APK argument, verify
  1. the zip entry is stored (method 0) and its data offset
     in the APK is a multiple of 16384, and
  2. every PT_LOAD program header has p_align >= 16384.

Exits non-zero listing every offender. An APK with no native
libraries passes.
"""

import struct
import sys
import zipfile

PAGE = 16384
PT_LOAD = 1


def entry_data_offset(apk, info):
    """Offset of the entry's data inside the APK file."""
    with open(apk, "rb") as handle:
        handle.seek(info.header_offset)
        header = handle.read(30)
    if len(header) < 30 or header[:4] != b"PK\x03\x04":
        return None
    name_len, extra_len = struct.unpack_from("<HH", header, 26)
    return info.header_offset + 30 + name_len + extra_len


def load_alignments(data):
    """p_align of every PT_LOAD segment, or None if not ELF."""
    if len(data) < 64 or data[:4] != b"\x7fELF":
        return None
    elf_class = data[4]  # 1 = 32-bit, 2 = 64-bit
    little = data[5] != 2  # 1 = little-endian, 2 = big-endian
    endian = "<" if little else ">"
    aligns = []
    if elf_class == 2:
        phoff = struct.unpack_from(endian + "Q", data, 32)[0]
        phentsize = struct.unpack_from(endian + "H", data, 54)[0]
        phnum = struct.unpack_from(endian + "H", data, 56)[0]
        for index in range(phnum):
            base = phoff + index * phentsize
            if base + 56 > len(data):
                break
            p_type = struct.unpack_from(endian + "I", data, base)[0]
            if p_type == PT_LOAD:
                aligns.append(
                    struct.unpack_from(endian + "Q", data, base + 48)[0]
                )
    elif elf_class == 1:
        phoff = struct.unpack_from(endian + "I", data, 28)[0]
        phentsize = struct.unpack_from(endian + "H", data, 42)[0]
        phnum = struct.unpack_from(endian + "H", data, 44)[0]
        for index in range(phnum):
            base = phoff + index * phentsize
            if base + 32 > len(data):
                break
            p_type = struct.unpack_from(endian + "I", data, base)[0]
            if p_type == PT_LOAD:
                aligns.append(
                    struct.unpack_from(endian + "I", data, base + 28)[0]
                )
    else:
        return None
    return aligns


def check_apk(apk):
    problems = []
    with zipfile.ZipFile(apk) as archive:
        for info in archive.infolist():
            name = info.filename
            if not (name.startswith("lib/") and name.endswith(".so")):
                continue
            if info.compress_type != zipfile.ZIP_STORED:
                problems.append(
                    f"{apk}: {name} is compressed in the APK; "
                    "16 KB alignment requires stored entries"
                )
                continue
            offset = entry_data_offset(apk, info)
            if offset is None or offset % PAGE != 0:
                problems.append(
                    f"{apk}: {name} data offset {offset} is not "
                    f"{PAGE}-aligned in the APK"
                )
            aligns = load_alignments(archive.read(name))
            if aligns is None:
                problems.append(f"{apk}: {name} is not a readable ELF")
            elif not aligns:
                problems.append(f"{apk}: {name} has no PT_LOAD segments")
            else:
                for align in aligns:
                    if align < PAGE:
                        problems.append(
                            f"{apk}: {name} has a PT_LOAD segment "
                            f"with p_align={align} (< {PAGE})"
                        )
    return problems


def main(argv):
    if len(argv) < 2:
        print("usage: check-16kb-alignment.py <apk> [<apk> ...]",
              file=sys.stderr)
        return 2
    problems = []
    for apk in argv[1:]:
        problems.extend(check_apk(apk))
    if problems:
        print("16 KB page-size alignment gate FAILED:")
        for problem in problems:
            print(f"  {problem}")
        return 1
    print("16 KB page-size alignment gate passed for: "
          + ", ".join(argv[1:]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
