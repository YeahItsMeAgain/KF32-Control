# KF32 FPV — logo concepts v2 (Midnight Alloy, photo-faithful redraw)

Six candidate marks redrawn from the actual KF32 product photos in the
chosen **Muted Midnight Alloy** palette. Round v1
(`assets/logo-concepts/`, navy/cyan/pink generic shapes) is superseded by
these: the car, pod, wheels and lights below are drawn from what the
product photos actually show.

**Integration (owner picks, wired via `scripts/generate-icons.py`):**
#1 hero-34 is the primary brand mark (in-app header + desktop icons),
#2 front-face is the Android launcher icon, and #3 side-climb is the
no-signal/splash watermark art (`public/climb.png`). #4–#6 remain
unused alternates.

Generate / regenerate everything (the six 512×512 PNGs and
`contact-sheet.png`, which also carries an actual-size 48px test strip
along its bottom):

```
python3 scripts/generate-logo-concepts-v2.py
```

Requires Pillow. Each concept is drawn supersampled 4× in 512-space and
downscaled (same approach as `scripts/generate-logo-concepts.py`).

## Product photos used (viewed, not guessed)

Downloaded with curl and read as images on 2026-12-10 (`width=900`
Shopify CDN renditions):

- **BestBuyBoxes** gallery (4 images) —
  https://bestbuyboxes.com/products/kfplan-kf32-offroad-mini-rc-car-camera
  Files: `kfplan-kf32-mini-rc-car-front.jpg` (tan, front three-quarter),
  `kf32-camera-climbing-car-black.jpg` (black, front three-quarter),
  `kf32-camera-climbing-car-yellow.jpg` (tan, opposite three-quarter),
  `kf32-camera-climbing-car-back.jpg` (tan, rear three-quarter).
- **All4RC** gallery (4 images) —
  https://all4rc.net/products/kfplan-kf32-1-64-mini-rc-crawler-with-480p-camera
  Files: `kf32-1.jpg` … `kf32-4.jpg`. Same render pack as BestBuyBoxes
  (byte-different crops of the same four renders), used as a cross-check.
- **KidsToyLover** gallery (black + yellow) —
  https://www.kidstoylover.com/en-us/products/kf32-1-64-mini-climbing-camera-rc-car-fpv-video-toy-with-app
  Files: `kf32-camera-climbing-car-black.jpg`,
  `kf32-camera-climbing-car-yellow.jpg` — again the same renders.
- **VehicleLights KF32 MAX** gallery (first 4 of 8 images) —
  https://vehiclelights.site/products/new-kf32-max-1-64-rc-mini-climbing-alloy-video-car-with-led-light-hd-camera-radio-remote-control-vehicle-toy-for-kids-best-gifts
  Files: `S1973cee71753485ca131f259cb0a2e59Y.webp` (MAX hero beside the
  screen remote, magnetic-pod inset), `S2b3270c0ac4c4bf2acbecb68073bda7f7.webp`
  (in-home scene, small car), `Sdec9f3f3d89a45a4ac29ebaeda9b4cecr.webp`
  (tan rear view, green underglow pool), `S99a9cf9418a8465684da3f99e96604cau.webp`
  ("adapt to various scenarios" panel: desk/sand/climb/static shots).
  Note: the plain HTML page rate-limited curl (HTTP 429) on first try;
  the images above were fetched via the shop's product JSON
  (`…js` endpoint) which lists the same gallery.
- **Banggood KFPlan KF32 listing** (specs corroborated via search
  snippets; its gallery is the same render pack) —
  https://banggood.com/KFPlan-KF32-1-or-64-2_4G-4WD-Alloy-Mini-Desk-RC-Car-Proportional-Control-Crawler-W-or-480p-Top-Mounted-FPV-Camera-Vehicle-Models-RTR-for-Children-Toys-p-2041968.html
  Black/Yellow selectors, "480p Top-Mounted FPV Camera".

## Design facts extracted from the photos

- **Form: 4-door Jeep Wrangler-style SUV** in the majority of renders
  (both colourways, left-facing three-quarter): short flat hood, upright
  near-vertical windshield, flat roof, vertical tailgate with the **spare
  tyre mounted on the rear gate**, three side-glass panes per side
  (front door, rear door, small rear quarter) plus the wide windshield,
  all dark-tinted.
