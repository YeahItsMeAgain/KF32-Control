#!/usr/bin/env python3
"""Generate KF32 FPV colour-scheme concepts -- MUTED revision (round 2).

Round 1 shipped four AA-verified schemes built from KF32 / KF32 MAX product
evidence. The owner's verdict was "too saturated / too bright", so this
round keeps the same four scheme identities and the same token structure
but retunes every accent toward desaturated, softer versions (and pulls the
backgrounds/panels down with them). No scheme names, evidence notes or
contrast rules changed.

Renders, per scheme, a simplified 1280x720 driving-screen mockup and a
palette swatch strip with Pillow primitives, plus a 2x2 contact sheet and a
README. Output goes only to assets/color-schemes/ -- plus one deliberate
copy of the contact sheet to the phone-viewing hosted path below (the
single allowed write outside this repo). Nothing in the app is touched.

Palettes are derived from KF32 / KF32 MAX product listings (see the
generated README for sources and what each page actually shows). Contrast
ratios are computed with WCAG relative luminance and asserted before
anything is rendered: text/muted tokens >= 4.5:1 on bg and panel,
on-video muted >= 4.5:1 on the video area, all accent tokens >= 3:1 on bg.
Accent tokens whose livery is also drawn as text on a panel chip are kept
>= 4.5:1 there as well. The README reports mean HSV saturation of the five
accent tokens before (v1) and after (this muted revision).

Run from the repo root:  python3 scripts/generate-color-schemes.py
Requires Pillow.
"""
import os
import shutil
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "assets", "color-schemes")
# Optional: set KF32_HOSTED_SHEET=/path/to/copy.png to also copy the
# contact sheet somewhere local (e.g. a static file server's root).
HOSTED_COPY = os.environ.get("KF32_HOSTED_SHEET", "")
SS = 2  # supersampling factor for mockups/strips
W, H = 1280, 720

