#!/usr/bin/env python3
"""Generate KF32 FPV logo concepts, v2 round (Midnight Alloy, photo-faithful).

Redrawn from the actual KF32 product photos (see
assets/logo-concepts-v2/README.md for sources and extracted facts): a boxy
Jeep-Wrangler-style 4-door crawler on oversized knobbly tyres with silver
rim rings, a huge matte-black roof camera pod with a large round front
lens, 7-slot grille, round headlights and a black bull bar. The pickup-bed
render in the same galleries is treated as the outlier (see README).

Palette is exactly the chosen MUTED MIDNIGHT ALLOY scheme; derived shades
are blends of those tokens only. No cyan/pink/neon. Each concept is drawn
supersampled 4x in 512-space (helpers follow scripts/generate-logo-concepts.py)
then downscaled to 512x512 RGBA.

Outputs (only): assets/logo-concepts-v2/concept-N-<slug>.png and
assets/logo-concepts-v2/contact-sheet.png (which includes an actual-size
48px test strip along the bottom).

Run from the repo root:  python3 scripts/generate-logo-concepts-v2.py
"""
import math
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "assets", "logo-concepts-v2")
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


def pline(d, pts, s, **kw):
    d.line([(x * s, y * s) for x, y in pts], joint="curve", **kw)


def canvas():
    from PIL import Image
    return Image.new("RGBA", (512 * SS, 512 * SS), BG), SS


def finish(img):
    from PIL import Image
    return img.resize((512, 512), Image.LANCZOS)


# ---------- shared parts ----------
def draw_lens(d, cx, cy, r, s, ring=BORDER):
    """Round camera lens: ring, dark glass, muted-green glint (as photographed)."""
    circ(d, cx, cy, r, s, fill=ring)
    circ(d, cx, cy, r * 0.82, s, fill=mix(PANEL, BORDER, 0.35))
    circ(d, cx, cy, r * 0.62, s, fill=GLASS)
    circ(d, cx, cy, r * 0.30, s, fill=mix(BG, GOOD, 0.22))
    circ(d, cx, cy, r * 0.13, s, fill=BG)
    circ(d, cx - r * 0.30, cy - r * 0.30, max(1.8, r * 0.09), s, fill=mix(GOOD, BG, 0.2))
    circ(d, cx - r * 0.11, cy - r * 0.11, max(1.2, r * 0.045), s, fill=TEXT)


def draw_wheel(d, cx, cy, r, s, spoke_deg=90, hub=STEER, detail=True):
    """Knobbly tyre + deep-dish silver-ring rim, 3 broad spokes (photo form)."""
    # tread blocks around the carcass (chunky knobs, only slightly proud)
    n = 16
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
             s, fill=MUTED, width=w(max(3, r * 0.20), s))
    # hub: subtle lug dots on big wheels, plain centre dot on small ones
    circ(d, cx, cy, r * 0.21, s, fill=hub, outline=BORDER, width=w(2, s))
    if detail and r >= 55:
        for k in range(5):
            a = math.radians(k * 72 + spoke_deg)
            circ(d, cx + r * 0.135 * math.cos(a), cy + r * 0.135 * math.sin(a),
                 max(1.5, r * 0.028), s, fill=mix(BG, BORDER, 0.35))
    else:
        circ(d, cx, cy, r * 0.07, s, fill=mix(STEER, BG, 0.4))


