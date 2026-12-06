# Android engine v0.23.2

The mobile workspace moves from the desktop v0.23.0 release to v0.23.2 at
`1955e5635f37405e001a086eb00f06762d3296a7` (v0.23.1 included). Its shared PDF crates and Hayro
sources come from `storytold/craft-libs` at `9888a585552d872ec94734daf064f96a0a25c41e`, the
revision v0.23.2 pins, and every craft-libs dependency of the workspace moves to it.

## What changed upstream that reaches Android

Most of the 159 upstream commits between the two tags are desktop work (egui UI, Windows wheel
paging, print dialog layout, menus, themes) outside the Android workspace. Inside it:

- **Add Text** (`crates/edit/src/added`): Greek and Cyrillic added text is drawn with the bundled
  Inter face instead of a fallback that lacked those letters.
- **Comments** (`crates/engine/src/comments.rs`): comment timestamps keep the PDF's original dates.
- **Form artwork** (`crates/edit/src/images.rs`): Form XObjects whose `/BBox` names other corners
  are listed.
- **Printing** (`crates/print/src/spool.rs`): printer driver settings are kept for the current job.
- **Page inspection** (`crates/render/src/inspect`): annotations also carry their raw PDF `/M`
  date (`modified_pdf`) beside the formatted one, which the comment timestamp fix uses.
- **Command catalogue** (`crates/engine/src/catalog.rs`, `commands.rs`): desktop commands (F11
  full screen, rulers) and "Audit space usage" marked ready; the Android UI does not read these.
- **Renderer** (`vendor/hayro-interpret`): mapped Latin accents in unembedded Arial and Times CID
  fonts are drawn, and pattern shadings are bounded to the rendered cell.
- `vendor/craft-pdf`: test-only changes and the new craft-libs revision.

## Method

`python3 scripts/sync_upstream_engine.py --to v0.23.2`: per-file three-way merge for every file
under the selected `crates/` and `vendor/` paths, base v0.23.0 (craft-libs `0a6e42b8`), ours the
Android tree, theirs v0.23.2 (craft-libs `9888a585`). The tool first checks that the pinned base
reproduces the previous provenance lock exactly. 22 files were taken, 3 merged cleanly
(`crates/edit/src/tests.rs`, `crates/engine/src/tests.rs`, `crates/render/src/inspect/tests.rs`),
none conflicted, none were added or removed. No new Android adaptation was needed; the 137
existing ones are kept. Upstream's root `Cargo.toml` changed only in versions and revisions.

## Checks

- `scripts/verify_android_engine_source.py`: passes (1,129 exact files, 137 reviewed adaptations).
- Host (x86_64 Linux), the CI Rust test commands: 7,028 passed, 31 ignored, 2 failed;
  `pdfcraft-scan`: 522 passed. The 2 failures (`tesseract::tests::recognize_runs_the_installed_binary`,
  `automation::ocr_tools_make_a_scan_searchable`) call a locally installed `tesseract` that has no
  English data; they fail the same way on `main` without this sync, and skip where Tesseract is
  not installed, as on CI.

## Not verified

Nothing in this sync has run on a phone. Before calling it good on a device: Add Text with Greek or
Cyrillic, comment dates after save and reopen, and rendering of a few PDFs with unembedded fonts.