# ---------------------------------------------------------------- schemes
# Token order is the required full set, plus two documented extras:
#   video          -- the (always dark) camera area; never themed light
#   muted_on_video -- muted text that sits on `video`. For dark schemes this
#                     equals `muted`. For the light scheme a single muted
#                     value cannot reach 4.5:1 on both a near-white panel
#                     and a near-black video area (see README), so the
#                     light scheme carries this separate token.
SCHEMES = [
    {
        "slug": "factory-yellow",
        "name": "Factory Yellow",
        "tagline": "muted mustard + clay on dust-warmed charcoal",
        "best_for_label": "outdoor driving in sun; gentle at night",
        "tokens": {
            "bg": "#1B1812",
            "panel": "#2A251C",
            "border": "#4A4232",
            "text": "#EDE6D6",
            "muted": "#B3A488",
            "steer": "#BFA24A",
            "throttle": "#C97A4C",
            "good": "#7FA88A",
            "danger": "#CB7A68",
            "warning": "#C79A5B",
            "video": "#121009",
            "muted_on_video": "#B3A488",
        },
        "roles": {
            "bg": "warm charcoal (chassis/tyre black, dust-warmed)",
            "panel": "warm charcoal panel",
            "border": "olive-bronze line",
            "text": "warm off-white",
            "muted": "warm sand grey",
            "steer": "muted mustard (accent 1)",
            "throttle": "clay / terracotta (accent 2)",
            "good": "desaturated sage, connected status",
            "danger": "dusty brick-coral, STOP",
            "warning": "muted ochre caution",
            "video": "camera area, kept near-black",
            "muted_on_video": "same as muted (dark scheme)",
        },
        "evidence": [
            "Every listing names a Yellow variant (VehicleLights “KF32 Max "
            "Yelllow / KF32 Max Black”, Banggood Black/Yellow selectors, "
            "All4RC “Black and Yellow versions”, BestBuyBoxes Black/Yellow, "
            "Walmart “Actual Color: Black / Yellow”). This revision reads "
            "that name through the photos: the “Yellow” car actually renders "
            "as tan/bronze, so steer is a muted mustard and throttle a clay "
            "terracotta rather than the round-1 caution yellow and neon "
            "orange.",
            "Warm charcoal bg/panels echo the black chassis, bumpers and "
            "tyres visible in every product photo, warmed and desaturated so "
            "it does not read as the old navy.",
            "Clay is NOT claimed as a product colour: no listing names an "
            "orange LED or body part. It is chosen as a warm, lower-chroma "
            "complement to mustard so the two sticks still separate by hue "
            "and lightness in sunlight without either one shouting.",
        ],
        "best_for": (
            "Outdoor driving in daylight, and any situation where the "
            "sticks must be found by peripheral vision. Muted mustard still "
            "has the highest luminance of the dark-scheme accents here, so "
            "the steer ring survives screen glare, while the reduced chroma "
            "keeps it from glaring back at night."
        ),
        "downsides": [
            "The whole warm family (mustard steer, clay throttle, ochre "
            "warning, brick-coral danger) is now closer in hue than in v1: "
            "steer vs throttle vs danger separation leans on lightness and "
            "on the STEER/THROTTLE labels. Drivers with red-green "
            "colour-vision deficiency should rely on those labels (the "
            "mockup labels every stick).",
            "Muted mustard is less punchy than v1’s caution yellow in hard "
            "sun; it still wins on the dark schemes but no longer dominates "
            "a light UI.",
            "Warm charcoal can look muddy on cheap/low-brightness panels "
            "that crush near-blacks.",
        ],
    },
    {
        "slug": "midnight-alloy",
        "name": "Midnight Alloy",
        "tagline": "soft graphite + pale ice steer + muted brass throttle",
        "best_for_label": "night / indoor desk driving",
        "tokens": {
            "bg": "#141518",
            "panel": "#202228",
            "border": "#34383F",
            "text": "#E8EAED",
            "muted": "#9AA1AB",
            "steer": "#B5C0CE",
            "throttle": "#B48A4C",
            "good": "#5FA88F",
            "danger": "#C57765",
            "warning": "#CDB078",
            "video": "#0D0E10",
        },
        "roles": {
            "bg": "soft neutral graphite (no navy)",
            "panel": "graphite panel",
            "border": "gunmetal line",
            "text": "platinum",
            "muted": "silver grey",
            "steer": "desaturated pale ice (accent 1)",
            "throttle": "muted brass (accent 2)",
            "good": "muted sea-green, connected status",
            "danger": "dusty red, STOP",
            "warning": "soft sand-amber",
            "video": "camera area, kept near-black",
            "muted_on_video": "same as muted (dark scheme)",
        },
        "evidence": [
            "The Black variant in the All4RC/BestBuyBoxes/KidsToyLover "
            "photos is matte black alloy/plastic with silver rim rings, "
            "dark tinted windows and a small red rear marker: graphite, "
            "platinum/silver text and muted, and the dusty red danger all "
            "come straight from that car.",
            "Pale-ice steer interprets the white headlight glow lit in the "
            "product photos (front lights on in the tan and black renders); "
            "this revision drops it from near-white blue to a soft grey-blue "
            "so it reads as alloy, not neon.",
            "Muted brass throttle is an interpretation of warm headlight "
            "glow, NOT a listed LED colour. Listings say only “front/rear "
            "LEDs + flowing bottom ambient lights” (KidsToyLover) / “front "
            "lights, rear lights, and bottom ambient lights” (Walmart). One "
            "VehicleLights night photo shows a GREEN underglow pool under "
            "the tan car; green is deliberately reserved here for the "
            "good/connected token instead of throttle, so brass carries "
            "throttle.",
            "The oversized roof camera module is matte black in every "
            "photo, which is why the video area and graphite neutrals stay "
            "neutral black rather than tinted.",
        ],
        "best_for": (
            "Night and indoor desk driving — the KF32’s marketed habitat "
            "(under-sofa FPV, desktop trails, chasing pets indoors). This is "
            "the dimmest, lowest-chroma scheme here, so it is the least "
            "likely to light up a dark room; pale ice + brass still read "
            "like the car’s own lights."
        ),
        "downsides": [
            "Pale-ice steer (#B5C0CE) is close in value to the platinum "
            "text token; separation between “steer-coloured” and plain text "
            "relies on context/labels.",
            "In bright sunlight the low-chroma ice ring over a bright video "
            "feed washes out sooner than Factory Yellow’s mustard ring — "
            "the muting costs this scheme outdoor punch.",
            "Brass throttle and sand-amber warning are close cousins; "
            "warning must never be the only signal for an alert.",
        ],
    },
    {
        "slug": "desert-racer",
        "name": "Desert Racer",
        "tagline": "brown-black + muted sand + dusty terracotta",
        "best_for_label": "warm evening / rock-climb mood; tan-car owners",
        "tokens": {
            "bg": "#1D150E",
            "panel": "#2E2315",
            "border": "#6B5233",
            "text": "#EFE3CC",
            "muted": "#C4AC84",
            "steer": "#C07B55",
            "throttle": "#C2A574",
            "good": "#97A87A",
            "danger": "#C77968",
            "warning": "#CDB891",
            "video": "#100B07",
        },
        "roles": {
            "bg": "deep brown-black",
            "panel": "muted sand-dark panel",
            "border": "sandy bronze line",
            "text": "cream",
            "muted": "pale muted sand",
            "steer": "dusty terracotta (accent 1)",
            "throttle": "muted sand-gold (accent 2)",
            "good": "muted sage, connected status",
            "danger": "dusty brick red, STOP",
            "warning": "pale sand-amber",
            "video": "camera area, kept near-black",
            "muted_on_video": "same as muted (dark scheme)",
        },
        "evidence": [
            "This is the colour the “Yellow” variant actually renders "
            "as: the All4RC yellow-variant photo and the BestBuyBoxes "
            "file literally named “…-car-yellow.jpg” show a desert-"
            "tan/bronze body with black bumpers and silver rim rings, "
            "and KidsToyLover’s alt text describes its photos as "
            "“Tan/bronze remote control off-road Jeep”. Sand panels, dusty "
            "terracotta and cream are lifted from that body; this revision "
            "keeps them dusty rather than sun-bleached-bright.",
            "VehicleLights’ gallery shows the tan car on sand (“Outdoor "
            "driving” panel), on rocks (“Steep climb”), and poses the "
            "KF32 MAX remote’s screen against a desert scene — orange "
            "sand, brown ranges, pale sky. The colour-box art shows "
            "the tan car on rocky brown/grey mountains.",
            "Dusty brick-red danger follows the glowing red rear lights in "
            "KidsToyLover’s rear-view alt text (“red taillights "
            "glowing”) and the night shot in VehicleLights’ gallery.",
        ],
        "best_for": (
            "Evening/indoor sessions for owners of the tan/bronze car, "
            "and anyone who finds yellow schemes glaring. The sand panel "
            "separates panels from the bg more than the other dark schemes, "
            "and the whole palette now sits closer to the actual body "
            "colour than round 1 did."
        ),
        "downsides": [
            "Weakest outdoor scheme: muted browns blend even more with "
            "sunlit ground/rock video feeds than the v1 version did, and "
            "the steer ring’s contrast against its own sand panel is the "
            "lowest of the dark schemes.",
            "Steer, throttle, warning and danger are all warm hues "
            "separated mostly by lightness; in a dark room at small sizes "
            "they are the easiest set here to confuse by eye.",
            "Muting the sand panel darkened it, so it no longer emits "
            "noticeably more light than Midnight Alloy at night — but the "
            "warm browns also no longer pop against the near-black video.",
        ],
    },
    {
        "slug": "pit-lane-light",
        "name": "Pit Lane Light",
        "tagline": "dusty light grey + muted brick red, dark video retained",
        "best_for_label": "direct sunlight; light-UI preference",
        "tokens": {
            "bg": "#E9E7E2",
            "panel": "#F4F2ED",
            "border": "#C7C2B8",
            "text": "#22252A",
            "muted": "#5C6068",
            "steer": "#A63D3A",
            "throttle": "#856139",
            "good": "#3B734C",
            "danger": "#8F3434",
            "warning": "#7A6234",
            "video": "#121316",
            "muted_on_video": "#B9BFC9",
        },
        "roles": {
            "bg": "warm light grey (paper/dust, not clinical white)",
            "panel": "warm off-white panel",
            "border": "warm grey line",
            "text": "near-black",
            "muted": "dark slate (on light surfaces)",
            "steer": "muted brick red (accent 1)",
            "throttle": "muted bronze (accent 2, darkened for light bg)",
            "good": "deep muted green, connected status",
            "danger": "dark muted crimson, STOP",
            "warning": "dark olive-brown",
            "video": "camera area, RETAINED near-black",
            "muted_on_video": "soft grey, only for text over video",
        },
        "evidence": [
            "Least product-derived scheme by design: it is a legibility "
            "option, not a colourway. Its one product anchor is red — "
            "the glowing red rear lights described/photo’d across "
            "listings, and the red “Magnetic camera / Simple "
            "installation” text on VehicleLights’ hero image. This "
            "revision mutes that red to a dusty brick and warms the "
            "whites to paper grey.",
            "The warm grey/off-white surfaces echo the white product-photo "
            "backgrounds (All4RC, BestBuyBoxes) and the white/pearl "
            "packaging foam listed by VehicleLights (“Pearl Foam "
            "Padding”). No listing claims a light-coloured remote or "
            "app UI; the KF32 MAX screen remote in VehicleLights’ "
            "photos is black.",
            "Throttle bronze is darkened (#856139) because a bright "
            "bronze/amber cannot reach 4.5:1 as label text on a warm "
            "off-white panel; see the printed ratios. muted_on_video "
            "exists because one muted value mathematically cannot be "
            "≥4.5:1 on both a warm off-white panel and the near-black "
            "video area.",
        ],
        "best_for": (
            "Direct sunlight outdoors, where dark UIs wash out to "
            "grey glare: near-black text on warm light grey keeps the "
            "highest printed contrast, and the off-white joystick bases "
            "pop against the retained dark video area. Also the only "
            "option for owners who simply prefer a light UI."
        ),
        "downsides": [
            "Worst scheme at night indoors: a light screen is still a "
            "flashlight in a dark room (slightly softer now that the bg is "
            "warm grey rather than near-white, but still the brightest "
            "option here).",
            "Muted brick steer and dark crimson danger are both reds — "
            "separated by lightness and by the filled STOP treatment "
            "in the mockups, but the muting narrowed that lightness gap, "
            "so the hue collision is a little worse than in v1.",
            "Light chrome around a dark video feed can make the "
            "video look smaller/dimmer by contrast (simultaneous "
            "contrast), and warm-grey panels show smudges in sun/gloves use.",
            "Needs the extra muted_on_video token in any real "
            "implementation; forgetting it puts dark slate text on "
            "the black video area (2.94:1 — illegible).",
        ],
    },
]

