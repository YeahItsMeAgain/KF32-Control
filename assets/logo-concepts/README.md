# KF32 FPV — logo concepts

Six candidate marks for the KF32 FPV app (1:64 mini RC climbing car with FPV
camera), drawn parametrically with Pillow primitives on the brand palette
(dark navy `#0B1220`, cyan `#22D3EE`, pink `#F472B6`). None of these is wired
into the app yet — the owner picks one (or a direction) first.

Generate / regenerate everything (the 512×512 PNGs and `contact-sheet.png`):

```
python3 scripts/generate-logo-concepts.py
```

| # | Concept | Idea · palette · best used as |
|---|---------|-------------------------------|
| 1 | `front-view` | Refined current mark: front-facing cyan crawler, pink camera pod, lens straddling the pod/body seam, hubbed wheels below the body. Navy/cyan/pink. **Launcher** (direct evolution of the existing icon). |
| 2 | `top-down-climber` | Bird's-eye 4×4: cyan body, pink camera housing with lens mast at the nose, corner wheels (front pair turned), spare tyre in the rear bed, on a darker ground disc. Navy/cyan/pink. **Both** — also works as an in-app track/map marker. |
| 3 | `fpv-goggles` | FPV goggles front-on (cyan body, navy lenses with pink pupils, pink strap) with pink/cyan signal arcs overhead. Navy/cyan/pink. **Both** — the most literal "FPV" story; strong in-app splash. |
| 4 | `tire-lens` | Monogram-style mark: cyan tyre ring with embedded tread blocks and lug bolts, pink lens disc with a hexagonal aperture at the centre. Navy/cyan/pink. **Launcher** — boldest, most abstract, reads at any size. |
| 5 | `mountain-route` | Side-profile mini crawler (cyan body, pink cabin, dark wheels) tilted nose-up a cyan ridge line toward a pink snow-capped peak, pink sun. Navy slate/cyan/pink. **In-app** hero/splash art; weakest at tiny launcher sizes. |
| 6 | `signal-car` | Minimal single-weight line art: white car outline, cyan wheels and ground dashes, pink hubs/lights, Wi-Fi arcs above the roof. White/cyan/pink on navy. **Both** — most icon-like at small sizes and easiest to theme/recolour. |

Contact sheet: `contact-sheet.png` (3×2 grid, labelled).
