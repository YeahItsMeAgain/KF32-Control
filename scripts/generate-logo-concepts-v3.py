#!/usr/bin/env python3
"""Generate KF32 FPV logo concepts, v3 round (cleaned-up hero-34 family).

Redraw of the v2 hero-34 (scripts/generate-logo-concepts-v2.py) with the
owner's eight placement defects fixed, reusing v2's helpers, derived
shades and supersample-4x-then-downscale pipeline:

1. Far-side wheels removed entirely (no clipped crescents at the body edge).
2. Rear spare tyre omitted (no partial crescent behind the C-pillar; a
   complete ring cannot sit cleanly on the occluded rear gate in this view).
3. Pod lens fully inside the pod, centred on its front segment, clear of
   the left edge; brass foot stripe runs the pod's full width beneath it.
4. Pod seated directly on a roof rail that overlaps the cabin roofline
   (no background gap anywhere in the pod/rail/roof stack).
5. Headlight + grille slots integrated into a dark inset panel on the
   front face; LED brow lies along that panel's top edge (not the hood
   edge); bull bar's right/top strokes overlap the front face and bumper
   line, and a mounting foot ties it to the body — no floating gap, and
   grille slots show through the frame opening beside the headlight.
6. Mirror overlaps the A-pillar at the windshield's lower corner, with a
   visible arm into the pillar (no longer a square mid-glass).
7. Brass sill stripe runs arch-to-arch at a constant height, its ends
   tucked under the arch strokes (drawn before wheels/arches).
8. Ground-shadow ellipse kept inside the tyre extents on both sides.

Variants: concept-1 hero-clean (faithful cleaned hero), concept-2
hero-bold (same composition, bolder for small sizes: bigger lens,
thicker bull-bar/arch strokes, fewer slots/vents/handles, chunkier
tread and spokes), concept-3 side-pure (level pure side profile, nose
left like the hero, minimal nose, profile pod seated on the roof,
no far wheel, no spare).

Palette is the exact Muted Midnight Alloy tokens; derived shades are
blends of those tokens only. Outputs (only): the three 512x512 RGBA
PNGs and contact-sheet.png (256px tiles + actual-size 48px and 30px
strips) under assets/logo-concepts-v3/.

Run from the repo root:  python3 scripts/generate-logo-concepts-v3.py
"""
import math
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "assets", "logo-concepts-v3")
SS = 4  # supersampling factor

# ---- Midnight Alloy (muted v2) — exact tokens ----
BG = (20, 21, 24, 255)        # #141518
PANEL = (32, 34, 40, 255)     # #202228
BORDER = (52, 56, 63, 255)    # #34383F
TEXT = (232, 234, 237, 255)   # #E8EAED
MUTED = (154, 161, 171, 255)  # #9AA1AB
STEER = (181, 192, 206, 255)  # #B5C0CE  pale ice / silver
THR = (180, 138, 76, 255)     # #B48A4C  muted brass (throttle)
GOOD = (95, 168, 143, 255)    # #5FA88F  muted sea-green
DANGER = (197, 119, 101, 255) # #C57765  dusty red
WARN = (205, 176, 120, 255)   # #CDB078  sand-amber


def mix(a, b, t):
    """Blend two RGBA tokens (derived shade within the same family)."""
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(3)) + (255,)


TIRE = mix(BG, PANEL, 0.75)          # tyre carcass, near-black
TIRE2 = mix(PANEL, BORDER, 0.45)     # tread blocks
GLASS = mix(BG, PANEL, 0.3)          # dark tinted windows
POD = mix(BG, PANEL, 0.65)           # matte-black camera pod
POD_TOP = mix(PANEL, BORDER, 0.5)    # pod top face
BODY = mix(PANEL, MUTED, 0.58)       # graphite alloy body paint
BODY_LT = mix(STEER, MUTED, 0.45)    # hood / highlight graphite-silver
BODY_DK = mix(PANEL, BORDER, 0.55)   # bumpers, flares, bull bar
RIM_DARK = mix(BG, PANEL, 0.45)      # deep-dish rim interior
SHADOW = (12, 13, 15, 255)
SLOT = mix(MUTED, BG, 0.45)          # grille slots readable on dark glass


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
    pts = [(cx - hw, cy - hh), (cx + hw, cy - hh), (cx + hw, cy + hh), (cx - hw, cy + hh)]
    return [rot(x, y, cx, cy, deg) for x, y in pts]