# Midnight/Factory/Desert muted_on_video is defined per-scheme above;
# fill it from muted where a scheme omits it explicitly in roles text.
for _s in SCHEMES:
    _s["tokens"].setdefault("muted_on_video", _s["tokens"]["muted"])

CORE_TOKENS = ["bg", "panel", "border", "text", "muted", "steer",
               "throttle", "good", "danger", "warning"]
ACCENTS = ["steer", "throttle", "good", "danger", "warning"]

# Round-1 (v1) accent hexes. Kept only so the README can print a verifiable
# before/after saturation comparison; nothing is rendered from these.
V1_ACCENTS = {
    "factory-yellow": {
        "steer": "#FFD400", "throttle": "#FF7A1A", "good": "#3ED598",
        "danger": "#FF5A5A", "warning": "#FFB020"},
    "midnight-alloy": {
        "steer": "#DCEBFF", "throttle": "#FFAA1D", "good": "#34D399",
        "danger": "#FF5C5C", "warning": "#FFC857"},
    "desert-racer": {
        "steer": "#FF8A3D", "throttle": "#FFC845", "good": "#A9C97E",
        "danger": "#FF5A4E", "warning": "#FFE1A1"},
    "pit-lane-light": {
        "steer": "#C81E1E", "throttle": "#B45309", "good": "#15803D",
        "danger": "#991B1B", "warning": "#854D0E"},
}


def hsv_sat(hexval):
    """HSV saturation, 0-100, for reporting chroma before/after muting."""
    import colorsys
    r, g, b = [c / 255.0 for c in hex_rgb(hexval)]
    return colorsys.rgb_to_hsv(r, g, b)[1] * 100.0


def mean_accent_sat(tokens):
    return sum(hsv_sat(tokens[a]) for a in ACCENTS) / len(ACCENTS)


# ---------------------------------------------------------------- contrast
def hex_rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def lum(hexval):
    def f(c):
        c = c / 255.0
        return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4
    r, g, b = hex_rgb(hexval)
    return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b)


def contrast(a, b):
    la, lb = lum(a), lum(b)
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


