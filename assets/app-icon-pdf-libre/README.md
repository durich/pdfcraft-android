# PDF Libre app icon

<img src="pdf-libre-512.png" alt="PDF Libre's app icon" width="128">

An open book whose two pages lift outward like wings, with a golden bookmark ribbon, on a red field:
reading, and *libre* (free). Chosen by the owner on 2026-12-07 from candidates designed with Gemini
("Unfolding Libre Book").

| Colour | Hex | Used for |
|---|---|---|
| Red, light / dark | `#D93829` / `#9E1F16` | the field (diagonal gradient) |
| Paper | `#FFF9F2`, `#FCE5D8` | the left and right page |
| Ink | `#B91C1C` | the text lines |
| Gold | `#FDE047` → `#F59E0B` | the ribbon |

Files:
- `pdf-libre.svg`: the source, on Android's adaptive-icon canvas (`viewBox="0 0 108 108"`, artwork in the central 66 × 66).
- `pdf-libre-512.png`: the rounded tile the app shows in Home and About (copied in by the build as `drawable-nodpi/ic_launcher_tile`).
- `pdf-libre-1024.png`: the full-bleed square, for stores and documentation.

The Android launcher icon is drawn from vector layers in
`apps/pdfcraft-android/android/app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml`
(the monochrome layer is the themed icon on Android 13+). The store icon is
`fastlane/metadata/android/en-US/images/icon.png`. PdfCraft's own icon stays in `assets/app-icon/` for the desktop app.
