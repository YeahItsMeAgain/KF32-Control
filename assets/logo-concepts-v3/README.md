# KF32 FPV — logo concepts v3 (cleaned-up hero-34 family)

Redraw of the v2 hero-34 (`assets/logo-concepts-v2/concept-1-hero-34.png`,
generator `scripts/generate-logo-concepts-v2.py`) fixing the owner's eight
placement defects, reusing v2's helpers, derived shades and
supersample-4×-then-downscale pipeline. Palette is the exact Muted
Midnight Alloy tokens (`bg #141518`, `panel #202228`, `border #34383F`,
`text #E8EAED`, `muted #9AA1AB`, `steer #B5C0CE`, `throttle #B48A4C`,
`good #5FA88F`, `danger #C57765`, `warning #CDB078`); derived shades are
blends of those tokens only.

Generate / regenerate everything (three 512×512 RGBA PNGs plus
`contact-sheet.png` with 256px tiles and actual-size 48px / 30px strips):

```
python3 scripts/generate-logo-concepts-v3.py
```

Requires Pillow. A byte-identical copy of the contact sheet is published
at `wificar-dualwifi-test/hosted/logo-concepts-v3.png` in the apks repo
(refresh with `cp assets/logo-concepts-v3/contact-sheet.png <dest>`
after regenerating).

## Defect fixes vs the v2 hero (concept-1)

| # | v2 defect | v3 fix |
|---|-----------|--------|
| 1 | Far-side front wheel clipped crescent below/behind the bull bar (and a matching rear crescent) | Both far wheels removed entirely; only the two near wheels are drawn |
| 2 | Spare-tyre crescent sliced behind the rear body at mid-height | Spare omitted (a complete ring cannot sit cleanly on the occluded rear gate in this 3/4 view; no partial crescent remains) |
| 3 | Pod lens barrel overlapping the pod's left edge and the brass foot stripe | Lens fully inside the pod, centred horizontally on the front segment (left of the pod's vertical seam), clear of the left edge; brass stripe now runs the pod's full width uninterrupted beneath the lens |
| 4 | Pod floating above the roof | Pod bottom overlaps a roof rail that straddles the cabin roofline — pod/rail/roof overlap with no background gap anywhere |
| 5 | Nose-cluster collision: LED strip stickered on the hood edge, grille hidden behind a floating bull bar | Headlight + grille slots integrated into a dark inset panel on the front face; LED brow lies along that panel's top edge; bull bar's right stroke overlaps the front face/bumper line with a mounting foot into the body/arch — no floating gap; grille slots show through the frame opening beside the headlight |
| 6 | Mirror floating mid-pillars | Mirror moved to the A-pillar's lower corner: box overlaps the pillar with a visible arm into it |
| 7 | Brass sill stripe ending abruptly between the wheels | Stripe runs arch-to-arch at constant height, drawn before wheels/arches so both ends tuck under the arch strokes |
| 8 | Ground-shadow ellipse extending past the front wheel | Ellipse contained within the tyre extents on both sides, under the wheelbase |

## Variants

| # | File | Notes |
|---|------|-------|
| 1 | `concept-1-hero-clean.png` | Faithful cleaned hero-34: same front-left 3/4 pose and detail level as v2 concept-1 (3 grille slots, hood vents, door handles, pod vents, lug dots) with all eight fixes above. At 48px the silhouette, pod/lens, brass stripes and bull bar read; grille/headlight merge into the nose cluster. At 30px it becomes car+pod+two wheel rings — still identifiable, lens reduced to a dark disc with glint. |
| 2 | `concept-2-hero-bold.png` | Same cleaned composition, simplified for small sizes: bigger pod lens (r36 vs r32) with a lighter ring, thicker bull-bar frame and wheel arches, 2 grille slots, no hood vents/handles, 2 pod vents, chunkier 12-block tread and broader 3 spokes without lug dots. At 48px the lens, bull bar and brass stripe survive whole and the wheels stay clean; at 30px it is the only variant whose lens ring and nose cluster remain distinguishable. |
| 3 | `concept-3-side-pure.png` | Pure side profile facing left like the hero: level ground (flat hint lines + contained shadow, no rock, no climb tilt), minimal nose (headlight dot and one grille slot on the front edge, small bumper stub), pod in profile with the lens barrel at its front end seated on the roof rail, two wheels with silver 3-spoke rims, no far wheel, no spare. The brass sill stripe still runs arch-to-arch under the arch strokes. At 48px the profile + pod read cleanly but the lens is the smallest of the three; at 30px it is a tidy car silhouette with a pod bump — legible, least distinctive. |

## Ranking for the in-app header mark

1. **`concept-2-hero-bold`** — purpose-built for the ~30px header size:
   largest lens, thickest bull-bar/arch strokes and nothing that turns to
   mud below 48px. Recommend for the in-app header (and any ≤48px use).
2. **`concept-1-hero-clean`** — the faithful brand mark: best at
   ≥48px, splash and store-art sizes, and the direct cleaned successor
   to the current v2 hero integration. Recommend as the primary mark
   wherever the header is rendered at 48px or larger.
3. **`concept-3-side-pure`** — cleanest silhouette and the only level,
   tilt-free profile, but the profile pod lens and minimal nose carry
   the least identity at header sizes. Recommend as an alternate /
   empty-state art rather than the header.

Evidence: `contact-sheet.png` (256px tiles + actual-size 48px and 30px
strips), verified side-by-side against the v2 concept-1 (floating /
clipped / misaligned parts checked per defect above).

Files: `concept-1-hero-clean.png`, `concept-2-hero-bold.png`,
`concept-3-side-pure.png` (512×512 RGBA each) and `contact-sheet.png`
(872×524). Generator: `scripts/generate-logo-concepts-v3.py`
(repo-root: `python3 scripts/generate-logo-concepts-v3.py`).