def draw_side_pod(d, box, lens_cx, s, lens_r=34):
    """Matte-black roof pod seen from the side: chamfered top, seam, brass
    stripe, front lens barrel overlapping the front end (photo form)."""
    x0, y0, x1, y1 = box
    rr(d, box, 18, s, fill=POD, outline=BORDER, width=w(4, s))
    poly(d, [(x0 + 14, y0), (x1 - 22, y0), (x1, y0 + 20), (x0 + 6, y0 + 20)], s, fill=POD_TOP)
    # horizontal moulding seam + top vent slits (seen in MAX photos)
    if lens_cx > (x0 + x1) / 2:
        line(d, [(x0 + 12, (y0 + y1) / 2), (lens_cx - lens_r * 0.7, (y0 + y1) / 2)], s,
             fill=BORDER, width=w(3, s))
    else:
        line(d, [(lens_cx + lens_r * 0.7, (y0 + y1) / 2), (x1 - 12, (y0 + y1) / 2)], s,
             fill=BORDER, width=w(3, s))
    for i in range(3):
        vx = x1 - 34 - i * 16
        line(d, [(vx, y0 + 5), (vx + 8, y0 + 5)], s, fill=BORDER, width=w(3, s))
    # brass accent stripe along the pod foot, on the side away from the lens
    sh = max(5.0, (y1 - y0) * 0.10)
    if lens_cx > (x0 + x1) / 2:
        rr(d, [x0 + 10, y1 - 4 - sh, max(x0 + 24, lens_cx - lens_r * 0.8), y1 - 4], 4, s, fill=THR)
    else:
        rr(d, [min(lens_cx + lens_r * 0.55, x1 - 28), y1 - 4 - sh, x1 - 8, y1 - 4], 4, s, fill=THR)
    draw_lens(d, lens_cx, (y0 + y1) / 2, lens_r, s)


# ---------- concept 1: hero-34 ----------
def draw_hero():
    img, s = canvas()
    from PIL import ImageDraw
    d = ImageDraw.Draw(img)
    ell(d, [66, 408, 446, 452], s, fill=SHADOW)
    # far-side wheels peeking out (3/4 depth): plain tyre + rim ring, no spokes
    for (fx, fy, fr) in [(122, 382, 44), (398, 382, 43)]:
        circ(d, fx, fy, fr, s, fill=TIRE, outline=BORDER, width=w(4, s))
        circ(d, fx, fy, fr * 0.6, s, fill=RIM_DARK, outline=mix(MUTED, PANEL, 0.3), width=w(4, s))
        circ(d, fx, fy, fr * 0.18, s, fill=BODY_DK)
    # spare tyre on the rear gate, only a crescent past the body (Jeep form)
    circ(d, 400, 254, 36, s, fill=TIRE, outline=BORDER, width=w(5, s))
    circ(d, 403, 254, 19, s, fill=RIM_DARK, outline=STEER, width=w(4, s))
    # side face of the body
    poly(d, [(138, 268), (238, 260), (264, 198), (402, 198), (416, 330),
             (412, 344), (152, 344)], s, fill=BODY, outline=BORDER)
    # foreshortened front face
    poly(d, [(84, 284), (138, 268), (152, 344), (96, 358)], s,
         fill=mix(BODY, PANEL, 0.3), outline=BORDER)
    # 7-slot grille hint on the front face + lit round headlight
    poly(d, [(102, 294), (130, 288), (134, 324), (108, 330)], s, fill=GLASS)
    for i in range(4):
        gx = 110 + i * 6
        line(d, [(gx, 292 - i), (gx + 1, 326 - i)], s, fill=BORDER, width=w(3, s))
    circ(d, 96, 306, 10, s, fill=TEXT, outline=STEER, width=w(3, s))
    # pale-ice LED strip along the top of the front face (glowing bar)
    line(d, [(90, 286), (136, 272)], s, fill=TEXT, width=w(7, s))
    line(d, [(92, 290), (134, 277)], s, fill=STEER, width=w(2, s))
    # hood vents + brass sill stripe + exposed dark chassis between wheels
    for hx in (176, 196):
        line(d, [(hx, 272), (hx + 14, 270)], s, fill=BORDER, width=w(4, s))
    rr(d, [228, 336, 344, 392], 8, s, fill=GLASS)
    rr(d, [236, 324, 336, 334], 4, s, fill=THR)
    # windshield (wide 3/4 cheat) + side glass: front / rear door / quarter
    poly(d, [(250, 258), (268, 206), (330, 206), (326, 258)], s, fill=GLASS, outline=BORDER)
    poly(d, [(338, 258), (338, 210), (372, 210), (372, 258)], s, fill=GLASS, outline=BORDER)
    poly(d, [(380, 258), (380, 212), (404, 212), (404, 258)], s, fill=GLASS, outline=BORDER)
    # door seams, handles, mirror, tiny red rear marker
    line(d, [(332, 260), (332, 340)], s, fill=BORDER, width=w(4, s))
    line(d, [(376, 260), (376, 340)], s, fill=BORDER, width=w(4, s))
    for hx in (350, 388):
        line(d, [(hx, 284), (hx + 14, 284)], s, fill=BORDER, width=w(5, s))
    rr(d, [326, 238, 346, 256], 6, s, fill=BODY_DK, outline=BORDER, width=w(3, s))
    rr(d, [405, 292, 416, 306], 3, s, fill=DANGER)
    # near wheels + flared arches over them
    draw_wheel(d, 198, 368, 63, s, spoke_deg=250)
    draw_wheel(d, 366, 368, 63, s, spoke_deg=110)
    for cx in (198, 366):
        arc(d, cx, 368, 74, 180, 360, s, fill=BODY_DK, width=w(11, s))
    # side step between the wheels
    rr(d, [252, 346, 322, 358], 5, s, fill=BODY_DK)
    # black bull bar squarely in front of the grille
    rr(d, [62, 300, 148, 366], 14, s, outline=BODY_DK, width=w(11, s))
    line(d, [(104, 306), (104, 362)], s, fill=BODY_DK, width=w(8, s))
    # roof pod: oversized matte-black box, big front lens, brass stripe
    draw_side_pod(d, [224, 100, 406, 196], 244, s, lens_r=37)
    return finish(img)