def poly(d, pts, s, **kw):
    d.polygon([(x * s, y * s) for x, y in pts], **kw)


def canvas():
    from PIL import Image
    return Image.new("RGBA", (512 * SS, 512 * SS), BG), SS


def finish(img):
    from PIL import Image
    return img.resize((512, 512), Image.LANCZOS)


# ---------- shared parts (v2 helpers, wheel gains bold options) ----------
def draw_lens(d, cx, cy, r, s, ring=BORDER):
    """Round camera lens: ring, dark glass, muted-green glint (as photographed)."""
    circ(d, cx, cy, r, s, fill=ring)
    circ(d, cx, cy, r * 0.82, s, fill=mix(PANEL, BORDER, 0.35))
    circ(d, cx, cy, r * 0.62, s, fill=GLASS)
    circ(d, cx, cy, r * 0.30, s, fill=mix(BG, GOOD, 0.22))
    circ(d, cx, cy, r * 0.13, s, fill=BG)
    circ(d, cx - r * 0.30, cy - r * 0.30, max(1.8, r * 0.09), s, fill=mix(GOOD, BG, 0.2))
    circ(d, cx - r * 0.11, cy - r * 0.11, max(1.2, r * 0.045), s, fill=TEXT)


def draw_wheel(d, cx, cy, r, s, spoke_deg=90, hub=STEER, detail=True,
               tread_n=16, spoke_w=0.20):
    """Knobbly tyre + deep-dish silver-ring rim, 3 broad spokes (photo form)."""
    n = tread_n
    for k in range(n):
        a = math.radians(k * 360.0 / n + spoke_deg * 0.5)
        tx, ty = cx + r * 0.90 * math.cos(a), cy + r * 0.90 * math.sin(a)
        poly(d, rot_rect(tx, ty, r * 0.17, r * 0.09, math.degrees(a) + 90), s,
             fill=mix(TIRE2, TIRE, 0.4) if k % 2 else mix(BORDER, BG, 0.55))
    circ(d, cx, cy, r * 0.94, s, fill=TIRE, outline=BORDER, width=w(max(2, r * 0.05), s))
    if r >= 34:
        circ(d, cx, cy, r * 0.78, s, outline=mix(BORDER, MUTED, 0.4),
             width=w(max(2, r * 0.06), s))
    # silver rim ring + dark dish
    circ(d, cx, cy, r * 0.62, s, fill=RIM_DARK, outline=STEER,
         width=w(max(3, r * 0.10), s))
    # three broad spokes
    for k in range(3):
        a = math.radians(spoke_deg + k * 120)
        line(d, [(cx, cy), (cx + r * 0.56 * math.cos(a), cy + r * 0.56 * math.sin(a))],
             s, fill=MUTED, width=w(max(3, r * spoke_w), s))
    # hub: subtle lug dots on big wheels, plain centre dot on small ones
    circ(d, cx, cy, r * 0.21, s, fill=hub, outline=BORDER, width=w(2, s))
    if detail and r >= 55:
        for k in range(5):
            a = math.radians(k * 72 + spoke_deg)
            circ(d, cx + r * 0.135 * math.cos(a), cy + r * 0.135 * math.sin(a),
                 max(1.5, r * 0.028), s, fill=mix(BG, BORDER, 0.35))
    else:
        circ(d, cx, cy, r * 0.07, s, fill=mix(STEER, BG, 0.4))


