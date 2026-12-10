#!/usr/bin/env python3
"""Generate KF32 FPV logo concepts (owner selection round).

Renders six distinct 512x512 concepts parametrically with Pillow primitives,
plus a labeled contact sheet. Output goes only to assets/logo-concepts/;
nothing in the app is touched. Coordinates below are in a 512-unit space and
each concept is drawn supersampled (4x) then downscaled for clean edges.

Run from the repo root:  python3 scripts/generate-logo-concepts.py
Requires Pillow.
"""
import math
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "assets", "logo-concepts")
SS = 4  # supersampling factor

NAVY = (11, 18, 32, 255)
NAVY_DEEP = (7, 12, 22, 255)
SLATE = (24, 38, 62, 255)
SLATE_LT = (42, 60, 92, 255)
CYAN = (34, 211, 238, 255)
CYAN_LT = (125, 230, 245, 255)
PINK = (244, 114, 182, 255)
WHITE = (240, 248, 255, 255)


# ---------- scaled primitive helpers (coords in 512-space) ----------

def rr(d, box, rad, s, **kw):
    d.rounded_rectangle([box[0] * s, box[1] * s, box[2] * s, box[3] * s],
                        radius=rad * s, **kw)


def ell(d, box, s, **kw):
    d.ellipse([box[0] * s, box[1] * s, box[2] * s, box[3] * s], **kw)


def circ(d, cx, cy, r, s, **kw):
    ell(d, [cx - r, cy - r, cx + r, cy + r], s, **kw)


def line(d, pts, s, **kw):
    d.line([(x * s, y * s) for x, y in pts], joint="curve", **kw)


def arc(d, cx, cy, r, a0, a1, s, **kw):
    d.arc([(cx - r) * s, (cy - r) * s, (cx + r) * s, (cy + r) * s],
          start=a0, end=a1, **kw)


def w(px, s):
    return max(1, int(round(px * s)))


def rot(x, y, cx, cy, deg):
    a = math.radians(deg)
    dx, dy = x - cx, y - cy
    return (cx + dx * math.cos(a) - dy * math.sin(a),
            cy + dx * math.sin(a) + dy * math.cos(a))


def rot_rect(cx, cy, hw, hh, deg):
    """Polygon of a rectangle (half-width/height hw/hh) rotated about its centre."""
    pts = [(cx - hw, cy - hh), (cx + hw, cy - hh), (cx + hw, cy + hh), (cx - hw, cy + hh)]
    return [rot(x, y, cx, cy, deg) for x, y in pts]


def poly(d, pts, s, **kw):
    d.polygon([(x * s, y * s) for x, y in pts], **kw)


def pline(d, pts, s, **kw):
    d.line([(x * s, y * s) for x, y in pts], joint="curve", **kw)


def canvas():
    img = __import__("PIL.Image", fromlist=["Image"]).new("RGBA", (512 * SS, 512 * SS), NAVY)
    return img, SS


def finish(img):
    from PIL import Image
    return img.resize((512, 512), Image.LANCZOS)


# ---------- concept 1: front-view ----------

def draw_front_view():
    img, s = canvas()
    d = __import__("PIL.ImageDraw", fromlist=["ImageDraw"]).Draw(img)
    # ground shadow
    ell(d, [92, 428, 420, 460], s, fill=(17, 29, 50, 255))
    # wheels (behind body): hubs sit fully below the body line, never clipped
    for cx in (152, 360):
        circ(d, cx, 388, 56, s, fill=CYAN)
        circ(d, cx, 388, 25, s, fill=NAVY)
        circ(d, cx, 388, 11, s, fill=PINK)
    # body
    rr(d, [72, 252, 440, 364], 38, s, fill=CYAN)
    rr(d, [94, 266, 418, 284], 9, s, fill=CYAN_LT)
    # camera pod
    rr(d, [152, 178, 360, 278], 36, s, fill=PINK)
    # headlights + grille
    for cx in (120, 392):
        circ(d, cx, 308, 16, s, fill=WHITE)
        circ(d, cx, 308, 7, s, fill=NAVY)
    rr(d, [214, 326, 298, 348], 11, s, fill=NAVY)
    # camera lens, straddling pod/body seam
    circ(d, 256, 258, 51, s, fill=NAVY)
    circ(d, 256, 258, 37, s, fill=CYAN)
    circ(d, 256, 258, 22, s, fill=NAVY)
    circ(d, 247, 248, 7, s, fill=WHITE)
    return finish(img)