# ---------- concept 2: front-face ----------
def draw_front_face():
    img, s = canvas()
    from PIL import ImageDraw
    d = ImageDraw.Draw(img)
    ell(d, [80, 424, 432, 460], s, fill=SHADOW)
    # wide corner tyres (front view: chunky uprights with tread grooves)
    for tx0 in (60, 362):
        rr(d, [tx0, 296, tx0 + 90, 438], 30, s, fill=mix(BORDER, PANEL, 0.45),
           outline=mix(BORDER, MUTED, 0.3), width=w(4, s))
        for gx in (tx0 + 24, tx0 + 45, tx0 + 66):
            line(d, [(gx, 322), (gx, 414)], s, fill=mix(MUTED, BG, 0.55), width=w(5, s))
    # body face
    rr(d, [86, 244, 426, 386], 26, s, fill=BODY, outline=BORDER, width=w(4, s))
    # cabin trapezoid behind the windshield (so the glass reads against a
    # body-coloured surround, not the background) + mirrors on its edges
    poly(d, [(140, 262), (168, 168), (344, 168), (372, 262)], s, fill=BODY, outline=BORDER)
    poly(d, [(162, 254), (184, 186), (328, 186), (350, 254)], s, fill=GLASS, outline=BORDER)
    line(d, [(256, 190), (256, 250)], s, fill=BORDER, width=w(4, s))
    for mx0 in (124, 356):
        rr(d, [mx0, 208, mx0 + 34, 240], 8, s, fill=BODY_DK, outline=BORDER, width=w(3, s))
    # roof pod head-on: top face receding, big lens dead centre, brass ring
    poly(d, [(186, 98), (326, 98), (346, 122), (166, 122)], s, fill=POD_TOP, outline=BORDER)
    rr(d, [166, 120, 346, 200], 22, s, fill=POD, outline=BORDER, width=w(5, s))
    rr(d, [176, 182, 336, 192], 4, s, fill=THR)
    for vx in (186, 200, 312, 326):
        line(d, [(vx, 136), (vx, 164)], s, fill=BORDER, width=w(4, s))
    draw_lens(d, 256, 152, 44, s, ring=mix(MUTED, BORDER, 0.45))
    # hood line, pale-ice LED light bar, slotted grille
    line(d, [(96, 254), (416, 254)], s, fill=BORDER, width=w(4, s))
    rr(d, [168, 262, 344, 280], 8, s, fill=TEXT, outline=STEER, width=w(3, s))
    for lx in (216, 256, 296):
        line(d, [(lx, 264), (lx, 278)], s, fill=BODY, width=w(4, s))
    rr(d, [182, 288, 330, 350], 12, s, fill=BODY_DK, outline=BORDER, width=w(4, s))
    for i in range(7):
        gx = 202 + i * 18
        rr(d, [gx, 298, gx + 10, 340], 5, s, fill=GLASS)
    # round headlights, lit ice-white, flanking the grille
    for cx in (130, 382):
        circ(d, cx, 306, 28, s, fill=STEER)
        circ(d, cx, 306, 21, s, fill=TEXT)
        circ(d, cx, 306, 8, s, fill=STEER)
        circ(d, cx - 7, 297, 4, s, fill=TEXT)
    rr(d, [96, 336, 122, 352], 5, s, fill=WARN)
    rr(d, [390, 336, 416, 352], 5, s, fill=WARN)
    # silver skid plate between the tyres, bolts + slot
    poly(d, [(208, 394), (304, 394), (322, 420), (190, 420)], s,
         fill=mix(MUTED, PANEL, 0.35), outline=BORDER)
    for bx in (224, 288):
        circ(d, bx, 406, 4, s, fill=BG)
    line(d, [(232, 414), (280, 414)], s, fill=mix(MUTED, BG, 0.5), width=w(5, s))
    # tubular bull bar over the lower grille/skid area
    rr(d, [148, 332, 364, 396], 20, s, outline=BODY_DK, width=w(12, s))
    for bx in (204, 308):
        line(d, [(bx, 340), (bx, 390)], s, fill=BODY_DK, width=w(10, s))
    circ(d, 256, 392, 10, s, outline=THR, width=w(5, s))
    return finish(img)


