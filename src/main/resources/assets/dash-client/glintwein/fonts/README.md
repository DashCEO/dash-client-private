# Dash MSDF atlases

The Medium (500) and Semibold (600) atlases use [Noto Sans](https://github.com/google/fonts/blob/2984c575fdce412ee02b2baaba67672b9a9434d8/ofl/notosans/NotoSans%5Bwdth%2Cwght%5D.ttf) under the [SIL Open Font License](../../../../META-INF/licenses/NotoSans.txt). The charset covers the Latin, Greek, and Cyrillic glyphs available in Noto Sans, along with selected punctuation and symbols. The runtime uses Minecraft's existing text path for unsupported glyphs and sequences that require shaping.

To regenerate the assets with [msdf-atlas-gen v1.4](https://github.com/Chlumsky/msdf-atlas-gen/releases/tag/v1.4), place the linked variable font beside the generator as `NotoSans-variable.ttf` and run these commands in this directory with the generator and font available:

```text
msdf-atlas-gen -varfont "NotoSans-variable.ttf?Width=100&Weight=500" -charset charset.txt -type mtsdf -size 32 -pxrange 8 -outerpxpadding 2 -format png -yorigin bottom -fontname "Dash UI medium" -imageout medium.png -json medium.json
msdf-atlas-gen -varfont "NotoSans-variable.ttf?Width=100&Weight=600" -charset charset.txt -type mtsdf -size 32 -pxrange 8 -outerpxpadding 2 -format png -yorigin bottom -fontname "Dash UI semibold" -imageout semibold.png -json semibold.json
```

Glintwein reads the bottom-up atlas metadata and interprets the distance channels as linear values.
