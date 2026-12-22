"""Draws Watch Stats' package artwork into <output-dir>: icon.png (192x192)
and banner.png (960x360), a white three-bar chart on the module accent.
Stdlib only. Usage: python -I make_art.py <output-dir>"""
import os
import struct
import sys
import zlib

ACCENT = (0x2E, 0x9E, 0x6B)
WHITE = (255, 255, 255)


def png(w, h, rows):
    raw = b"".join(b"\x00" + bytes(r) for r in rows)

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9))
            + chunk(b"IEND", b""))


def in_glyph(x, y):
    """Bar chart in unit coordinates (-1..1, y down): three bars standing
    on one line."""
    if y > 0.72:
        return False
    for x0, top in ((-0.76, 0.1), (-0.21, -0.32), (0.34, -0.74)):
        if x0 <= x <= x0 + 0.42 and y >= top:
            return True
    return False


def glyph_at(px, py, cx, cy, r):
    return in_glyph((px + 0.5 - cx) / r, (py + 0.5 - cy) / r)


def solid(w, h, cx, cy, r):
    rows = []
    for y in range(h):
        row = []
        for x in range(w):
            row += list(WHITE if glyph_at(x, y, cx, cy, r) else ACCENT)
        rows.append(row)
    return png(w, h, rows)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    os.makedirs(out, exist_ok=True)
    files = {
        "icon.png": solid(192, 192, 96, 96, 62),
        "banner.png": solid(960, 360, 480, 180, 110),
    }
    for name, data in files.items():
        with open(os.path.join(out, name), "wb") as f:
            f.write(data)
        print("wrote", name)


if __name__ == "__main__":
    main()