def check_scheme(s):
    t = s["tokens"]
    rows = {}
    for tok in ["text", "muted"] + ACCENTS:
        rows[tok] = (contrast(t[tok], t["bg"]), contrast(t[tok], t["panel"]))
    rows["muted_on_video"] = (contrast(t["muted_on_video"], t["video"]), None)
    return rows


def assert_scheme(s, rows):
    t = s["tokens"]
    fails = []
    for tok in ("text", "muted"):
        if rows[tok][0] < 4.5 or rows[tok][1] < 4.5:
            fails.append(f"{tok}: text token must be >=4.5:1 on bg and "
                         f"panel, got {rows[tok][0]:.2f}/{rows[tok][1]:.2f}")
    if rows["muted_on_video"][0] < 4.5:
        fails.append(f"muted_on_video vs video "
                     f"{rows['muted_on_video'][0]:.2f} < 4.5")
    for tok in ACCENTS:
        if rows[tok][0] < 3.0:
            fails.append(f"{tok}: accent must be >=3:1 on bg, "
                         f"got {rows[tok][0]:.2f}")
    # These four are also drawn as text on panel chips (STEER / THROTTLE /
    # CONNECTED / REC and LED), so hold them to body-text AA on panel too.
    for tok in ("steer", "throttle", "good", "danger"):
        if rows[tok][1] < 4.5:
            fails.append(f"{tok}: accent label must be >=4.5:1 on panel, "
                         f"got {rows[tok][1]:.2f}")
    if fails:
        raise SystemExit(f"CONTRAST FAIL [{s['slug']}]: " + "; ".join(fails))


# ---------------------------------------------------------------- drawing
def rgba(hexval):
    r, g, b = hex_rgb(hexval)
    return (r, g, b, 255)


def load_font(size, bold=True, scale=None):
    from PIL import ImageFont
    if scale is None:
        scale = SS
    names = ("DejaVuSans-Bold.ttf",) if bold else \
        ("DejaVuSans.ttf", "DejaVuSans-Bold.ttf")
    for name in names:
        try:
            return ImageFont.truetype(
                os.path.join("/usr/share/fonts/truetype/dejavu", name),
                int(size * scale))
        except OSError:
            continue
    return ImageFont.load_default()


def ink_on(hexval):
    """Black or white, whichever contrasts more against hexval."""
    return "#111111" if contrast(hexval, "#111111") >= \
        contrast(hexval, "#FFFFFF") else "#FFFFFF"


class Pen:
    """Scaled drawing helpers: all coordinates in 1280x720 logical space."""

    def __init__(self, draw):
        self.d = draw

    def rr(self, box, rad, **kw):
        s = SS
        self.d.rounded_rectangle([box[0] * s, box[1] * s, box[2] * s,
                                  box[3] * s], radius=rad * s, **kw)

    def circ(self, cx, cy, r, **kw):
        s = SS
        self.d.ellipse([(cx - r) * s, (cy - r) * s, (cx + r) * s,
                        (cy + r) * s], **kw)

    def line(self, pts, **kw):
        s = SS
        kw["width"] = max(1, int(round(kw.get("width", 1) * s)))
        self.d.line([(x * s, y * s) for x, y in pts], joint="curve", **kw)

    def txt(self, xy, s, size, fill, anchor="la", bold=True):
        self.d.text((xy[0] * SS, xy[1] * SS), s,
                    font=load_font(size, bold), fill=rgba(fill) if
                    isinstance(fill, str) else fill, anchor=anchor)

    def txt_c(self, cx, cy, s, size, fill, bold=True):
        self.txt((cx, cy), s, size, fill, anchor="mm", bold=bold)