# ---------- concept 2: top-down-climber ----------

def draw_top_down_climber():
    img, s = canvas()
    d = __import__("PIL.ImageDraw", fromlist=["ImageDraw"]).Draw(img)
    # ground disc
    circ(d, 256, 256, 194, s, fill=(19, 31, 52, 255), outline=SLATE_LT, width=w(4, s))
    # rocks on the ground
    for (x, y, r, a) in [(112, 344, 20, 20), (396, 356, 16, 70), (382, 128, 13, 10), (122, 158, 12, 45)]:
        poly(d, rot_rect(x, y, r, r * 0.7, a), s, fill=SLATE)
    for (x, y, r) in [(150, 398, 6), (352, 410, 5), (104, 252, 5)]:
        circ(d, x, y, r, s, fill=SLATE_LT)
    # axles (behind body)
    line(d, [(150, 152), (362, 152)], s, fill=NAVY_DEEP, width=w(14, s))
    line(d, [(150, 360), (362, 360)], s, fill=NAVY_DEEP, width=w(14, s))
    # wheels at corners (front pair slightly turned)
    for (cx, cy, ang) in [(150, 152, -12), (362, 152, -12), (150, 360, 0), (362, 360, 0)]:
        poly(d, rot_rect(cx, cy, 27, 56, ang), s, fill=NAVY_DEEP, outline=CYAN, width=w(8, s))
        x1, y1 = rot(cx, cy - 36, cx, cy, ang)
        x2, y2 = rot(cx, cy + 36, cx, cy, ang)
        line(d, [(x1, y1), (x2, y2)], s, fill=CYAN, width=w(10, s))
    # body, nose up
    rr(d, [178, 108, 334, 404], 38, s, fill=CYAN)
    # cabin / camera housing (pink) at the front
    rr(d, [196, 132, 316, 234], 26, s, fill=PINK)
    # camera mast dot at the very front, over the cabin
    circ(d, 256, 164, 27, s, fill=NAVY)
    circ(d, 256, 164, 17, s, fill=CYAN)
    circ(d, 256, 164, 8, s, fill=NAVY)
    circ(d, 249, 157, 4, s, fill=WHITE)
    # roll bar between cabin and bed
    rr(d, [202, 246, 310, 260], 7, s, fill=NAVY)
    # rear bed with spare tyre
    rr(d, [198, 272, 314, 384], 22, s, fill=NAVY)
    circ(d, 256, 328, 39, s, fill=SLATE, outline=CYAN, width=w(6, s))
    circ(d, 256, 328, 13, s, fill=PINK)
    circ(d, 256, 328, 5, s, fill=NAVY)
    # headlights on the front corners
    for cx in (198, 314):
        circ(d, cx, 124, 10, s, fill=WHITE)
    # side steps
    for x0 in (162, 334):
        rr(d, [x0, 252, x0 + 16, 300], 7, s, fill=PINK)
    return finish(img)


# ---------- concept 3: fpv-goggles ----------

def draw_fpv_goggles():
    img, s = canvas()
    d = __import__("PIL.ImageDraw", fromlist=["ImageDraw"]).Draw(img)
    # signal arcs above the goggles
    arc(d, 256, 186, 44, 192, 348, s, fill=PINK, width=w(16, s))
    arc(d, 256, 186, 74, 192, 348, s, fill=CYAN, width=w(16, s))
    arc(d, 256, 186, 104, 196, 344, s, fill=CYAN_LT, width=w(16, s))
    circ(d, 256, 186, 12, s, fill=PINK)
    # head strap behind the goggles
    rr(d, [46, 224, 466, 284], 30, s, fill=PINK)
    for cx in (70, 442):
        circ(d, cx, 254, 10, s, fill=NAVY)
    # goggles body
    rr(d, [84, 196, 428, 348], 78, s, fill=CYAN)
    rr(d, [122, 214, 390, 234], 10, s, fill=CYAN_LT)
    # lenses with pink pupils
    for cx in (183, 329):
        ell(d, [cx - 45, 240, cx + 45, 310], s, fill=NAVY)
        circ(d, cx, 275, 17, s, fill=PINK)
        circ(d, cx - 6, 268, 6, s, fill=WHITE)
    # bridge sensor between the lenses
    circ(d, 256, 275, 15, s, fill=NAVY)
    circ(d, 256, 275, 7, s, fill=PINK)
    # nose notch along the bottom edge
    ell(d, [222, 306, 290, 366], s, fill=NAVY)
    return finish(img)


