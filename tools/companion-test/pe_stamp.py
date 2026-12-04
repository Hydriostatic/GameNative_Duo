#!/usr/bin/env python3
"""Print a PE file's TimeDateStamp and bitness, for a pack's game.build.peTimestamp.

    python3 pe_stamp.py "C:/Program Files (x86)/Steam/steamapps/common/PSYCHO-PASS/PSY.exe"
"""
import struct
import sys

with open(sys.argv[1], "rb") as f:
    data = f.read(0x1000)
if data[:2] != b"MZ":
    sys.exit("not a PE file")
pe = struct.unpack_from("<I", data, 0x3C)[0]
if data[pe:pe + 4] != b"PE\0\0":
    sys.exit("no PE header")
machine, _, stamp = struct.unpack_from("<HHI", data, pe + 4)
magic = struct.unpack_from("<H", data, pe + 24)[0]
bits = {0x10B: 32, 0x20B: 64}.get(magic, "?")
print(f'"peTimestamp": "0x{stamp:08X}"   ({bits}-bit, machine 0x{machine:04X})')