def draw_mockup(scheme):
    from PIL import Image, ImageDraw
    t = scheme["tokens"]
    img = Image.new("RGBA", (W * SS, H * SS), rgba(t["bg"]))
    d = ImageDraw.Draw(img)
    p = Pen(d)

    # ---- top bar: logo block, title, chips, status pill
    p.rr([24, 18, 64, 58], 10, fill=rgba(t["steer"]))
    p.txt_c(44, 39, "KF", 19, ink_on(t["steer"]))
    p.txt((78, 17), "KF32 FPV", 25, t["text"])
    p.txt((79, 46), "1:64 MINI CLIMBING CAMERA CAR", 11, t["muted"])
    for label, x0 in (("DIAG", 862), ("SETUP", 946)):
        p.rr([x0, 23, x0 + 76, 53], 9, fill=rgba(t["panel"]),
             outline=rgba(t["border"]), width=2 * SS)
        p.txt_c(x0 + 38, 39, label, 13, t["text"])
    p.rr([1032, 23, 1256, 53], 15, fill=rgba(t["panel"]),
         outline=rgba(t["good"]), width=2 * SS)
    p.circ(1054, 38, 6, fill=rgba(t["good"]))
    p.txt_c(1152, 39, "CONNECTED", 14, t["good"])

    # ---- video area (always dark)
    p.rr([24, 78, 1256, 696], 16, fill=rgba(t["video"]),
         outline=rgba(t["border"]), width=2 * SS)
    chip_fill = t["panel"] if scheme["slug"] != "pit-lane-light" else "#191D23"
    p.rr([40, 94, 300, 126], 8, fill=rgba(chip_fill))
    p.txt((54, 101), "KF32 CAM · 20 FPS", 13, t["muted_on_video"])
    p.rr([1136, 94, 1240, 126], 8, fill=rgba(t["panel"]),
         outline=rgba(t["border"]), width=2 * SS)
    p.circ(1156, 110, 5, fill=rgba(t["danger"]))
    p.txt_c(1196, 111, "REC", 13, t["danger"])

    # crosshair + NO SIGNAL (top-centre, clear of the bottom dock)
    p.circ(640, 330, 34, outline=rgba(t["muted_on_video"]), width=3 * SS)
    p.line([(640, 282), (640, 298)], fill=rgba(t["muted_on_video"]),
           width=3 * SS)
    p.line([(640, 362), (640, 378)], fill=rgba(t["muted_on_video"]),
           width=3 * SS)
    p.line([(592, 330), (608, 330)], fill=rgba(t["muted_on_video"]),
           width=3 * SS)
    p.line([(672, 330), (688, 330)], fill=rgba(t["muted_on_video"]),
           width=3 * SS)
    p.txt_c(640, 176, "N O   S I G N A L", 40, t["muted_on_video"])
    p.txt_c(640, 208, "CAR AP NOT FOUND — POWER THE CAR, THEN JOIN "
                      "ITS WI-FI", 14, t["muted_on_video"])

    # ---- joysticks (steer left, throttle right) over the video
    for cx, accent, label, dx, dy in (
            (172, t["steer"], "STEER", 20, -12),
            (1108, t["throttle"], "THROTTLE", 10, -30)):
        cy = 532
        p.circ(cx, cy, 88, fill=rgba(t["panel"]),
               outline=rgba(t["border"]), width=3 * SS)
        p.line([(cx - 66, cy), (cx + 66, cy)], fill=rgba(t["muted"]),
               width=2 * SS)
        p.line([(cx, cy - 66), (cx, cy + 66)], fill=rgba(t["muted"]),
               width=2 * SS)
        p.circ(cx + dx, cy + dy, 40, fill=rgba(t["video"]),
               outline=rgba(accent), width=6 * SS)
        p.rr([cx - 78, 632, cx + 78, 664], 9, fill=rgba(t["panel"]),
             outline=rgba(accent), width=2 * SS)
        p.txt_c(cx, 649, label, 15, accent)

    # ---- centre dock: connect / stop / speed slider / toggles
    p.rr([455, 470, 825, 648], 14, fill=rgba(t["panel"]),
         outline=rgba(t["border"]), width=2 * SS)
    p.rr([471, 486, 640, 530], 10, fill=rgba(t["panel"]),
         outline=rgba(t["steer"]), width=3 * SS)
    p.txt_c(555, 509, "CONNECT", 16, t["text"])
    # STOP is filled danger (ink auto-chosen for contrast) so it never
    # collapses into the CONNECT outline in the light scheme, where
    # steer and danger are both reds.
    p.rr([656, 486, 809, 530], 10, fill=rgba(t["danger"]))
    p.txt_c(732, 509, "STOP", 16, ink_on(t["danger"]))
    p.txt((471, 546), "SPEED", 13, t["muted"])
    p.rr([540, 550, 809, 560], 5, fill=rgba(t["border"]))
    p.rr([540, 550, 700, 560], 5, fill=rgba(t["steer"]))
    p.circ(700, 555, 11, fill=rgba(t["steer"]), outline=rgba(t["panel"]),
           width=3 * SS)
    for i, (label, active, colour) in enumerate((
            ("LED", True, t["steer"]), ("FLIP", False, t["muted"]),
            ("REC", True, t["danger"]))):
        x0 = 471 + i * 116
        p.rr([x0, 584, x0 + 104, 628], 10, fill=rgba(t["panel"]),
             outline=rgba(colour if active else t["border"]),
             width=(3 if active else 2) * SS)
        p.txt_c(x0 + 52, 607, label, 15, colour)

    return img.resize((W, H), Image.LANCZOS)


def draw_swatches(scheme):
    from PIL import Image, ImageDraw
    t = scheme["tokens"]
    sw, sh = 1280, 150
    img = Image.new("RGBA", (sw * SS, sh * SS), rgba(t["bg"]))
    d = ImageDraw.Draw(img)
    p = Pen(d)
    bw, gap, x0, y0, bh = 118, 7, 16, 18, 114
    for i, tok in enumerate(CORE_TOKENS):
        x = x0 + i * (bw + gap)
        p.rr([x, y0, x + bw, y0 + bh], 8, fill=rgba(t[tok]),
             outline=rgba(t["border"]), width=2 * SS)
        ink = ink_on(t[tok])
        p.txt_c(x + bw / 2, y0 + 44, tok.upper(), 13, ink)
        p.txt_c(x + bw / 2, y0 + 72, t[tok].upper(), 12, ink)
    return img.resize((sw, sh), Image.LANCZOS)