# ---------- concept 3: side-climb ----------
def draw_side_climb():
    from PIL import Image, ImageDraw
    img, s = canvas()
    d = ImageDraw.Draw(img)
    # rock ledge rising to the right at the car's 17-degree climb angle,
    # tangent to both tyres (wheel centres land at ~(149,400) and ~(404,322)
    # once the tile below is rotated/scaled, radius ~76)
    ridge = [(-10, 529), (524, 371)]
    poly(d, ridge + [(524, 524), (-10, 524)], s, fill=PANEL)
    pline(d, ridge, s, fill=STEER, width=w(6, s))
    poly(d, [(290, 478), (420, 436), (452, 524), (316, 524)], s, fill=mix(PANEL, BG, 0.5))
    poly(d, [(120, 524), (205, 492), (268, 524)], s, fill=mix(PANEL, BG, 0.45))
    for (rx, ry, rr_) in [(250, 492, 8), (390, 474, 6), (470, 430, 7)]:
        circ(d, rx, ry, rr_, s, fill=BORDER)
    # side-profile car drawn on a tile (facing right), then tilted nose-up
    tw, th, ts = 348, 238, 2.0
    tile = Image.new("RGBA", (int(tw * ts), int(th * ts)), (0, 0, 0, 0))
    td = ImageDraw.Draw(tile)
    # exposed chassis + brass sill stripe between the wheels
    rr(td, [70, 158, 282, 182], 8, ts, fill=GLASS)
    rr(td, [118, 150, 238, 160], 4, ts, fill=THR)
    # body: flat hood, upright windshield, vertical rear (Jeep proportions)
    poly(td, [(296, 128), (238, 118), (214, 76), (62, 76), (40, 86), (34, 162),
              (302, 162), (304, 140)], ts, fill=BODY, outline=BORDER)
    # dark glass band: slanted windshield pane, front door, rear door
    poly(td, [(186, 82), (202, 82), (218, 118), (186, 118)], ts, fill=GLASS)
    rr(td, [146, 82, 180, 118], 5, ts, fill=GLASS)
    rr(td, [96, 82, 140, 118], 5, ts, fill=GLASS)
    rr(td, [62, 82, 90, 118], 5, ts, fill=GLASS)
    line(td, [(142, 120), (142, 160)], ts, fill=BORDER, width=w(4, ts))
    line(td, [(92, 120), (92, 160)], ts, fill=BORDER, width=w(4, ts))
    for hx in (152, 104):
        line(td, [(hx, 134), (hx + 16, 134)], ts, fill=BORDER, width=w(5, ts))
    # wheels over the body (r48 so the nose/headlight stay clear), flared arches
    draw_wheel(td, 82, 176, 48, ts, spoke_deg=70)
    draw_wheel(td, 260, 176, 48, ts, spoke_deg=200)
    for cx in (82, 260):
        arc(td, cx, 176, 57, 180, 360, ts, fill=BODY_DK, width=w(10, ts))
    # lit headlight + LED dots + grille slot at the nose, drawn over the arch
    # so they stay visible; tiny red rear marker above the rear arch
    circ(td, 292, 134, 10, ts, fill=TEXT, outline=STEER, width=w(3, ts))
    line(td, [(301, 126), (303, 152)], ts, fill=GLASS, width=w(5, ts))
    line(td, [(306, 130), (308, 156)], ts, fill=BODY_DK, width=w(7, ts))
    rr(td, [38, 115, 47, 126], 3, ts, fill=DANGER)
    # roof pod with front lens barrel (right end) + brass foot stripe
    draw_side_pod(td, [88, 14, 244, 74], 228, ts, lens_r=21)
    rotated = tile.rotate(17, resample=Image.BICUBIC, expand=True)
    tile_big = rotated.resize((int(rotated.width * 3), int(rotated.height * 3)), Image.LANCZOS)
    cx, cy = 256 * s, 278 * s
    img.alpha_composite(tile_big, (int(cx - tile_big.width // 2), int(cy - tile_big.height // 2)))
    return finish(img)


# ---------- concept 4: top-down-pod ----------
def draw_top_down():
    img, s = canvas()
    from PIL import ImageDraw
    d = ImageDraw.Draw(img)
    circ(d, 256, 256, 212, s, fill=PANEL, outline=BORDER, width=w(4, s))
    # wheels peeking out at the four corners: rounded uprights tucked
    # against the body sides, two tread grooves each
    for (cx, cy) in [(172, 142), (340, 142), (172, 374), (340, 374)]:
        ell(d, [cx - 25, cy - 48, cx + 25, cy + 48], s, fill=SHADOW,
            outline=mix(MUTED, BORDER, 0.35), width=w(5, s))
    # body, nose up
    rr(d, [182, 72, 330, 440], 42, s, fill=BODY, outline=BORDER, width=w(5, s))
    # hood, grille slots, headlight dots, bull bar arc at the nose
    rr(d, [194, 86, 318, 152], 20, s, fill=BODY_LT)
    rr(d, [214, 80, 298, 104], 8, s, fill=GLASS)
    for i in range(5):
        gx = 230 + i * 14
        line(d, [(gx, 86), (gx, 98)], s, fill=MUTED, width=w(5, s))
    for cx in (206, 306):
        circ(d, cx, 124, 13, s, fill=TEXT, outline=STEER, width=w(3, s))
    pline(d, [(192, 100), (256, 84), (320, 100)], s, fill=BODY_DK, width=w(12, s))
    # side mirrors
    for mx0 in (166, 326):
        rr(d, [mx0, 176, mx0 + 20, 198], 6, s, fill=BODY_DK, outline=BORDER, width=w(3, s))
    # windshield band ahead of the pod, then the pod itself: narrower than
    # the body, brass-ringed lens at its front (top) end, vent slits toward
    # the rear, brass side stripes
    rr(d, [200, 152, 312, 164], 6, s, fill=GLASS)
    rr(d, [196, 166, 316, 330], 24, s, fill=POD, outline=BORDER, width=w(6, s))
    line(d, [(208, 186), (208, 310)], s, fill=THR, width=w(5, s))
    line(d, [(304, 186), (304, 310)], s, fill=THR, width=w(5, s))
    for vy in (284, 298, 312):
        line(d, [(228, vy), (284, vy)], s, fill=BORDER, width=w(6, s))
    draw_lens(d, 256, 220, 43, s, ring=THR)
    # door seams behind the pod
    for dx in (224, 288):
        line(d, [(dx, 332), (dx, 414)], s, fill=BORDER, width=w(4, s))
    # rear deck: spare tyre seen from above + tiny red markers
    circ(d, 256, 392, 38, s, fill=TIRE, outline=BORDER, width=w(5, s))
    circ(d, 256, 392, 20, s, fill=RIM_DARK, outline=STEER, width=w(4, s))
    circ(d, 256, 392, 8, s, fill=THR)
    for mx0 in (196, 300):
        rr(d, [mx0, 422, mx0 + 16, 432], 4, s, fill=DANGER)
    return finish(img)


# ---------- concept 5: wheel-badge ----------
def draw_wheel_badge():
    img, s = canvas()
    from PIL import ImageDraw
    d = ImageDraw.Draw(img)
    cx = cy = 256
    # knobbly tread blocks proud of the carcass
    for k in range(16):
        a = math.radians(k * 22.5 + 11)
        tx, ty = cx + 184 * math.cos(a), cy + 184 * math.sin(a)
        poly(d, rot_rect(tx, ty, 30, 14, math.degrees(a) + 90), s,
             fill=mix(TIRE2, TIRE, 0.35) if k % 2 else mix(BORDER, PANEL, 0.35))
    circ(d, cx, cy, 184, s, fill=TIRE, outline=BORDER, width=w(6, s))
    circ(d, cx, cy, 156, s, outline=mix(MUTED, BORDER, 0.45), width=w(8, s))
    # silver rim ring + dark dish + three broad spokes
    circ(d, cx, cy, 134, s, fill=STEER)
    circ(d, cx, cy, 114, s, fill=RIM_DARK)
    for k, deg in enumerate((270, 30, 150)):
        a = math.radians(deg)
        line(d, [(cx, cy), (cx + 108 * math.cos(a), cy + 108 * math.sin(a))], s,
             fill=MUTED, width=w(52, s))
    # brass hub, lug nuts around it, tiny camera-lens centre
    circ(d, cx, cy, 54, s, fill=THR, outline=BORDER, width=w(5, s))
    for k in range(5):
        a = math.radians(k * 72 + 18)
        circ(d, cx + 36 * math.cos(a), cy + 36 * math.sin(a), 8, s, fill=BG)
    circ(d, cx, cy, 23, s, fill=GLASS, outline=BORDER, width=w(4, s))
    circ(d, cx, cy, 13, s, fill=mix(BG, GOOD, 0.22))
    circ(d, cx - 7, cy - 7, 5, s, fill=mix(GOOD, BG, 0.2))
    circ(d, cx - 3, cy - 3, 2.5, s, fill=TEXT)
    return finish(img)


# ---------- concept 6: line-crawler ----------
def draw_line_crawler():
    img, s = canvas()
    from PIL import ImageDraw
    d = ImageDraw.Draw(img)
    lw = w(15, s)
    for (x0, x1) in [(72, 150), (182, 262), (292, 372), (402, 442)]:
        line(d, [(x0, 412), (x1, 412)], s, fill=MUTED, width=w(11, s))
    # wi-fi arcs above the roof pod, brass source dot
    arc(d, 226, 118, 36, 182, 358, s, fill=STEER, width=w(11, s))
    arc(d, 226, 118, 62, 186, 354, s, fill=STEER, width=w(11, s))
    arc(d, 226, 118, 88, 192, 348, s, fill=mix(STEER, MUTED, 0.4), width=w(11, s))
    circ(d, 226, 118, 9, s, fill=THR)
    # boxy side silhouette with the roof-pod bump breaking the roof line
    pline(d, [(102, 346), (102, 198), (116, 188), (160, 190), (164, 144),
              (178, 130), (268, 130), (282, 144), (286, 190), (322, 232),
              (388, 240), (406, 258), (406, 346)], s, fill=STEER, width=lw)
    # pod lens: brass ring at the front end of the pod bump
    circ(d, 258, 160, 17, s, outline=THR, width=w(9, s))
    circ(d, 258, 160, 5, s, fill=mix(GOOD, BG, 0.35))
    # glass band divider, door handle, nose light, red rear marker
    line(d, [(128, 190), (128, 248)], s, fill=mix(STEER, MUTED, 0.3), width=w(10, s))
    line(d, [(210, 190), (210, 248)], s, fill=mix(STEER, MUTED, 0.3), width=w(10, s))
    line(d, [(124, 248), (330, 248)], s, fill=mix(STEER, MUTED, 0.3), width=w(10, s))
    line(d, [(228, 272), (256, 272)], s, fill=THR, width=w(9, s))
    circ(d, 394, 274, 9, s, fill=THR)
    rr(d, [94, 282, 108, 302], 4, s, fill=DANGER)
    # wheel arches + sill segments between the wheels
    for cx in (168, 344):
        arc(d, cx, 348, 60, 180, 360, s, fill=STEER, width=lw)
    line(d, [(100, 348), (108, 348)], s, fill=STEER, width=lw)
    line(d, [(228, 348), (284, 348)], s, fill=STEER, width=lw)
    line(d, [(404, 348), (410, 348)], s, fill=STEER, width=lw)
    line(d, [(232, 316), (280, 316)], s, fill=THR, width=w(8, s))
    # wheels: steer rings, brass hubs
    for cx in (168, 344):
        circ(d, cx, 348, 45, s, fill=BG, outline=STEER, width=w(13, s))
        circ(d, cx, 348, 13, s, fill=THR)
        circ(d, cx, 348, 5, s, fill=BG)
    return finish(img)


CONCEPTS = [
    ("hero-34", draw_hero),
    ("front-face", draw_front_face),
    ("side-climb", draw_side_climb),
    ("top-down-pod", draw_top_down),
    ("wheel-badge", draw_wheel_badge),
    ("line-crawler", draw_line_crawler),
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
    strip_h = 118
    height = pad * 2 + (cell + label_h) * 2 + gap + strip_h
    sheet = Image.new("RGBA", (width, height), BG)
    d = ImageDraw.Draw(sheet)
    font = load_font(22)
    small_font = load_font(15)
    for i, ((slug, _), img) in enumerate(zip(CONCEPTS, images)):
        col, row = i % 3, i // 3
        x = pad + col * (cell + gap)
        y = pad + row * (cell + label_h + gap)
        sheet.paste(img.resize((cell, cell), Image.LANCZOS), (x, y))
        text = f"{i + 1} · {slug}"
        tw = d.textlength(text, font=font)
        d.text((x + (cell - tw) / 2, y + cell + 8), text, font=font, fill=TEXT)
    # actual-size 48px test strip along the bottom (48px tiles, not scaled up)
    sy = height - strip_h + 14
    d.text((pad, sy), "48px test (actual size)", font=font, fill=MUTED)
    for i, ((slug, _), img) in enumerate(zip(CONCEPTS, images)):
        x = pad + i * (48 + 26) + 330
        thumb = img.resize((48, 48), Image.LANCZOS)
        sheet.paste(thumb, (x, sy + 2))
        label = str(i + 1)
        tw = d.textlength(label, font=small_font)
        d.text((x + (48 - tw) / 2, sy + 54), label, font=small_font, fill=MUTED)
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
        print(f"wrote assets/logo-concepts-v2/{name}")

    sheet = contact_sheet(images)
    assert sheet.size[0] == 28 * 2 + 256 * 3 + 24 * 2
    sheet.save(os.path.join(OUT, "contact-sheet.png"))
    print(f"wrote assets/logo-concepts-v2/contact-sheet.png ({sheet.size[0]}x{sheet.size[1]})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
