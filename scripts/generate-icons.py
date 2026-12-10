#!/usr/bin/env python3
"""Regenerate app icons from the photo-faithful v2 logo concepts.

- Cleaned hero (side-pure, assets/logo-concepts-v3/): primary brand
  mark -> src-tauri/icons/* desktop icons and public/logo.png (the
  in-app header brand mark)
- Concept 2 (front-face): Android launcher icon -> mipmap legacy
  full-bleed icons plus adaptive-icon foregrounds (transparent cutout
  kept inside the 66dp safe zone)
- Concept 3 (side-climb): public/climb.png transparent cutout for the
  no-signal watermark / splash art in the driving screen

Concept PNGs live in assets/logo-concepts-v2/ (regenerate them with
scripts/generate-logo-concepts-v2.py). Concept art is square-cropped
to its content with a small margin so the car fills the frame, and
cutouts are made by flood-filling the (solid) background colour in
from the image edges, so enclosed dark parts of the car survive.

Run after changing the concepts. Requires Pillow.
"""
import os
import sys
from collections import deque

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "src-tauri", "gen", "android", "app", "src", "main", "res")
CONCEPTS = os.path.join(ROOT, "assets", "logo-concepts-v2")
CONCEPTS_V3 = os.path.join(ROOT, "assets", "logo-concepts-v3")
BG = (20, 21, 24, 255)


def load_concept(name, base=CONCEPTS):
    from PIL import Image

    return Image.open(os.path.join(base, name)).convert("RGBA")


def content_bbox(img):
    from PIL import Image, ImageChops

    bg = Image.new("RGB", img.size, BG[:3])
    diff = ImageChops.difference(img.convert("RGB"), bg).convert("L")
    diff = diff.point(lambda v: 255 if v > 12 else 0)
    return diff.getbbox()


def square_crop(img, pad_frac=0.06):
    """Crop to the drawing's bounding box, centred in a square padded
    with the concept background colour."""
    from PIL import Image

    x0, y0, x1, y1 = content_bbox(img)
    side = int(round(max(x1 - x0, y1 - y0) * (1 + 2 * pad_frac)))
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    out = Image.new("RGBA", (side, side), BG)
    left, top = int(round(cx - side / 2)), int(round(cy - side / 2))
    sx0, sy0 = max(left, 0), max(top, 0)
    sx1, sy1 = min(left + side, img.width), min(top + side, img.height)
    out.paste(img.crop((sx0, sy0, sx1, sy1)), (sx0 - left, sy0 - top))
    return out


def cutout(img, thresh=10):
    """Make the background transparent: flood-fill in from the edges
    through pixels close to BG; enclosed parts of the car keep alpha."""
    im = img.convert("RGBA")
    w, h = im.size
    px = im.load()
    seen = bytearray(w * h)
    queue = deque()

    def is_bg(x, y):
        r, g, b, a = px[x, y]
        return (
            a > 0
            and abs(r - BG[0]) <= thresh
            and abs(g - BG[1]) <= thresh
            and abs(b - BG[2]) <= thresh
        )

    def seed(x, y):
        i = y * w + x
        if not seen[i] and is_bg(x, y):
            seen[i] = 1
            queue.append((x, y))

    for x in range(w):
        seed(x, 0)
        seed(x, h - 1)
    for y in range(h):
        seed(0, y)
        seed(w - 1, y)

    while queue:
        x, y = queue.popleft()
        px[x, y] = (BG[0], BG[1], BG[2], 0)
        for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if 0 <= nx < w and 0 <= ny < h and not seen[ny * w + nx] and is_bg(nx, ny):
                seen[ny * w + nx] = 1
                queue.append((nx, ny))
    return im


def main() -> int:
    try:
        from PIL import Image
    except ImportError:
        print("Pillow required: pip install Pillow", file=sys.stderr)
        return 1

    hero = square_crop(load_concept("concept-3-side-pure.png", CONCEPTS_V3))
    front = square_crop(load_concept("concept-2-front-face.png"))
    climb = cutout(load_concept("concept-3-side-climb.png"))

    icons_dir = os.path.join(ROOT, "src-tauri", "icons")
    os.makedirs(icons_dir, exist_ok=True)
    for name, size in [("32x32.png", 32), ("64x64.png", 64), ("128x128.png", 128), ("icon.png", 512)]:
        hero.resize((size, size), Image.LANCZOS).save(os.path.join(icons_dir, name))
    hero.resize((512, 512), Image.LANCZOS).save(
        os.path.join(icons_dir, "icon.ico"), format="ICO",
        sizes=[(16, 16), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)],
    )

    # In-app assets: header brand mark (#1) and no-signal art (#3).
    public = os.path.join(ROOT, "public")
    os.makedirs(public, exist_ok=True)
    hero.resize((512, 512), Image.LANCZOS).save(os.path.join(public, "logo.png"))
    climb.save(os.path.join(public, "climb.png"))

    # Android launcher icons from #2: legacy full-bleed + adaptive
    # foregrounds (transparent cutout in the 66dp safe zone).
    densities = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    front_fg = cutout(front)
    for name, px in densities.items():
        d = os.path.join(RES, f"mipmap-{name}")
        os.makedirs(d, exist_ok=True)
        legacy = front.resize((px, px), Image.LANCZOS)
        legacy.save(os.path.join(d, "ic_launcher.png"))
        legacy.save(os.path.join(d, "ic_launcher_round.png"))
        canvas_px = round(px * 108 / 48)
        inner = round(px * 66 / 48)
        canvas = Image.new("RGBA", (canvas_px, canvas_px), (0, 0, 0, 0))
        fg = front_fg.resize((inner, inner), Image.LANCZOS)
        off = (canvas_px - inner) // 2
        canvas.paste(fg, (off, off), fg)
        canvas.save(os.path.join(d, "ic_launcher_foreground.png"))
    print("icons regenerated")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
