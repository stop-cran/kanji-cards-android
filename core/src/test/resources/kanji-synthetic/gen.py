"""Reproduce synthetic.json from pinned public references, never learner drawings."""
import copy
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def generate(refs):
    # Component ranges are zero-based, end-exclusive, verified against the vendored stroke types/bounds.
    recipes = [
        ("he-mouth-compressed", "何", "component", (3, 6, 1, 0.75, 0, -10)),
        ("read-right-compressed", "読", "component", (7, 14, 0.92, 0.85, 1, 1)),
        ("wear-eye-compressed", "着", "component", (7, 12, 1, 0.75, 0, 7)),
        ("write-sun-compressed", "書", "component", (6, 10, 1, 0.75, -6, 4)),
        ("weekday-right-compressed", "曜", "component", (10, 18, 1, 0.85, 0, 7)),
        ("heart-dots-jittered", "心", "dots", {0: (-0.8, 0.6), 2: (0.7, -0.6), 3: (0.8, 0.6)}),
        ("topic-dot-jittered", "題", "dots", {17: (0.8, -0.7)}),
        ("person-global-small", "人", "global", (0.86, 0, 0)),
        ("eight-global-offset", "八", "global", (1, 9, -7)),
        ("have-first-two-swapped", "有", "wrong_order", (0, 1)),
        ("man-force-swapped", "男", "wrong_order", (5, 6)),
        ("heart-dot-missing", "心", "missing", 3),
        ("weekday-extra", "曜", "extra", None),
        ("write-reversed", "書", "reversed", 0),
        ("he-person-joined", "何", "joined", (0, 1)),
        ("noon-vertical-broken", "午", "broken", 3),
        ("noon-as-cow", "午", "lookalike", "牛"),
        ("cow-as-noon", "牛", "lookalike", "午"),
        ("enter-as-person", "入", "lookalike", "人"),
        ("eight-as-enter", "八", "lookalike", "入"),
        ("person-as-enter", "人", "lookalike", "入"),
        ("person-as-eight", "人", "lookalike", "八"),
    ]
    cases = []
    for label, target, operation, args in recipes:
        strokes = copy.deepcopy(refs[args if operation == "lookalike" else target])
        if operation == "component":
            start, stop, sx, sy, dx, dy = args
            points = [p for s in strokes[start:stop] for p in s]
            cx = (min(p[0] for p in points) + max(p[0] for p in points)) / 2
            cy = (min(p[1] for p in points) + max(p[1] for p in points)) / 2
            for i in range(start, stop):
                strokes[i] = [[cx + (x - cx) * sx + dx, cy + (y - cy) * sy + dy] for x, y in strokes[i]]
        elif operation == "dots":
            for i, (dx, dy) in args.items():
                strokes[i] = [[x + dx, y + dy] for x, y in strokes[i]]
        elif operation == "wrong_order":
            a, b = args
            strokes[a], strokes[b] = strokes[b], strokes[a]
        elif operation == "missing":
            del strokes[args]
        elif operation == "extra":
            strokes.append([[5, 5], [12, 5]])
        elif operation == "reversed":
            strokes[args].reverse()
        elif operation == "joined":
            a, b = args
            strokes[a:b + 1] = [strokes[a] + strokes[b]]
        elif operation == "broken":
            stroke = strokes[args]
            middle = len(stroke) // 2
            strokes[args:args + 1] = [stroke[:middle + 1], stroke[middle:]]
        strokes = [[[30 + x * 240 / 109, 30 + y * 240 / 109] for x, y in s] for s in strokes]
        if operation == "global":
            scale, dx, dy = args
            strokes = [[[150 + (x - 150) * scale + dx, 150 + (y - 150) * scale + dy] for x, y in s] for s in strokes]
        acceptable = operation in {"component", "dots", "global"}
        case = dict(id=label, target=target, strokes=strokes, expect="acceptable" if acceptable else "mistake")
        if not acceptable:
            case["mistake"] = operation
        if operation == "lookalike":
            case["drawnAs"] = args
        assert all(0 <= x <= 300 and 0 <= y <= 300 for s in strokes for x, y in s), label
        cases.append(case)
    return cases


if __name__ == "__main__":
    references = [json.loads(p.read_text(encoding="utf-8")) for p in sorted((ROOT / "references").glob("*.json"))]
    refs = {r["kanji"]: [s["points"] for s in r["strokes"]] for r in references}
    (ROOT / "synthetic.json").write_text(json.dumps(generate(refs), ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