# ---------- concept 4: tire-lens ----------

def draw_tire_lens():
    img, s = canvas()
    d = __import__("PIL.ImageDraw", fromlist=["ImageDraw"]).Draw(img)
    cx = cy = 256
    # tyre ring
    circ(d, cx, cy, 184, s, fill=CYAN)
    # tread blocks embedded in the ring (inside the outer edge, so no gear teeth)
    for k in range(16):
        a = math.radians(k * 22.5 + 11)
        tx, ty = cx + 158 * math.cos(a), cy + 158 * math.sin(a)
        poly(d, rot_rect(tx, ty, 18, 14, math.degrees(a)), s, fill=NAVY)
    # inner void + lug bolts
    circ(d, cx, cy, 122, s, fill=NAVY)
    for k in range(6):
        a = math.radians(k * 60 + 30)
        circ(d, cx + 105 * math.cos(a), cy + 105 * math.sin(a), 9, s, fill=CYAN)
    # lens: pink disc, navy ring, hexagonal aperture
    circ(d, cx, cy, 89, s, fill=PINK)
    circ(d, cx, cy, 66, s, fill=NAVY)
    hexpts = [(cx + 52 * math.cos(math.radians(-90 + 60 * k)),
               cy + 52 * math.sin(math.radians(-90 + 60 * k))) for k in range(6)]
    poly(d, hexpts, s, fill=PINK)
    circ(d, cx, cy, 27, s, fill=CYAN)
    circ(d, cx, cy, 13, s, fill=NAVY)
    circ(d, cx - 9, cy - 9, 5, s, fill=WHITE)
    return finish(img)


# ---------- concept 5: mountain-route ----------

