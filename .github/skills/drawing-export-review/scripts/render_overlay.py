"""Render replayed drawings over their exact reference.

Usage: python render_overlay.py <private dir> <out.png> <id> [<id> ...]
Reads <private dir>/overlay.json written by the replay task. Grey = exact reference (109-unit box), colours =
drawn strokes after the matcher's fit, dots = stroke starts with their drawn order. Keep output private.
"""
import json
import pathlib
import sys

from PIL import Image, ImageDraw, ImageFont

COLORS = ["#2364aa", "#f18f01", "#8e44ad", "#008c72", "#d62839", "#795548", "#009cde", "#526300", "#000000"]


def font(size):
    for name in (r"C:\Windows\Fonts\meiryo.ttc", r"C:\Windows\Fonts\msgothic.ttc"):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            pass
    return ImageFont.load_default()


def main():
    root, out, ids = pathlib.Path(sys.argv[1]), sys.argv[2], sys.argv[3:]
    repo = pathlib.Path(__file__).resolve().parents[4]
    if pathlib.Path(out).resolve().is_relative_to(repo):
        sys.exit(f"Refusing to write a private render inside this work tree: {out}")
    ov = json.loads((root / "overlay.json").read_text(encoding="utf-8"))
    ids = ids or sorted(ov)
    unknown = [i for i in ids if i not in ov]
    if unknown:
        print(f"Not in overlay.json (skipped or filtered out of the replay): {', '.join(unknown)}", file=sys.stderr)
        ids = [i for i in ids if i in ov]
    if not ids:
        sys.exit("Nothing to render")
    f, s, cols = font(13), 2.4, 4
    w, h = int(130 * s), int(130 * s) + 60
    im = Image.new("RGB", (w * cols, h * ((len(ids) + cols - 1) // cols)), "white")
    d = ImageDraw.Draw(im)
    for n, i in enumerate(ids):
        e = ov[i]
        ox, oy = (n % cols) * w + 10, (n // cols) * h + 10
        d.rectangle((ox, oy, ox + 109 * s, oy + 109 * s), outline="#ddd")
        for st in e["ref"]:
            d.line([(ox + x * s, oy + y * s) for x, y in st], fill="#bbb", width=7)
        for k, st in enumerate(e["drawn"]):
            p = [(ox + x * s, oy + y * s) for x, y in st]
            c = COLORS[k % len(COLORS)]
            if len(p) > 1:
                d.line(p, fill=c, width=3)
            d.ellipse((p[0][0] - 3, p[0][1] - 3, p[0][0] + 3, p[0][1] + 3), fill=c)
            d.text((p[0][0] - 10, p[0][1] - 16), str(k + 1), font=f, fill=c)
        d.text((ox, oy + 109 * s + 4), f"{i} [{e['target']}] {e['extra']}", font=f, fill="black")
        v = e["verdict"]
        d.text((ox, oy + 109 * s + 22), v[:52], font=f, fill="#080" if v == "CLEAN" else "#b00")
        d.text((ox, oy + 109 * s + 38), v[52:104], font=f, fill="#b00")
    im.save(out)


if __name__ == "__main__":
    main()
