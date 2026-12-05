#!/usr/bin/env python3
"""Builds the sample packs deterministically (fixed timestamps, sorted entries) so their SHA-256 is stable.
Usage: python3 tools/build_packs.py [extra_output_dir]
- packs/src/<name>/manifest.json (+ images/) -> app/src/main/assets/packs/vex-<name>.vexpack
- a pack without images is also written as plain JSON (vex-<name>.json) to show both formats."""
import json, os, sys, zipfile, colorsys
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "packs", "src")
OUT = [os.path.join(ROOT, "app", "src", "main", "assets", "packs")] + sys.argv[1:]
JSON_ONLY = {"aussie-trivia"}          # shipped as plain .json to show that format

def neon_frames():
    """Neon Reef sprites: the GPL squid frames recoloured (green -> cyan, highlights -> coral)."""
    from PIL import Image
    src = os.path.join(ROOT, "app", "src", "main", "assets", "sprites", "alpha")
    dst = os.path.join(SRC, "neon-reef", "images")
    os.makedirs(dst, exist_ok=True)
    for pose, n in (("hover", 8), ("float", 8), ("talk", 4)):
        for i in range(n):
            im = Image.open(os.path.join(src, f"{pose}_{i:02d}_r.webp")).convert("RGBA")
            px = im.load()
            for y in range(im.height):
                for x in range(im.width):
                    r, g, b, a = px[x, y]
                    if a == 0: continue
                    h, s, v = colorsys.rgb_to_hsv(r / 255, g / 255, b / 255)
                    if s > 0.2 and g >= r and g >= b:      # the glowing green bits -> cyan (bright) / coral (deep)
                        h, s = (0.52 if v > 0.45 else 0.93), min(1.0, s * 1.4)
                        rr, gg, bb = colorsys.hsv_to_rgb(h, s, min(1.0, v * 1.15))
                    else:                                  # armour: a cool teal sheen
                        rr, gg, bb = r / 255 * 0.8 + 0.06, g / 255 * 0.85 + 0.12, b / 255 * 0.85 + 0.16
                    px[x, y] = (min(255, int(rr * 255)), min(255, int(gg * 255)), min(255, int(bb * 255)), a)
            im.save(os.path.join(dst, f"{pose}_{i}.webp"), "WEBP", quality=90, method=6)

def necrotic_frames():
    """Necrotic sprites: the GPL squid frames recoloured (green glow -> blood red veins/eyes, armour blackened)."""
    from PIL import Image
    src = os.path.join(ROOT, "app", "src", "main", "assets", "sprites", "alpha")
    dst = os.path.join(SRC, "necrotic", "images")
    os.makedirs(dst, exist_ok=True)
    for pose, n in (("hover", 8), ("float", 8), ("talk", 4)):
        for i in range(n):
            im = Image.open(os.path.join(src, f"{pose}_{i:02d}_r.webp")).convert("RGBA")
            px = im.load()
            for y in range(im.height):
                for x in range(im.width):
                    r, g, b, a = px[x, y]
                    if a == 0: continue
                    h, s, v = colorsys.rgb_to_hsv(r / 255, g / 255, b / 255)
                    if s > 0.2 and g >= r and g >= b:      # glowing green -> necrotic red (bright eyes) / blood (veins)
                        if v > 0.45:
                            h, s, v = 0.995, min(1.0, s * 1.25), min(1.0, v * 1.08)
                        else:
                            h, s, v = 0.0, min(1.0, s * 1.35), max(0.22, min(0.58, v * 1.05))
                        rr, gg, bb = colorsys.hsv_to_rgb(h, s, v)
                    else:                                  # armour: blackened, faint crimson sheen on highlights
                        rr = r / 255 * 0.58 + (0.10 if v > 0.28 else 0.02)
                        gg = g / 255 * 0.38
                        bb = b / 255 * 0.36
                    px[x, y] = (min(255, int(rr * 255)), min(255, int(gg * 255)), min(255, int(bb * 255)), a)
            im.save(os.path.join(dst, f"{pose}_{i}.webp"), "WEBP", quality=90, method=6)


def build(name):
    d = os.path.join(SRC, name)
    manifest = json.load(open(os.path.join(d, "manifest.json")))
    data = json.dumps(manifest, indent=2, ensure_ascii=False).encode() + b"\n"
    files = [("manifest.json", data)]
    img = os.path.join(d, "images")
    if os.path.isdir(img):
        for f in sorted(os.listdir(img)):
            files.append((f"images/{f}", open(os.path.join(img, f), "rb").read()))
    for out in OUT:
        os.makedirs(out, exist_ok=True)
        if name in JSON_ONLY and len(files) == 1:
            p = os.path.join(out, f"vex-{name}.json"); open(p, "wb").write(data)
        else:
            p = os.path.join(out, f"vex-{name}.vexpack")
            with zipfile.ZipFile(p, "w", zipfile.ZIP_DEFLATED) as z:
                for n, b in files:
                    zi = zipfile.ZipInfo(n, date_time=(2026, 1, 1, 0, 0, 0)); zi.compress_type = zipfile.ZIP_DEFLATED
                    zi.external_attr = 0o644 << 16
                    z.writestr(zi, b)
        print(p, os.path.getsize(p))

if __name__ == "__main__":
    if not os.path.isdir(os.path.join(SRC, "neon-reef", "images")) or not os.listdir(os.path.join(SRC, "neon-reef", "images")):
        neon_frames()
    if not os.path.isdir(os.path.join(SRC, "necrotic", "images")) or not os.listdir(os.path.join(SRC, "necrotic", "images")):
        necrotic_frames()
    for n in sorted(os.listdir(SRC)):
        if os.path.isdir(os.path.join(SRC, n)):
            build(n)
