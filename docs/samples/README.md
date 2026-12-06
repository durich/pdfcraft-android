# Sample documents

Real documents for trying the reader by hand, on a phone or the emulator. They are not kept in
the repository (download them; PDFs in this folder are git-ignored) and not shipped in the APK.
The app's own example is `apps/pdfcraft-android/android/app/src/main/assets/sample/sample.pdf`.

| Document | What it exercises | Download |
| --- | --- | --- |
| *El principito*, Antoine de Saint-Exupéry (Biblioteca del Congreso de la Nación, Argentina, 2016, ISBN 978-950-691-0969), 88 pages | Reading mode: an illustrated book in Spanish with chapter numerals (II, III…) as headings, an italic dedication, drawings between paragraphs, running page numbers, words hyphenated at line ends and paragraphs continued across pages | https://digitales.bcn.gob.ar/files/textos/El-Principitocompleto.pdf (SHA-256 `2d02aecf9385847f55eced03e4a4b1b06cf39ba806a2adf1c24ba636739864f7` when tested) |

To try one on the emulator or a phone:

```sh
curl -fLo docs/samples/El-Principitocompleto.pdf https://digitales.bcn.gob.ar/files/textos/El-Principitocompleto.pdf
adb push docs/samples/El-Principitocompleto.pdf /sdcard/Download/
```
