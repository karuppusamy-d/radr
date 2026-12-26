# Bundled map shaping fonts

These are Noto Sans Devanagari and Noto Sans Tamil TrueType fonts (hinted Regular and Medium weights) downloaded once from the official Noto fonts repository (`https://github.com/notofonts/notofonts.github.io`, under `fonts/NotoSansDevanagari/hinted/ttf/` and `fonts/NotoSansTamil/hinted/ttf/`) on 2026-12-26.

Both font families are licensed under the SIL Open Font License, [Version 1.1](../glyphs/OFL.txt). The shared license file includes the copyright notices for both font families.

MapLibre Native 13.8.0 loads these files through the style root `font-faces` property (`asset://fonts/<file>.ttf`) and shapes Devanagari (`U+0900-097F`, `U+A8E0-A8FF`) and Tamil (`U+0B80-0BFF`) labels with HarfBuzz so Indic vowel signs and conjuncts render cleanly offline.

Files bundled: `NotoSansDevanagari-Regular.ttf`, `NotoSansDevanagari-Medium.ttf`, `NotoSansTamil-Regular.ttf`, and `NotoSansTamil-Medium.ttf`.
