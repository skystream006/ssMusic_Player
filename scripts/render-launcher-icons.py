"""Recolor the bundled artwork and generate adaptive launcher icons. Requires Pillow."""

from pathlib import Path

from PIL import Image, ImageColor


ROOT = Path(__file__).resolve().parents[1]
RESOURCES = ROOT / "app/src/main/res/mipmap-nodpi"
THEMES = {
    "midnight": "#5f7ff0",
    "royal_purple": "#7139c6",
    "gold": "#a77a0a",
    "green": "#227452",
    "pink": "#bf3d78",
    "black": "#202124",
}


def adaptive_icon(name, dark):
    background = "#080a10" if dark else "#f6f8f6"
    output = RESOURCES.parent / "mipmap-anydpi-v26"
    output.mkdir(exist_ok=True)
    (output / f"{name}_adaptive.xml").write_text(
        f'''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background><color android:color="{background}" /></background>
    <foreground>
        <inset android:inset="16.6667%">
            <bitmap android:src="@mipmap/{name}" android:gravity="fill" />
        </inset>
    </foreground>
</adaptive-icon>
''',
        encoding="utf-8",
    )


def blend(start, end, amount):
    return tuple(round(a + (b - a) * amount) for a, b in zip(start, end))


def render(source, accent, dark):
    background = (8, 10, 16) if dark else (246, 248, 246)
    # A three-stop palette retains the original metallic relief, rim and waveform.
    middle = accent if dark else blend(background, accent, 0.65)
    highlight = blend(accent, (255, 255, 255), 0.85) if dark else blend(accent, (0, 0, 0), 0.25)
    pixels = []
    for red, green, blue, alpha in source.getdata():
        brightness = max(red, green, blue) / 255
        if brightness < 0.5:
            color = blend(background, middle, brightness * 2)
        else:
            color = blend(middle, highlight, (brightness - 0.5) * 2)
        pixels.append((*color, alpha))
    result = Image.new("RGBA", source.size)
    result.putdata(pixels)
    return result


if __name__ == "__main__":
    adaptive_icon("ic_launcher", dark=True)
    with Image.open(RESOURCES / "ic_launcher.png") as source:
        for theme, color in THEMES.items():
            for mode in ("light", "dark"):
                name = f"ic_launcher_{theme}_{mode}"
                render(source.convert("RGBA"), ImageColor.getrgb(color), mode == "dark").save(
                    RESOURCES / f"{name}.png", optimize=True
                )
                adaptive_icon(name, dark=mode == "dark")
