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


def caption_lines(text, face, width, max_lines=None):
    lines, line = [], ""
    for char in " ".join(text.split()):
        if line and face.getlength(line + char) > width:
            lines.append(line)
            line = ""
        line += char
    if line:
        lines.append(line)
    if max_lines is not None and len(lines) > max_lines:
        lines = lines[:max_lines]
        while lines[-1] and face.getlength(lines[-1] + "...") > width:
            lines[-1] = lines[-1][:-1]
        lines[-1] += "..."
    return lines


def private_output(output):
    output = pathlib.Path(output).resolve()
    if any((parent / ".git").exists() for parent in (output, *output.parents)):
        sys.exit(f"Refusing to write a private render inside a Git work tree: {output}")
    if output.exists():
        sys.exit(f"Refusing to overwrite {output}")
    return output


def drawing_bounds(*entries):
    points = [p for e in entries for stroke in e["ref"] + e["drawn"] for p in stroke]
    return (min(0, *(p[0] for p in points)), min(0, *(p[1] for p in points)),
            max(109, *(p[0] for p in points)), max(109, *(p[1] for p in points)))


def draw_tile(label, entry, face, bounds=None):
    w, drawing_height = 312, 302
    left, top, right, bottom = bounds or drawing_bounds(entry)
    s = 262 / max(right - left, bottom - top)
    ox, oy = 20 - left * s, 20 - top * s
    extra = entry["extra"].splitlines()
    captions = caption_lines(f"{label} [{entry['target']}] {extra[0] if extra else ''}", face, w - 24)
    if entry["ref"] and (left < 0 or top < 0 or right > 109 or bottom > 109):
        captions += ["Expanded view; reference box shown"]
    verdicts = caption_lines(entry["verdict"], face, w - 24)
    tile = Image.new("RGB", (w, drawing_height + 18 * (len(captions) + len(verdicts)) + 12), "white")
    d = ImageDraw.Draw(tile)
    if entry["ref"]:
        d.rectangle((ox, oy, ox + 109 * s, oy + 109 * s), outline="#ddd")
    for st in entry["ref"]:
        d.line([(ox + x * s, oy + y * s) for x, y in st], fill="#bbb", width=7)
    for k, st in enumerate(entry["drawn"]):
        p = [(ox + x * s, oy + y * s) for x, y in st]
        c = COLORS[k % len(COLORS)]
        if len(p) > 1:
            d.line(p, fill=c, width=3)
        d.ellipse((p[0][0] - 3, p[0][1] - 3, p[0][0] + 3, p[0][1] + 3), fill=c)
        d.text((p[0][0] - 10, p[0][1] - 16), str(k + 1), font=face, fill=c)
    clean = entry.get("outcome") == "Clean" if "outcome" in entry else entry.get("componentClean", entry["verdict"] == "CLEAN")
    for n, line in enumerate(captions + verdicts):
        color = "black" if n < len(captions) else ("#080" if clean else "#b00")
        d.text((12, drawing_height + 18 * n), line, font=face, fill=color)
    return tile


def write_sheet(out, tiles, cols):
    w = tiles[0].width
    rows = [tiles[n:n + cols] for n in range(0, len(tiles), cols)]
    im = Image.new("RGB", (w * min(cols, len(tiles)), sum(max(t.height for t in row) for row in rows)), "white")
    y = 0
    for row in rows:
        for x, tile in enumerate(row):
            im.paste(tile, (x * w, y))
        y += max(t.height for t in row)
    with out.open("xb") as stream:
        im.save(stream, format="PNG")


def main():
    root, out, ids = pathlib.Path(sys.argv[1]), sys.argv[2], sys.argv[3:]
    out = private_output(out)
    ov = json.loads((root / "overlay.json").read_text(encoding="utf-8"))
    ids = ids or sorted(ov)
    unknown = [i for i in ids if i not in ov]
    if unknown:
        print(f"Not in overlay.json (skipped or filtered out of the replay): {', '.join(unknown)}", file=sys.stderr)
        ids = [i for i in ids if i in ov]
    if not ids:
        sys.exit("Nothing to render")
    face = font(13)
    write_sheet(out, [draw_tile(i, ov[i], face) for i in ids], cols=4)


if __name__ == "__main__":
    main()