def draw_contact_sheet(schemes, mockups, strips):
    from PIL import Image, ImageDraw
    cell_w = 880
    cell_img_h = cell_w * H // W                     # 495
    strip_h = cell_w * strips[0].height // strips[0].width
    label_h = 72
    cell_h = cell_img_h + strip_h + label_h
    pad, gap, head_h = 28, 24, 64
    width = pad * 2 + cell_w * 2 + gap
    height = head_h + pad + cell_h * 2 + gap + pad
    sheet = Image.new("RGBA", (width, height), (21, 21, 21, 255))
    d = ImageDraw.Draw(sheet)
    f_title = load_font(head_h // 2 - 4, scale=1)
    f_name = load_font(24, scale=1)
    f_sub = load_font(15, bold=False, scale=1)
    d.text((pad, head_h // 2), "KF32 FPV — colour schemes",
           font=f_title, fill=(255, 255, 255, 255), anchor="lm")
    d.text((width - pad, head_h // 2), "1280×720 driving mockup + tokens",
           font=f_sub, fill=(170, 175, 182, 255), anchor="rm")
    for i, scheme in enumerate(schemes):
        col, row = i % 2, i // 2
        x = pad + col * (cell_w + gap)
        y = head_h + pad + row * (cell_h + gap)
        sheet.paste(mockups[i].resize((cell_w, cell_img_h),
                                      Image.LANCZOS), (x, y))
        sheet.paste(strips[i].resize((cell_w, strip_h),
                                     Image.LANCZOS), (x, y + cell_img_h))
        ly = y + cell_img_h + strip_h
        d.text((x, ly + 20), f"{i + 1} · {scheme['name']}",
               font=f_name, fill=(255, 255, 255, 255), anchor="lm")
        sub = scheme["tagline"] + "  —  " + \
            scheme["best_for_label"]
        d.text((x, ly + 50), sub, font=f_sub,
               fill=(170, 175, 182, 255), anchor="lm")
    return sheet.convert("RGB")


# ---------------------------------------------------------------- README
EVIDENCE_MD = """\
# KF32 FPV colour schemes — MUTED revision (v2)

Four replacement palettes for the current theme (dark navy `#0B1220` bg,
cyan `#22D3EE` steer, pink `#F472B6` throttle), each derived from KF32 /
KF32 MAX product evidence, rendered as simplified driving-screen mockups.

**This is the muted revision.** Round 1 shipped the same four schemes at
full accent chroma; the owner’s verdict was “too saturated / too bright”.
Every accent, panel and border here has been retuned toward a softer,
dustier version while the four identities and the token structure stay the
same. The before/after hexes and mean HSV-saturation proof are in
[“Muted revision — before / after”](#muted-revision--before--after) below.

Generated by `scripts/generate-color-schemes.py` (Pillow). Nothing in the
app is changed by this round; pick a scheme and its tokens drop straight
into the existing `:root` variables in `src/styles.css`
(`--bg/--panel/--line/--text/--muted/--accent/--pink/--good/--bad` map to
`bg/panel/border/text/muted/steer/throttle/good/danger` here, plus
`warning`).

Files: `scheme-N-*.png` (1280×720 mockup), `scheme-N-*-swatches.png`
(token strip), `contact-sheet.png` (2×2 overview). The contact sheet is
also copied to the phone-viewing hosted path as
`color-schemes-muted.png`.

## Product evidence (what the pages actually show)

Researched 2026-12-10. Amazon blocked direct fetching (HTTP 503 on both
amazon.com and amazon.ca for B0FWDQJG5Q) and AliExpress’s own item page
returned only a help/footer shell with no product content, so those two
were **not** relied on; retailer mirrors below were used instead, and
VehicleLights’ gallery images are served from AliExpress’s CDN
(`ae-pic.aliexpress-media.com`) via its Shopify mirror. A Daraz listing
404’d and a Lazada listing returned empty; neither is cited for facts.

- **Body colour variants — Black and Yellow, everywhere.** VehicleLights
  (AliExpress mirror): variant picker “KF32 Max Yelllow / KF32 Max
  Black”, specs “Color Options: Black / Yellow”, “1:64 alloy video car”.
  https://vehiclelights.site/products/new-kf32-max-1-64-rc-mini-climbing-alloy-video-car-with-led-light-hd-camera-radio-remote-control-vehicle-toy-for-kids-best-gifts
  Banggood (KFPlan KF32 1/64 … 480p Top-Mounted FPV Camera): Black /
  Yellow colour selectors.
  https://banggood.com/KFPlan-KF32-1-or-64-2_4G-4WD-Alloy-Mini-Desk-RC-Car-Proportional-Control-Crawler-W-or-480p-Top-Mounted-FPV-Camera-Vehicle-Models-RTR-for-Children-Toys-p-2041968.html
  All4RC: “Black and Yellow versions share the same camera and radio
  system”, alloy body, top-mounted 480p camera.
  https://all4rc.net/products/kfplan-kf32-1-64-mini-rc-crawler-with-480p-camera
  BestBuyBoxes: Black/Yellow, “rugged alloy-body micro crawler”,
  top-mounted camera (attached).
  https://bestbuyboxes.com/products/kfplan-kf32-offroad-mini-rc-car-camera
  KidsToyLover: black/yellow selectors, “Alloy body + plastic parts”,
  magnetic camera module.
  https://www.kidstoylover.com/en-us/products/kf32-1-64-mini-climbing-camera-rc-car-fpv-video-toy-with-app
  Walmart (mirror of the same marketplace listing family as the blocked
  Amazon Moonzeamus KF32, B0FWDQJG5Q; search snippets/ubuy identify the
  Amazon listing as “(Black)” and “(Yellow)”): “Actual Color Black …
  Yellow”.
  https://walmart.com/ip/KF32-1-64-Scale-RC-Crawler-Car-FPV-Camera-4WD-Mini-Remote-Control-Road-Vehicle-Desktop-Racing-Model-Alloy-Body-Electric-Micro-RC-Truck-Adults-Hobbyis/19677822770
- **What the “Yellow” variant looks like in photos: desert tan/bronze,
  not bright yellow.** I inspected the actual photos: All4RC’s
  yellow-variant image and BestBuyBoxes’ file named
  `kf32-camera-climbing-car-yellow.jpg` both show a tan/bronze Jeep-
  style body with black bumpers/tyres and silver rim rings; KidsToyLover’s
  image alt text likewise calls its car “Tan/bronze … off-road Jeep”.
  VehicleLights’ KF32 MAX gallery shows a black car and a tan car in
  the same render style. Treat seller “Yellow” ≈ tan/bronze in pixels.
- **Black variant:** matte-black body (Jeep-style in All4RC/BestBuyBoxes
  photos, pickup-style in some VehicleLights MAX renders), black
  plastic bumpers, dark tinted windows, oversized knobbly tyres with
  **silver/grey rim rings**, tiny red rear side marker. Side decals in
  white (“WIN THE CHAMPIONSHIP”, “PENETRAT DAWI”).
- **Camera module:** oversized **matte-black rectangular box** on the
  roof in every photo, large round lens at its front (lens shows a
  green/cyan glint in the All4RC renders). KidsToyLover/VehicleLights:
  magnetic snap-on (“Quick Magnetic Camera”, “Magnetic camera — Simple
  installation”); the blue magnetic waves in VehicleLights’ inset are
  a graphic, not a product colour.
- **Alloy/metal cues:** listings claim an alloy body/chassis
  (VehicleLights, All4RC, BestBuyBoxes); photos show silver (not
  chrome) rim rings and small silver grille/hardware glints on the tan
  car. No chrome body, no metallic paint claim.
- **LEDs — exactly what is claimed:** KidsToyLover lists “Front/rear
  LEDs + flowing bottom ambient lights” and “Cool Lighting Effects …
  day or night”. Walmart lists “front lights, rear lights, and bottom
  ambient lights”. Photos show **white headlights lit** (front of both
  colourways) and **glowing red rear lights** (KidsToyLover rear-view
  alt text: “red taillights glowing”; VehicleLights night shot shows
  red tail lights). That same VehicleLights night shot shows a **green
  pool of underglow** beneath the tan car. **No listing names a fixed
  underglow hue or RGB modes in text** — “flowing” is the only mode
  word used. Palettes below therefore treat white (headlights) and red
  (tail lights) as evidence-backed, green underglow as photo-backed,
  and amber/yellow/orange accents as interpretations or legibility
  choices, labelled as such per scheme.
- **Packaging/scene art:** VehicleLights’ “Color Box” image shows box
  art of the tan car on rocky brown/grey mountains under blue sky,
  “OFFROAD KF32 … 1:64 … 2.4GHz”, contents: car, remote, battery, USB
  cable, manual, screen screwdriver. Its hero image shows the black
  car beside the KF32 MAX screen-remote (matte black body, central
  screen displaying a desert scene: orange sand, brown ranges, pale
  blue sky) with a red “Magnetic camera” caption. Gallery scene panels
  (“Scene Construction / Desktop stress relief / Outdoor driving /
  Steep climb / Static Model”) show sand, rock and wood-desk contexts.
- **Listing disagreements (do not over-trust any one page):** titles
  say 2WD/RWD (Banggood, VehicleLights) vs 4WD (KidsToyLover,
  Walmart); camera is “480p” (Banggood/All4RC/BestBuyBoxes) vs “HD /
  1280×720” elsewhere; “KF32 MAX” gallery shows a screen remote while
  KFPlan listings show a plain 2.4 GHz stick transmitter. Colour and
  material claims (Black/Yellow, alloy, black camera box, front/rear/
  bottom lights) are consistent across all of them; drive/camera specs
  are not, so nothing below depends on those.

## Contrast method

WCAG relative luminance, computed in the generator and **asserted**
before rendering: `text` and `muted` ≥ 4.5:1 on both `bg` and `panel`;
`muted_on_video` ≥ 4.5:1 on `video`; every accent (`steer`, `throttle`,
`good`, `danger`, `warning`) ≥ 3:1 on `bg`. Every accent that is also
drawn as text on a panel chip (`steer`, `throttle`, `good`, `danger`) is
kept ≥ 4.5:1 against that panel as well, so muting the palettes did not
push any label below body-text AA. The mockups also use auto-chosen black
or white ink on filled buttons (e.g. STOP on solid danger) and the swatch
strips use ink chosen against each swatch. `border` is a non-text token
and is reported but not asserted.
"""

RANKING_MD = """\
## Ranking (muted v2)

**Outdoor driving visibility (sunlight, glanceable sticks):**
1. Pit Lane Light — dark text on warm light grey still keeps the highest
   printed contrast in glare, and off-white joystick bases pop against the
   dark video. Its muted brick-bronze accents are less punchy than v1 but
   the surfaces still do the work.
2. Factory Yellow — muted mustard is still the highest-luminance
   dark-scheme accent, so it is the best dark option in sun; the softer
   chroma costs a little “find the stick” snap versus v1.
3. Midnight Alloy — pale ice is high-contrast in value but very low in
   chroma, so it washes out over bright video feeds sooner than mustard.
4. Desert Racer — muted browns blend most with sunlit ground/rock feeds;
   lowest accent-vs-panel ratios of the dark schemes.

**Night / indoor use (the KF32’s marketed under-sofa/desk habitat):**
1. Midnight Alloy — soft graphite dims best; pale ice + muted brass echo
   the car’s own lights without blazing. Now the calmest scheme at night.
2. Desert Racer — warm, dim and dusty; easier on the eyes than v1 and
   closer to the tan car’s actual body colour.
3. Factory Yellow — no longer the glaring option it was in v1: muted
   mustard reads as an industrial marker rather than a warning light.
4. Pit Lane Light — warm grey is softer than v1’s near-white, but it is
   still a lit screen in a dark room.

**Ship first: Factory Yellow (muted).** Muting removed the main reason to
hesitate about it at night, while it remains the best dark scheme outdoors
and keeps the cleanest break from the hated navy/cyan/pink. It is still
anchored in the named Yellow product variant (which actually renders as
tan/bronze — hence mustard/clay rather than caution yellow/neon orange).
Midnight Alloy remains the safer pick if night/indoor sessions dominate —
compare cells 1 and 2 in daylight and in a dark room.
"""


def muted_section(schemes):
    """Before/after accent table, computed from V1_ACCENTS + live tokens."""
    out = [
        "## Muted revision — before / after\n",
        "The v1 accents (round 1) and the muted v2 accents, with HSV "
        "saturation of each accent token. Saturation is a direct measure "
        "of “neon-ness”: lower is more muted. Hue is kept close by design "
        "so each scheme keeps its identity; the chroma drop is the change "
        "the owner asked for.\n",
        "| Scheme | steer | throttle | good | danger | warning | "
        "mean sat v1 → v2 |",
        "|---|---|---|---|---|---|---|",
    ]
    v1_all, v2_all = [], []
    for s in schemes:
        t = s["tokens"]
        v1 = V1_ACCENTS[s["slug"]]
        cells = []
        for a in ACCENTS:
            cells.append(f"`{v1[a]}` ({hsv_sat(v1[a]):.0f}%) → "
                         f"`{t[a]}` ({hsv_sat(t[a]):.0f}%)")
        m1, m2 = mean_accent_sat(v1), mean_accent_sat(t)
        v1_all.append(m1)
        v2_all.append(m2)
        cells.append(f"{m1:.1f} → {m2:.1f} (−{m1 - m2:.1f})")
        out.append(f"| {s['name']} | " + " | ".join(cells) + " |")
    m1 = sum(v1_all) / len(v1_all)
    m2 = sum(v2_all) / len(v2_all)
    rel = (m1 - m2) / m1 * 100.0
    out.append("")
    out.append(f"**Across all four schemes the mean accent saturation fell "
               f"{m1:.1f}% → {m2:.1f}%** ({rel:.0f}% relative drop). "
               f"Backgrounds and panels were pulled down with the accents "
               f"(e.g. Factory Yellow bg `#16130B` → `#1B1812`, panel "
               f"`#262113` → `#2A251C`) so the softer accents still sit on "
               f"a calm surface rather than a hard black. Pit Lane Light "
               f"keeps the highest chroma of the four because dark accents "
               f"on a light surface need it to reach contrast; its own mean "
               f"still drops by ~29 points.\n")
    return "\n".join(out)


def readme(schemes, all_rows):
    out = [EVIDENCE_MD]
    for i, (s, rows) in enumerate(zip(schemes, all_rows), start=1):
        t = s["tokens"]
        out.append(f"## {i}. {s['name']} — `{s['slug']}`\n")
        out.append(f"**Best for:** {s['best_for_label']}.\n")
        out.append("**Derivation from product evidence:**\n")
        for bullet in s["evidence"]:
            out.append(f"- {bullet}")
        out.append("")
        out.append("| Token | Hex | Role | vs bg | vs panel |")
        out.append("|---|---|---|---|---|")
        for tok in CORE_TOKENS + ["video", "muted_on_video"]:
            if tok in ("bg", "panel", "video"):
                out.append(f"| {tok} | {t[tok]} | {s['roles'][tok]} "
                           f"| — | — |")
            elif tok == "muted_on_video":
                out.append(f"| muted_on_video | {t['muted_on_video']} | "
                           f"{s['roles'][tok]} | — | vs video "
                           f"{rows[tok][0]:.2f} |")
            elif tok == "border":
                out.append(f"| border | {t['border']} | {s['roles'][tok]} "
                           f"| {contrast(t['border'], t['bg']):.2f} | "
                           f"{contrast(t['border'], t['panel']):.2f} |")
            else:
                out.append(f"| {tok} | {t[tok]} | {s['roles'][tok]} "
                           f"| {rows[tok][0]:.2f} | {rows[tok][1]:.2f} |")
        out.append("")
        out.append(f"**Best for:** {s['best_for']}\n")
        out.append("**Downsides:**\n")
        for d in s["downsides"]:
            out.append(f"- {d}")
        out.append("")
    out.append(muted_section(schemes))
    out.append(RANKING_MD)
    return "\n".join(out)


# ---------------------------------------------------------------- main
def main():
    try:
        import PIL  # noqa: F401
    except ImportError:
        print("Pillow required: pip install Pillow", file=sys.stderr)
        return 1

    os.makedirs(OUT, exist_ok=True)

    all_rows = []
    for i, s in enumerate(SCHEMES, start=1):
        rows = check_scheme(s)
        assert_scheme(s, rows)
        all_rows.append(rows)
        t = s["tokens"]
        print(f"[{i}] {s['name']}")
        print(f"    text/bg {rows['text'][0]:.2f}  text/panel "
              f"{rows['text'][1]:.2f}  muted/bg {rows['muted'][0]:.2f}  "
              f"muted/panel {rows['muted'][1]:.2f}  "
              f"muted_on_video/video {rows['muted_on_video'][0]:.2f}")
        print("    accents vs bg: " + "  ".join(
            f"{a} {rows[a][0]:.2f}" for a in ACCENTS))

    mockups, strips = [], []
    for i, s in enumerate(SCHEMES, start=1):
        mock = draw_mockup(s)
        strip = draw_swatches(s)
        mockups.append(mock)
        strips.append(strip)
        mname = f"scheme-{i}-{s['slug']}.png"
        sname = f"scheme-{i}-{s['slug']}-swatches.png"
        mock.save(os.path.join(OUT, mname))
        strip.save(os.path.join(OUT, sname))
        print(f"wrote assets/color-schemes/{mname} ({mock.width}x{mock.height})")
        print(f"wrote assets/color-schemes/{sname} ({strip.width}x{strip.height})")

    sheet = draw_contact_sheet(SCHEMES, mockups, strips)
    sheet_path = os.path.join(OUT, "contact-sheet.png")
    sheet.save(sheet_path)
    print(f"wrote assets/color-schemes/contact-sheet.png "
          f"({sheet.width}x{sheet.height})")

    with open(os.path.join(OUT, "README.md"), "w", encoding="utf-8") as fh:
        fh.write(readme(SCHEMES, all_rows))
    print("wrote assets/color-schemes/README.md")

    if HOSTED_COPY:
        os.makedirs(os.path.dirname(HOSTED_COPY), exist_ok=True)
        shutil.copyfile(sheet_path, HOSTED_COPY)
        print(f"copied contact sheet -> {HOSTED_COPY}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
