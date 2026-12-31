#!/usr/bin/env python3
"""The "Get it on" badges of the README and the install guides, in English and in Bangla: docs/badges/*.svg.

    pip install fonttools uharfbuzz
    python3 tools/readme/badges.py

Qefto's own drawing, in the app's lettering as outlines, so a badge is sharp at any size and loads nothing. GitHub's and
Obtainium's marks are Simple Icons' (CC0), Uptodown's is drawn after its media kit; the names and marks are their owners' and
only say where a badge leads. All are one size, so they stand
side by side. Add a badge only for a place that has Qefto.
"""
from pathlib import Path

import uharfbuzz as hb
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

ROOT = Path(__file__).resolve().parents[2]
FONTS = ROOT / "app/src/main/res/font"
OUT = ROOT / "docs/badges"

WIDTH, HEIGHT, ROUND = 156, 50, 11    # two and the gap between them fit beside each other on a phone 360 wide
INK, PAPER, EDGE = "#171A1E", "#FFFFFF", "#6E747C"    # the banner's ink; the edge shows it on GitHub's dark page (4.0:1) and is quiet on white
MARK, LEFT, WORDS = 26, 13, 49
SPACE = 0.24

MARKS = {
    "github": "M12 .297c-6.63 0-12 5.373-12 12 0 5.303 3.438 9.8 8.205 11.385.6.113.82-.258.82-.577 0-.285-.01-1.04-.015-2.04-3.338.724-4.042-1.61-4.042-1.61C4.422 18.07 3.633 17.7 3.633 17.7c-1.087-.744.084-.729.084-.729 1.205.084 1.838 1.236 1.838 1.236 1.07 1.835 2.809 1.305 3.495.998.108-.776.417-1.305.76-1.605-2.665-.3-5.466-1.332-5.466-5.93 0-1.31.465-2.38 1.235-3.22-.135-.303-.54-1.523.105-3.176 0 0 1.005-.322 3.3 1.23.96-.267 1.98-.399 3-.405 1.02.006 2.04.138 3 .405 2.28-1.552 3.285-1.23 3.285-1.23.645 1.653.24 2.873.12 3.176.765.84 1.23 1.91 1.23 3.22 0 4.61-2.805 5.625-5.475 5.92.42.36.81 1.096.81 2.22 0 1.606-.015 2.896-.015 3.286 0 .315.21.69.825.57C20.565 22.092 24 17.592 24 12.297c0-6.627-5.373-12-12-12",
    "obtainium": "M16.85.97c-.269.004-.77.17-2.751.899-.668.245-1.291.48-1.758.658a40 40 0 0 0-.737.292 1 1 0 0 0-.083.04.526.526 0 0 0-.218.6c.026.092.143.429.308.89a262 262 0 0 0 1.383 3.781q.081.211.104.259a.6.6 0 0 0 .168.226c.07.05.162.07.288.06.252-.02.656-.154 1.395-.415.745-.263 1.112-.394 1.31-.44a.4.4 0 0 1 .188-.018c.037.01.062.03.103.063.058.048.082.073.09.11a.6.6 0 0 1-.031.206c-.03.121-.198.582-.43 1.197a192 192 0 0 1-1.663 4.227 41 41 0 0 1-.38.897l-.028.058-.014.023-.08.09a.14.14 0 0 1-.077.041c-.063.013-.175-.012-.4-.113-.45-.202-1.349-.702-3.246-1.75-.68-.373-1.31-.727-1.782-.996a41 41 0 0 1-.74-.433l-.073-.05c-.086-.079-.117-.163-.104-.243s.074-.16.185-.224c.044-.026.217-.1.451-.193.234-.092.53-.205.835-.315s.599-.222.829-.312l.289-.117q.113-.048.153-.07a.5.5 0 0 0 .191-.172.45.45 0 0 0 .044-.278c-.023-.238-.147-.604-.385-1.247-.207-.56-.583-1.588-.836-2.283-.126-.347-.253-.69-.357-.962a11 11 0 0 0-.216-.542.65.65 0 0 0-.266-.303.5.5 0 0 0-.369-.042q-.053.013-.278.092A280 280 0 0 0 3.371 5.8q-.108.041-.176.069-.065.025-.086.036c-.206.107-.41.354-.537.644-.03.067-.191.482-.433 1.104s-.562 1.45-.902 2.333a131 131 0 0 0-.943 2.501q-.15.418-.222.648a1.3 1.3 0 0 0-.072.297c0 .157.04.279.196.416s.423.296.886.55c.407.225 2.627 1.455 4.932 2.735 8.284 4.598 10.051 5.577 10.356 5.738l.043.023v-.008c.16.082.29.138.397.143.118.005.215-.04.315-.128a.2.2 0 0 0 .036-.048q.02-.035.048-.093.057-.116.154-.345c.13-.307.32-.777.589-1.456a903 903 0 0 0 2.687-6.944c.924-2.405 1.763-4.61 2.372-6.224a272 272 0 0 0 .919-2.474q.034-.097.05-.15.01-.027.014-.044c.003-.011.006-.015.006-.028 0-.123-.061-.248-.174-.37a2 2 0 0 0-.488-.362C20.29 2.678 18.755 1.83 17.94 1.401a8 8 0 0 0-.784-.376.7.7 0 0 0-.306-.055",
    "uptodown": "M11.356 0.265A0.911 0.911 0 0 1 12.644 0.265L15.457 3.077A0.911 0.911 0 0 1 15.457 4.366L12.644 7.178A0.911 0.911 0 0 1 11.356 7.178L8.543 4.366A0.911 0.911 0 0 1 8.543 3.077ZM0.265 12.644A0.911 0.911 0 0 1 0.265 11.356L3.077 8.543A0.911 0.911 0 0 1 4.366 8.543L7.216 11.394A0.911 0.911 0 0 0 8.505 11.394L11.356 8.543A0.911 0.911 0 0 1 12.644 8.543L15.495 11.394A0.911 0.911 0 0 0 16.784 11.394L19.634 8.543A0.911 0.911 0 0 1 20.923 8.543L23.735 11.356A0.911 0.911 0 0 1 23.735 12.644L12.644 23.735A0.911 0.911 0 0 1 11.356 23.735Z",
}
# The place, its name, and the words over it in each language.
BADGES = {
    "github": ("GitHub", {"": ("Get it on", "theme_host_grotesk_500"), "-bn": ("ডাউনলোড করুন", "anek_bangla_500")}),
    "obtainium": ("Obtainium", {"": ("Get it on", "theme_host_grotesk_500"), "-bn": ("আপডেটসহ নিন", "anek_bangla_500")}),
    "uptodown": ("Uptodown", {"": ("Get it on", "theme_host_grotesk_500"), "-bn": ("ডাউনলোড করুন", "anek_bangla_500")}),
}


