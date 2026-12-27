# Bundled map glyphs

These are MapLibre glyph protobufs (SDF font ranges) for Noto Sans Regular and Noto Sans Medium, downloaded once from the Protomaps basemaps-assets repository (`https://github.com/protomaps/basemaps-assets`, folder `fonts/Noto Sans Regular` and `fonts/Noto Sans Medium`) on 2026-12-19.

Noto Sans is licensed under the SIL Open Font License, [Version 1.1](OFL.txt). The glyph PBFs are a format conversion of the font and stay under that license. The license notice must appear in the app's attribution screen before release.

Ranges bundled: `0-255` (Basic Latin and Latin-1), `256-511` (Latin Extended), `2816-3071` (includes Tamil, U+0B80 to U+0BFF) and `8192-8447` (General Punctuation). Devanagari (`U+0900-097F`, `U+A8E0-A8FF`) and Tamil (`U+0B80-0BFF`) map labels are shaped offline via HarfBuzz using the TrueType files in `app/src/main/assets/fonts/` declared under the style root `font-faces`, while CJK and Hangul (`ja`, `ko`) use MapLibre's `localIdeographFontFamily("sans-serif")` fallback to Android system fonts. Other scripts fall back to missing glyphs, which is why labels prefer `name:en`.

Folder names have no spaces (`NotoSansRegular`, `NotoSansMedium`) because MapLibre substitutes the font-stack name into `asset://glyphs/{fontstack}/{range}.pbf` and percent-decoding of `asset://` URLs is not guaranteed. These exact names are the `FONT_REGULAR` and `FONT_MEDIUM` constants in `net.techbuz.ridehud.map.RideHudMapLayers`, which `net.techbuz.ridehud.map.OfflineMapStyleBuilder` writes into each label layer's `text-font`.