def draw_mountain_route():
    from PIL import Image, ImageDraw
    img, s = canvas()
    d = ImageDraw.Draw(img)
    # plain pink sun, top left
    circ(d, 100, 104, 32, s, fill=PINK)
    # one main slope rising to a peak at right, running edge-to-edge so the
    # ridge line crops at the frame instead of poking past the fill
    ridge = [(-12, 452), (120, 392), (395, 278), (524, 426)]
    poly(d, ridge + [(524, 524), (-12, 524)], s, fill=(29, 49, 78, 255))
    pline(d, ridge, s, fill=CYAN, width=w(12, s))
    # pink snow cap on the peak, clear ahead of the car's nose
    poly(d, [(395, 278), (373, 306), (384, 300), (395, 313), (406, 300), (417, 306)], s, fill=PINK)
    # --- side-profile car tile, tilted nose-up along the slope ---
    # wheels are dark discs drawn OVER the body so they read at any rotation
    tile = Image.new("RGBA", (300 * 2, 158 * 2), (0, 0, 0, 0))
    td = ImageDraw.Draw(tile)
    ts = 2.0
    rr(td, [16, 58, 284, 126], 24, ts, fill=CYAN)
    rr(td, [68, 116, 232, 134], 8, ts, fill=NAVY_DEEP)  # dark chassis between the wheels
    rr(td, [88, 12, 198, 72], 22, ts, fill=PINK)
    rr(td, [104, 28, 140, 64], 9, ts, fill=NAVY)  # rear side window
    poly(td, [(158, 26), (188, 26), (196, 64), (158, 64)], ts, fill=NAVY)  # windshield
    circ(td, 177, 45, 7, ts, fill=CYAN)
    circ(td, 268, 88, 9, ts, fill=WHITE)
    for cx in (64, 236):
        circ(td, cx, 112, 38, ts, fill=NAVY_DEEP, outline=CYAN, width=w(7, ts))
        circ(td, cx, 112, 15, ts, fill=CYAN)
        circ(td, cx, 112, 7, ts, fill=PINK)
    rotated = tile.rotate(20, resample=Image.BICUBIC, expand=True)
    tile_big = rotated.resize((rotated.width * 2, rotated.height * 2), Image.LANCZOS)
    # centre the car on the slope, nose clear of the peak ahead
    cx, cy = 206 * s, 311 * s
    img.alpha_composite(tile_big, (int(cx - tile_big.width // 2), int(cy - tile_big.height // 2)))
    return finish(img)


# ---------- concept 6: signal-car ----------

def draw_signal_car():
    img, s = canvas()
    d = __import__("PIL.ImageDraw", fromlist=["ImageDraw"]).Draw(img)
    lw = w(17, s)
    # wi-fi arcs above the car
    arc(d, 256, 178, 42, 188, 352, s, fill=PINK, width=w(16, s))
    arc(d, 256, 178, 72, 188, 352, s, fill=CYAN, width=w(16, s))
    arc(d, 256, 178, 102, 194, 346, s, fill=WHITE, width=w(16, s))
    circ(d, 256, 178, 12, s, fill=PINK)
    # car outline (single-weight line art)
    pline(d, [(92, 352), (92, 304), (152, 304), (196, 246), (218, 234),
              (300, 234), (322, 246), (360, 304), (420, 304), (420, 352)],
          s, fill=WHITE, width=lw)
    # wheel arches + bottom line segments between the wheels
    for cx in (165, 347):
        arc(d, cx, 356, 59, 180, 360, s, fill=WHITE, width=lw)
    line(d, [(92, 356), (106, 356)], s, fill=WHITE, width=lw)
    line(d, [(209, 356), (303, 356)], s, fill=WHITE, width=lw)
    line(d, [(391, 356), (420, 356)], s, fill=WHITE, width=lw)
    # wheels: cyan outline circles, pink hub dots
    for cx in (165, 347):
        circ(d, cx, 356, 44, s, outline=CYAN, width=lw)
        circ(d, cx, 356, 10, s, fill=PINK)
    # window divider, door handle, lights
    line(d, [(256, 234), (256, 304)], s, fill=WHITE, width=w(13, s))
    line(d, [(268, 320), (292, 320)], s, fill=PINK, width=w(10, s))
    circ(d, 110, 322, 8, s, fill=PINK)
    rr(d, [402, 314, 420, 328], 6, s, fill=PINK)
    # ground dashes
    for (x0, x1) in [(76, 140), (180, 256), (296, 372), (412, 436)]:
        line(d, [(x0, 420), (x1, 420)], s, fill=CYAN, width=w(13, s))
    return finish(img)


CONCEPTS = [
    ("front-view", draw_front_view),
    ("top-down-climber", draw_top_down_climber),
    ("fpv-goggles", draw_fpv_goggles),
    ("tire-lens", draw_tire_lens),
    ("mountain-route", draw_mountain_route),
    ("signal-car", draw_signal_car),
]


def load_font(size):
    from PIL import ImageFont
    for path in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                 "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"):
        try:
            return ImageFont.truetype(path, size)
        except OSError:
            continue
    return ImageFont.load_default()


def contact_sheet(images):
    from PIL import Image, ImageDraw
    cell, gap, pad, label_h = 256, 24, 28, 38
    width = pad * 2 + cell * 3 + gap * 2
    height = pad * 2 + (cell + label_h) * 2 + gap
    sheet = Image.new("RGBA", (width, height), (7, 12, 22, 255))
    d = ImageDraw.Draw(sheet)
    font = load_font(22)
    for i, ((slug, _), img) in enumerate(zip(CONCEPTS, images)):
        col, row = i % 3, i // 3
        x = pad + col * (cell + gap)
        y = pad + row * (cell + label_h + gap)
        thumb = img.resize((cell, cell), Image.LANCZOS)
        sheet.paste(thumb, (x, y))
        text = f"{i + 1} · {slug}"
        tw = d.textlength(text, font=font)
        d.text((x + (cell - tw) / 2, y + cell + 8), text, font=font, fill=WHITE)
    return sheet


def main() -> int:
    try:
        import PIL  # noqa: F401
    except ImportError:
        print("Pillow required: pip install Pillow", file=sys.stderr)
        return 1

    os.makedirs(OUT, exist_ok=True)
    images = []
    for i, (slug, fn) in enumerate(CONCEPTS, start=1):
        img = fn()
        name = f"concept-{i}-{slug}.png"
        img.save(os.path.join(OUT, name))
        images.append(img)
        print(f"wrote assets/logo-concepts/{name}")

    sheet = contact_sheet(images)
    sheet.save(os.path.join(OUT, "contact-sheet.png"))
    print("wrote assets/logo-concepts/contact-sheet.png")

    # best-effort copy for verification tooling that watches /tmp/opencode
    try:
        verify = "/tmp/opencode/kf32-verify"
        os.makedirs(verify, exist_ok=True)
        sheet.save(os.path.join(verify, "logo-contact-sheet.png"))
    except OSError:
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