def draw_pod_clean(d, box, lens_cx, lens_cy, lens_r, s, bold=False, vents=3):
    """Roof pod seated flush (caller draws the roof rail under ``box``).

    The lens sits fully inside the pod, centred horizontally on the
    front segment (left of the vertical seam), with clear air above the
    brass foot stripe, which runs the pod's full width uninterrupted.
    """
    x0, y0, x1, y1 = box
    seam_x = lens_cx + lens_r + (10 if bold else 12)
    rr(d, box, 18, s, fill=POD, outline=BORDER, width=w(5 if bold else 4, s))
    # top highlight + front-segment seam
    line(d, [(x0 + 18, y0 + 10), (x1 - 18, y0 + 10)], s, fill=POD_TOP,
         width=w(5 if bold else 4, s))
    line(d, [(seam_x, y0 + 12), (seam_x, y1 - 12)], s, fill=BORDER, width=w(3, s))
    # horizontal moulding seam on the side segment only (clear of the lens)
    line(d, [(seam_x + 10, (y0 + y1) / 2), (x1 - 14, (y0 + y1) / 2)], s,
         fill=BORDER, width=w(3, s))
    # vent slits on the side segment
    for i in range(vents):
        vx = x1 - 20 - i * 14
        line(d, [(vx, y0 + 17), (vx, y0 + 33)], s, fill=BORDER, width=w(4, s))
    # brass foot stripe: continuous, full width, fully below the lens
    sh = 12 if bold else 10
    rr(d, [x0 + 10, y1 - 5 - sh, x1 - 10, y1 - 5], 4, s, fill=THR)
    draw_lens(d, lens_cx, lens_cy, lens_r, s,
              ring=mix(MUTED, BORDER, 0.45) if bold else BORDER)


# ---------- concepts 1-2: cleaned hero (shared composition) ----------
def draw_hero(bold=False):
    img, s = canvas()
    from PIL import ImageDraw
    d = ImageDraw.Draw(img)
    # ground shadow contained under the wheelbase (tyre extents x128..432)
    ell(d, [134, 426, 426, 452], s, fill=SHADOW)
    # side face of the body + foreshortened front face (nose left, as v2)
    poly(d, [(150, 268), (242, 262), (256, 208), (404, 208), (416, 344),
             (164, 344)], s, fill=BODY, outline=BORDER)
    poly(d, [(92, 284), (150, 268), (164, 344), (104, 358)], s,
         fill=mix(BODY, PANEL, 0.3), outline=BORDER)
    # front cluster integrated into a dark inset panel on the front face:
    # LED brow along the panel's top edge, round headlight low-left,
    # grille slots to its right (visible through the bull-bar opening)
    poly(d, [(100, 294), (144, 280), (152, 338), (110, 350)], s, fill=GLASS)
    line(d, [(104, 297), (140, 285)], s, fill=TEXT, width=w(7 if bold else 5, s))
    circ(d, 108, 322, 9, s, fill=TEXT, outline=STEER, width=w(3, s))
    circ(d, 108, 322, 3.5, s, fill=STEER)
    for gx in ((120, 130) if bold else (122, 130, 138)):
        line(d, [(gx, 302), (gx + 3, 330)], s, fill=SLOT,
             width=w(5 if bold else 4, s))
    # bumper strip along the front face's lower edge (bull bar lands on it)
    line(d, [(100, 354), (158, 345)], s, fill=BODY_DK, width=w(10, s))
    # exposed dark chassis between the wheels + brass sill stripe that
    # runs arch-to-arch (ends tucked under the arch strokes drawn later)
    rr(d, [252, 340, 324, 392], 8, s, fill=GLASS)
    if bold:
        rr(d, [248, 326, 312, 338], 4, s, fill=THR)
    else:
        rr(d, [248, 328, 312, 337], 4, s, fill=THR)
    # hood vents inside the hood paint (dropped in the bold variant)
    if not bold:
        for hx in (178, 202):
            line(d, [(hx, 276), (hx + 14, 274)], s, fill=BORDER, width=w(4, s))
    # windshield (wide 3/4 cheat, near-upright Jeep pillar) + side glass
    poly(d, [(248, 262), (258, 214), (332, 214), (332, 262)], s,
         fill=GLASS, outline=BORDER)
    rr(d, [340, 216, 374, 262], 4, s, fill=GLASS, outline=BORDER, width=w(2, s))
    rr(d, [382, 218, 404, 262], 4, s, fill=GLASS, outline=BORDER, width=w(2, s))
    # roof rail: the pod's seat, straddling the cabin roofline (208)
    rr(d, [242, 200, 414, 212], 6, s, fill=BODY_DK)
    # door seams (bottoms later covered by wheels/arches), handles (clean)
    line(d, [(336, 262), (336, 340)], s, fill=BORDER, width=w(4, s))
    line(d, [(378, 262), (378, 340)], s, fill=BORDER, width=w(4, s))
    if not bold:
        for hx in (348, 388):
            line(d, [(hx, 286), (hx + 14, 286)], s, fill=BORDER, width=w(5, s))
    # mirror attached at the A-pillar's lower corner (arm into the pillar,
    # box overlapping it) — no longer a floating square mid-glass
    line(d, [(246, 241), (266, 241)], s, fill=BODY_DK, width=w(6, s))
    rr(d, [232, 230, 262, 252], 7, s, fill=BODY_DK, outline=BORDER, width=w(3, s))
    # tiny red rear marker, fully inside the rear body edge
    rr(d, [398, 292, 410, 304], 3, s, fill=DANGER)
    # near wheels + flared arches over them (no far wheels, no spare)
    wk = dict(detail=not bold, tread_n=12 if bold else 16,
              spoke_w=0.24 if bold else 0.20)
    draw_wheel(d, 192, 372, 60, s, spoke_deg=250, **wk)
    draw_wheel(d, 368, 372, 60, s, spoke_deg=110, **wk)
    for cx in (192, 368):
        arc(d, cx, 372, 73, 180, 360, s, fill=BODY_DK, width=w(13 if bold else 11, s))
    # bull bar: right stroke overlaps the front face + bumper line, top
    # mounting foot ties it into the body/arch — attached, no floating gap
    line(d, [(148, 314), (162, 310)], s, fill=BODY_DK, width=w(9, s))
    rr(d, [56, 302, 152, 376], 14, s, outline=BODY_DK, width=w(13 if bold else 10, s))
    # roof pod seated on the rail (pod bottom 204 overlaps rail 200..212):
    # lens centred on the front segment, brass stripe continuous below it
    if bold:
        draw_pod_clean(d, [240, 98, 412, 204], 283, 145, 36, s, bold=True, vents=2)
    else:
        draw_pod_clean(d, [240, 98, 412, 204], 283, 147, 32, s, bold=False, vents=3)
    return finish(img)