def outline(text, font, size, x, baseline):
    """[text] as one path, shaped as it's written (Bangla's joined letters too), and where it ends."""
    file = FONTS / f"{font}.ttf"
    shaped = hb.Buffer()
    shaped.add_str(text)
    shaped.guess_segment_properties()
    hb.shape(hb.Font(hb.Face(file.read_bytes())), shaped)
    drawn = TTFont(file)
    glyphs, order, k = drawn.getGlyphSet(), drawn.getGlyphOrder(), size / drawn["head"].unitsPerEm
    pen = SVGPathPen(glyphs, ntos=lambda v: f"{v:.2f}".rstrip("0").rstrip("."))
    for info, place in zip(shaped.glyph_infos, shaped.glyph_positions):
        if text[info.cluster] == " " and not info.codepoint:    # the app's Bangla letters have no space of their own
            x += size * SPACE
            continue
        glyphs[order[info.codepoint]].draw(TransformPen(pen, (k, 0, 0, -k, x + place.x_offset * k, baseline - place.y_offset * k)))
        x += place.x_advance * k
    return pen.getCommands(), x


def badge(place, name, words, font):
    small, end = outline(words, font, 11 if font.startswith("theme") else 12, WORDS, 18.5)
    big, wide = outline(name, "theme_host_grotesk_600", 20, WORDS - 0.8, 38)
    assert max(end, wide) <= WIDTH - LEFT, f"{place}: the words end at {max(end, wide):.0f} of {WIDTH}"
    k = MARK / 24
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{WIDTH}" height="{HEIGHT}" viewBox="0 0 {WIDTH} {HEIGHT}" role="img"><title>{words} {name}</title>'
            f'<rect x=".5" y=".5" width="{WIDTH - 1}" height="{HEIGHT - 1}" rx="{ROUND - .5}" fill="{INK}" stroke="{EDGE}"/>'
            f'<g fill="{PAPER}"><path transform="translate({LEFT} {(HEIGHT - MARK) / 2:g}) scale({k:.4f})" d="{MARKS[place]}"/><path d="{small}"/><path d="{big}"/></g></svg>\n')


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    for place, (name, languages) in BADGES.items():
        for language, (words, font) in languages.items():
            file = OUT / f"{place}{language}.svg"
            file.write_text(badge(place, name, words, font), encoding="utf-8")
            print(f"{file.relative_to(ROOT)}  {file.stat().st_size / 1024:.1f} KB")
