#!/usr/bin/env python3
"""Makes a copy of the Vela watch image that shows quick apps at a real Redmi Watch's size.

The emulator SDK's only watch image (vela-miwear-watch-5.0) is built for a round 466 x 466 watch: the framebuffer
follows the VVD (432 x 514), but the system sizes every quick app's root to 466 x 466 (lv_obj_set_size in the quick
app host's on_create) and miwear_get_screen_width/height return 466. A page then lays out 466 wide (cut off on the
right, centred 17 px right of the middle) and 466 high (the bottom 48 px cut off), which a Redmi Watch does not do.
This copies the image to vela-miwear-watch-5.0-<w>x<h> and patches those three places to <w> x <h>:

  python3 tools/emulator/patch_image.py              432 x 514, Redmi Watch 6
  python3 tools/emulator/patch_image.py 410 502      Redmi Watch 6 Lite

Every patched instruction is checked first; the script refuses an image it does not recognise. No dependencies.
"""
import os
import shutil
import struct
import subprocess
import sys

SDK = os.path.expanduser('~/.vela/sdk/system-images')
SOURCE = 'vela-miwear-watch-5.0'


def segments(elf):
    """(vaddr, offset, filesz) of the PT_LOAD segments of a 32-bit little-endian ELF."""
    phoff, = struct.unpack_from('<I', elf, 0x1C)
    phentsize, phnum = struct.unpack_from('<HH', elf, 0x2A)
    out = []
    for i in range(phnum):
        p_type, p_offset, p_vaddr, _, p_filesz = struct.unpack_from('<IIIII', elf, phoff + i * phentsize)
        if p_type == 1:
            out.append((p_vaddr, p_offset, p_filesz))
    return out


def offset(segs, addr):
    for vaddr, off, size in segs:
        if vaddr <= addr < vaddr + size:
            return off + addr - vaddr
    raise SystemExit('address %#x is not in the image' % addr)


def symbols(path):
    out = subprocess.run(['nm', path], capture_output=True, text=True, check=True).stdout
    table = {}
    for line in out.splitlines():
        parts = line.split()
        if len(parts) == 3:
            table.setdefault(parts[2], int(parts[0], 16) & ~1)
    return table


def movw(rd, imm):
    """Thumb-2 MOVW rd, #imm (T3)."""
    return struct.pack('<HH', 0xF240 | (((imm >> 11) & 1) << 10) | ((imm >> 12) & 0xF),
                       (((imm >> 8) & 7) << 12) | (rd << 8) | (imm & 0xFF))


def branch(src, dst, link):
    """Thumb-2 BL (link) or B.W from src to dst."""
    off = dst - (src + 4)
    assert -(1 << 24) <= off < (1 << 24) and off % 2 == 0
    s, i1, i2 = (off >> 24) & 1, (off >> 23) & 1, (off >> 22) & 1
    j1, j2 = (~i1 ^ s) & 1, (~i2 ^ s) & 1
    return struct.pack('<HH', 0xF000 | (s << 10) | ((off >> 12) & 0x3FF),
                       (0xD000 if link else 0x9000) | (j1 << 13) | (j2 << 11) | ((off >> 1) & 0x7FF))


def bl_target(code, at, src):
    """The target of the BL at code[at:at+4] (src is its address), or None."""
    h1, h2 = struct.unpack_from('<HH', code, at)
    if h1 & 0xF800 != 0xF000 or h2 & 0xD000 != 0xD000:
        return None
    s = (h1 >> 10) & 1
    i1, i2 = ~((h2 >> 13) & 1 ^ s) & 1, ~((h2 >> 11) & 1 ^ s) & 1
    off = (s << 24) | (i1 << 23) | (i2 << 22) | ((h1 & 0x3FF) << 12) | ((h2 & 0x7FF) << 1)
    if s:
        off -= 1 << 25
    return src + 4 + off


def main():
    width, height = (int(sys.argv[1]), int(sys.argv[2])) if len(sys.argv) == 3 else (432, 514)
    source = os.path.join(SDK, SOURCE)
    target = os.path.join(SDK, '%s-%dx%d' % (SOURCE, width, height))
    nuttx = os.path.join(source, 'nuttx')
    if not os.path.exists(nuttx):
        raise SystemExit('no %s: run `npx aiot initEmulatorEnv` in vela/ first' % source)
    elf = bytearray(open(nuttx, 'rb').read())
    segs = segments(elf)
    sym = symbols(nuttx)
    mov_466 = bytes.fromhex('4ff4e970')  # mov.w r0, #466
    patches = []

    # 1. The system's screen size.
    for name, value in (('miwear_get_screen_width', width), ('miwear_get_screen_height', height)):
        at = offset(segs, sym[name] + 2)  # after push {r7}
        if elf[at:at + 4] != mov_466:
            raise SystemExit('%s: unexpected code, not the known image' % name)
        patches.append((at, movw(0, value)))

    # 2. The quick app's root: bl lvx_style_root; mov.w r2, #466; mov r0, r6; mov r1, r2; bl lv_obj_set_size, then
    #    quickapp_interface_launch_app with that root (the reminder screen has the same sequence). The
    #    call goes to a stub that loads <w>, <h> and jumps on to lv_obj_set_size (the site has no room for two
    #    constants). The stub replaces rsa_sign_file, a provisioning tool the running watch never calls.
    pattern = bytes.fromhex('4ff4e972') + bytes.fromhex('3046') + bytes.fromhex('1146')
    sites = []
    start = 0
    while True:
        at = elf.find(pattern, start)
        if at < 0:
            break
        start = at + 2
        vaddr = next(v + at - o for v, o, s in segs if o <= at < o + s)
        launches = any(bl_target(elf, at + k, vaddr + k) == sym['quickapp_interface_launch_app'] for k in range(12, 96, 2))
        if bl_target(elf, at + 8, vaddr + 8) == sym['lv_obj_set_size'] and \
                bl_target(elf, at - 4, vaddr - 4) == sym['lvx_style_root'] and launches:
            sites.append((at, vaddr))
    if len(sites) != 1:
        raise SystemExit('quick app root: found %d sites, expected 1' % len(sites))
    at, vaddr = sites[0]
    cave = sym['_Z13rsa_sign_filePKcS0_S0_S0_']
    stub = movw(1, width) + movw(2, height) + branch(cave + 8, sym['lv_obj_set_size'], False)
    patches.append((offset(segs, cave), stub))
    patches.append((at + 8, branch(vaddr + 8, cave, True)))

    os.makedirs(target, exist_ok=True)
    for name in os.listdir(source):
        if name != 'nuttx':
            shutil.copy2(os.path.join(source, name), os.path.join(target, name))
    for at, code in patches:
        elf[at:at + len(code)] = code
    with open(os.path.join(target, 'nuttx'), 'wb') as f:
        f.write(elf)
    os.chmod(os.path.join(target, 'nuttx'), 0o755)
    print(target)


if __name__ == '__main__':
    main()