# ---------- concept 3: pure side profile (level, nose left) ----------
def draw_side_pure():
    img, s = canvas()
    from PIL import ImageDraw
    d = ImageDraw.Draw(img)
    # level ground: flat hint lines either side + shadow inside the tyres
    # (tyre extents x90..422), no tilt, no rock
    line(d, [(62, 424), (100, 424)], s, fill=BORDER, width=w(4, s))
    line(d, [(414, 424), (450, 424)], s, fill=BORDER, width=w(4, s))
    ell(d, [98, 412, 414, 438], s, fill=SHADOW)
    # boxy Jeep side silhouette: flat hood, near-upright windshield, flat
    # roof, vertical rear — nose at the left like the hero variants
    poly(d, [(116, 258), (212, 250), (240, 198), (402, 198), (410, 340),
             (124, 340)], s, fill=BODY, outline=BORDER)
    # exposed dark chassis + brass sill stripe between the arches
    rr(d, [230, 338, 314, 376], 8, s, fill=GLASS)
    rr(d, [210, 328, 302, 337], 4, s, fill=THR)
    # glass band: windshield pane, front door, rear door, rear quarter
    poly(d, [(218, 252), (240, 206), (284, 206), (284, 252)], s,
         fill=GLASS, outline=BORDER)
    rr(d, [292, 208, 334, 252], 4, s, fill=GLASS, outline=BORDER, width=w(2, s))
    rr(d, [342, 208, 382, 252], 4, s, fill=GLASS, outline=BORDER, width=w(2, s))
    rr(d, [390, 210, 402, 252], 3, s, fill=GLASS, outline=BORDER, width=w(2, s))
    # roof rail under the pod, straddling the roofline (198)
    rr(d, [242, 194, 404, 206], 6, s, fill=BODY_DK)
    # door seams + handles
    line(d, [(288, 252), (288, 336)], s, fill=BORDER, width=w(4, s))
    line(d, [(338, 252), (338, 336)], s, fill=BORDER, width=w(4, s))
    for hx in (300, 350):
        line(d, [(hx, 278), (hx + 14, 278)], s, fill=BORDER, width=w(4, s))
    # mirror overlapping the A-pillar (arm into the pillar)
    line(d, [(230, 232), (248, 232)], s, fill=BODY_DK, width=w(5, s))
    rr(d, [216, 222, 244, 242], 6, s, fill=BODY_DK, outline=BORDER, width=w(3, s))
    # tiny red rear marker inside the rear edge
    rr(d, [392, 288, 403, 300], 3, s, fill=DANGER)
    # minimal nose: headlight dot + one grille slot on the front face
    # edge, small bumper hint protruding from the nose foot
    line(d, [(168, 264), (182, 262)], s, fill=BORDER, width=w(3, s))
    circ(d, 128, 284, 8, s, fill=TEXT, outline=STEER, width=w(3, s))
    circ(d, 128, 284, 3, s, fill=STEER)
    line(d, [(122, 304), (123, 320)], s, fill=SLOT, width=w(4, s))
    # two wheels, silver 3-spoke rims, flared arches (no far wheel/spare)
    draw_wheel(d, 150, 360, 56, s, spoke_deg=70)
    draw_wheel(d, 362, 360, 56, s, spoke_deg=200)
    for cx in (150, 362):
        arc(d, cx, 360, 68, 180, 360, s, fill=BODY_DK, width=w(10, s))
    # bumper hint drawn over the arch foot so it reads as one clean stub
    # protruding from the nose, not a piece clipped by the arch stroke
    rr(d, [100, 322, 134, 338], 5, s, fill=BODY_DK)
    # pod in profile: lens barrel at the front (left) end, centred on the
    # front segment, seated on the rail (pod bottom 198 overlaps 194..206)
    draw_pod_clean(d, [248, 104, 398, 198], 284, 144, 28, s, bold=False, vents=2)
    return finish(img)


