"""Draws Privacy's package icon into <output-dir>: icon.png (96x96
white alpha mask the host loads and tints with the theme), a shield
with a keyhole. No accent colour is baked in. Stdlib only.
Usage: python -I make_art.py <output-dir>"""
import os
import struct
import sys
import zlib

SUPERSAMPLE = 4


def png(w, h, rows):
    raw = b"".join(b"\x00" + bytes(r) for r in rows)

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))
    return (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw, 9))
            + chunk(b"IEND", b""))


def in_glyph(x, y):
    """Shield in unit coordinates (-1..1, y down) with a keyhole cut out."""
    if (x * x + (y + 0.16) ** 2) < 0.045 or (abs(x) < 0.085 and -0.1 < y < 0.34):
        return False
    if y < -0.62 or y > 0.88:
        return False
    if y < 0.05:
        return abs(x) < 0.68
    return abs(x) < 0.68 * (1 - ((y - 0.05) / 0.83) ** 2) ** 0.5


def coverage(px, py, n):
    hits = 0
    r = n * 0.44
    for sy in range(SUPERSAMPLE):
        for sx in range(SUPERSAMPLE):
            x = (px + (sx + 0.5) / SUPERSAMPLE - n / 2) / r
            y = (py + (sy + 0.5) / SUPERSAMPLE - n / 2) / r
            if in_glyph(x, y):
                hits += 1
    return hits / (SUPERSAMPLE * SUPERSAMPLE)


def mask(n):
    rows = []
    for py in range(n):
        row = []
        for px in range(n):
            row += [255, 255, 255, round(255 * coverage(px, py, n))]
        rows.append(row)
    return png(n, n, rows)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, "icon.png"), "wb") as f:
        f.write(mask(96))
    print("wrote icon.png")


if __name__ == "__main__":
    main()