- **Listing disagreement — pickup vs Jeep:** the same galleries also
  contain a right-facing tan render and one rear render showing a
  **pickup bed with a roll bar** and possible bed-mounted cylinder.
  That rear render is a single reused image across all shops, while the
  Jeep form appears in the black hero, the tan front hero, and 4 of 5
  VehicleLights scenario panels. **Chosen form: the Jeep** (also the
  brief's "most commonly photographed form"). The pickup's glowing red
  rectangular+round tail lights are kept only as the tiny red rear
  marker the photos also show on the Jeep's rear quarter.
- **Front face:** 7-slot vertical grille, **round headlights** at the
  grille's outer corners lit ice-white, a black tubular **bull bar /
  winch bumper** projecting ahead of the grille, small indicators.
  There is **no separate roof light bar in the photos** — concepts 1–2
  add the brief's slim pale-ice LED strip integrated above the grille
  (round headlights stay primary) and this is an interpretation, not a
  photographed part.
- **Roof camera pod:** oversized **matte-black rectangular box**,
  roughly 65–70% of roof length and ~45% of cabin height, chamfered
  top, horizontal moulding seam, vent slits on top (clear in the
  VehicleLights MAX hero). Its **front end carries a protruding lens
  barrel with a large round lens** — dark glass, silver-grey rim ring,
  small green glint upper-left. Lens rendering varies by angle/shop
  (the right-facing tan render shows a much paler, larger lens); we use
  the dark-barrel form from the black/tan left-facing heroes. The pod's
  rear face is plain with a handle slot (pickup rear render).
- **Wheels/tyres:** very oversized chunky tyres — diameter about equal
  to the body's side depth, short wheelbase tucked under the A- and
  C-pillars, huge ground clearance with exposed dark chassis between
  the wheels. Tread is knobbly/chevron. Rims are deep-dish black with a
  **bright silver outer ring and three broad spokes** converging on a
  small hub.
- **Colours as photographed:** matte-black variant and tan/bronze
  ("Yellow") variant, black plastic bumpers/flares/bull bar, grey-tinted
  glass, white side decals ("WIN THE CHAMPIONSHIP" / "PENETRAT DAWI") —
  decals are omitted in the icons (they vanish below ~128px). One MAX
  scene photo shows a **green underglow pool**; per the brief's palette
  discipline that green survives only as the tiny lens glint (`good`),
  never as underglow/neon. Body paint here is graphite/silver from the
  palette, not the tan colourway, so the marks sit on the dark UI.

## Palette (Muted Midnight Alloy, exact tokens)

`bg #141518` · `panel #202228` · `border #34383F` · `text #E8EAED` ·
`muted #9AA1AB` · `steer #B5C0CE` (pale ice/silver) ·
`throttle #B48A4C` (muted brass) · `good #5FA88F` ·
`danger #C57765` (dusty red) · `warning #CDB078`.

Shading uses blends of these tokens only (tyre near-black, glass,
graphite body, pod top face). Roles: body = graphite blends of
panel/muted/steer; pod = matte near-black (bg/panel family) with border
outline; silver rim rings + lit lights = steer/text; brass = the single
accent (pod foot stripe, lens ring in concept 4, hubs, sill stripe,
tow ring); danger red only as the tiny rear marker/taillight dots;
good green only as lens glints. No cyan, no pink, no neon.

## Concepts

| # | File | Faithfulness · palette · small-size behaviour |
|---|------|------------------------------------------------|
| 1 | `concept-1-hero-34.png` | Three-quarter front-side hero in the photos' hero pose (front-left): boxy Jeep side, foreshortened front face with bull bar, 7-slot grille hint and lit round headlight, ice LED strip along the front face, oversized pod with big front lens and brass foot stripe, chunky treaded wheels with silver rings/3 spokes, brass sill stripe, red rear marker, spare-tyre crescent at the tailgate. Most faithful single image. At 48px the silhouette + pod read, but the nose/far-wheel area is busy and the lens shrinks to a dot. |
| 2 | `concept-2-front-face.png` | Straight front: slotted grille, round ice-white headlights, segmented LED light bar above the grille, tubular bull bar with brass tow ring, silver skid plate, wide corner tyres, mirrors, and the pod head-on centred on the roof with a large lens (silver ring, green glint) and brass foot stripe. Very faithful to the front photos. At 48px still unmistakably "car face + camera" — headlights and lens survive. |
| 3 | `concept-3-side-climb.png` | Pure side profile (4 glass panes, flat hood, vertical rear, red rear marker, lit nose headlight) tilted 17° nose-up on a rock ledge that is tangent to both tyres. Pod in profile with lens barrel at its front end and brass foot stripe. Palette mostly graphite/steer with brass + one red marker. At 48px the diagonal car-on-slope reads, but it needs its rock context — weakest launcher, best as splash/scene art. |
| 4 | `concept-4-top-down-pod.png` | Top-down: grey body rectangle (hood, headlight dots, bull-bar arc, grille slots at the nose), dark corner wheels peeking out, and the pod dominating the roof — brass-ringed lens at its front end, vent slits aft, brass side stripes — plus rear spare seen from above and red marker dots. Faithful to the pod's plan footprint. At 48px the brass lens ring in a dark disc reads well, but the narrow body makes it the least "car-like" tiny. Also a natural in-app track/map marker. |
| 5 | `concept-5-wheel-badge.png` | Badge close-up of one photo wheel: knobbly tread blocks proud of the carcass, silver rim ring, dark dish, three broad spokes, **brass hub with lug nuts and a tiny camera-lens centre** (green glint). Boldest possible at 48px — tyre ring + brass hub survive whole; the lens centre becomes a green dot. Abstract: no body/pod story beyond the hub lens. |
| 6 | `concept-6-line-crawler.png` | Minimal single-weight line icon, facing right: boxy silhouette with the pod bump breaking the roofline, brass-ringed pod lens, Wi-Fi arcs over the pod from a brass source dot, glass-band dividers, brass door handle/sill dash/headlight, tiny red rear marker, arched wheels with brass hubs, ground dashes. Lines are steer-coloured with brass accents. At 48px the silhouette and arcs still read (lines ≈1.4px) — the most icon-native of the six and the easiest to recolour/theme. |

Known deliberate shortcuts (all six): decals omitted; tread simplified
to knobs/grooves rather than the photos' chevron pattern; the 3/4 and
profile lenses cheat the barrel axis toward the viewer (as the source
renders themselves do); concept 1's windshield is a wide 3/4-cheat pane.

## Ranking

Evidence: `contact-sheet.png` (3×2 grid + actual-size 48px strip), plus a
separate 48px montage (true 48px rasters and 4× nearest-neighbour
blowups) rendered and inspected during this round, and a side-by-side
composite of the BestBuyBoxes black/tan photos against the contact
sheet (car/pod/wheel proportions checked concept-by-concept; floating
wheels, buried headlights and an off-tangent ledge found in round 1
were fixed and re-rendered).

**(a) Launcher icon — 48px test:**
1. **5 · wheel-badge** — one bold shape; tyre ring, silver rim and brass
   hub read whole at 48px with nothing to muddy.
2. **2 · front-face** — headlights + grille + centred pod lens stay
   legible; the most "car" you get at 48px without side-profile clutter.
3. **6 · line-crawler** — silhouette + Wi-Fi arcs survive; thin lines
   are the risk on low-quality launchers.
4. **1 · hero-34** — silhouette and pod read, but bull bar/far wheel and
   small lens get busy at 48px.
5. **4 · top-down-pod** — brass lens ring pops in a dark disc, but the
   car itself is a narrow strip and corner wheels become ticks.
6. **3 · side-climb** — needs the ledge; diagonal scene shrinks to a blob.

**(b) In-app header mark (larger, on dark UI):**
1. **1 · hero-34** — the complete, faithful car+pod identity; best
   splash/header presence.
2. **2 · front-face** — bold, symmetric, easy to centre in a header;
   pod lens doubles as an "eye"/camera glyph.
3. **6 · line-crawler** — cleanest small header glyph; Wi-Fi arcs say
   "FPV/link" and steer lines match the UI accent.
4. **5 · wheel-badge** — strong avatar-style mark, but abstract.
5. **3 · side-climb** — dynamic splash/empty-state art rather than a header.
6. **4 · top-down-pod** — best reserved as an in-app position/track
   marker (it literally looks like one), weakest as a brand header.

Files: `concept-1-hero-34.png` … `concept-6-line-crawler.png`
(512×512 RGBA each) and `contact-sheet.png` (872×786, 3×2 grid labelled
plus the 48px strip). Generator:
`scripts/generate-logo-concepts-v2.py` (repo-root:
`python3 scripts/generate-logo-concepts-v2.py`).
