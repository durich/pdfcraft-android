# Sample documents

Real documents for trying the reader by hand, on a phone or the emulator. They are not shipped
in the APK (the app's own example is `apps/pdfcraft-android/android/app/src/main/assets/sample/sample.pdf`).

| File | What it exercises | Source |
| --- | --- | --- |
| `El-Principitocompleto.pdf` | Reading mode: an 88-page illustrated book in Spanish, with chapter numerals (II, III…) as headings, italics, drawings between paragraphs, running page numbers and paragraphs continued across pages | *El principito*, Antoine de Saint-Exupéry, Colección juvenil "Vuela el pez", Biblioteca del Congreso de la Nación (Argentina), 2016, ISBN 978-950-691-0969, distributed free by the library. SHA-256 `2d02aecf9385847f55eced03e4a4b1b06cf39ba806a2adf1c24ba636739864f7` |

To put a sample on the emulator or a phone: `adb push docs/samples/<file> /sdcard/Download/`.