CONCEPTS = [
    ("hero-clean", lambda: draw_hero(bold=False)),
    ("hero-bold", lambda: draw_hero(bold=True)),
    ("side-pure", draw_side_pure),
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
    strip48_y = pad + cell + label_h + gap
    strip30_y = strip48_y + 96
    height = strip30_y + 54 + pad
    sheet = Image.new("RGBA", (width, height), BG)
    d = ImageDraw.Draw(sheet)
    font = load_font(22)
    small_font = load_font(15)
    for i, ((slug, _), img) in enumerate(zip(CONCEPTS, images)):
        x = pad + i * (cell + gap)
        y = pad
        sheet.paste(img.resize((cell, cell), Image.LANCZOS), (x, y))
        text = f"{i + 1} · {slug}"
        tw = d.textlength(text, font=font)
        d.text((x + (cell - tw) / 2, y + cell + 8), text, font=font, fill=TEXT)
    # actual-size test strips along the bottom (48px, then 30px header size)
    for (sy, size, label) in ((strip48_y, 48, "48px (actual size)"),
                              (strip30_y, 30, "30px (header size)")):
        d.text((pad, sy + size // 2 - 10), label, font=font, fill=MUTED)
        for i, (_, img) in enumerate(zip(CONCEPTS, images)):
            x = 330 + i * (size + 26)
            sheet.paste(img.resize((size, size), Image.LANCZOS), (x, sy))
            num = str(i + 1)
            tw = d.textlength(num, font=small_font)
            d.text((x + (size - tw) / 2, sy + size + 4), num, font=small_font,
                   fill=MUTED)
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
        assert img.size == (512, 512) and img.mode == "RGBA", (slug, img.size, img.mode)
        name = f"concept-{i}-{slug}.png"
        img.save(os.path.join(OUT, name))
        images.append(img)
        print(f"wrote assets/logo-concepts-v3/{name}")

    sheet = contact_sheet(images)
    assert sheet.size[0] == 28 * 2 + 256 * 3 + 24 * 2, sheet.size
    sheet.save(os.path.join(OUT, "contact-sheet.png"))
    print(f"wrote assets/logo-concepts-v3/contact-sheet.png ({sheet.size[0]}x{sheet.size[1]})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
