"""Markdown table of PREVIEW_LATENCY rows from the Aether and libmpv test logs."""
import json
import sys

rows = []
for name in sys.argv[1:]:
    try:
        text = open(name, encoding="utf-8", errors="replace").read()
    except FileNotFoundError:
        continue
    for line in text.splitlines():
        marker = line.find("PREVIEW_LATENCY ")
        if marker >= 0:
            rows.append(json.loads(line[marker + len("PREVIEW_LATENCY "):]))


def cell(row):
    if row["scenario"] == "ready":
        return f"route {row.get('route')}, decoder {row.get('decoder')}"
    if row["scenario"] == "summary":
        failures = row.get("failures") or []
        jump = (f"jump median first {row['jumpFirstMedianMs']:.0f} ms, settle {row['jumpSettleMedianMs']:.0f} ms, "
                if "jumpFirstMedianMs" in row else "")
        return f"first {row['firstMs']:.0f} ms, later median {row['laterMedianMs']:.0f} ms, " + jump + (
            "no failures" if not failures else "failures: " + "; ".join(failures))
    if row["scenario"] == "jump-scrub":
        return (f"round {row.get('round', 1)}: first new picture {row['firstMs']:.0f} ms, settled {row['settleMs']:.0f} ms, "
                f"image {row['image']}, {row['picturesInNewArea']} new-area pictures while moving")
    if row["scenario"] == "continuous-scrub":
        return (f"settled {row['settleMs']:.0f} ms, image {row['image']}, "
                f"{row['picturesDuringMotion']} pictures while moving")
    if row["scenario"] == "fast-scrub":
        return (f"settled {row['settleMs']:.0f} ms, image {row['image']}, "
                f"{row['passedKeyframesShown']} passed keyframes shown before the final one")
    target = f" at {row['target']:.0f} s" if "target" in row else ""
    return f"{row['ms']:.0f} ms, image {row['image']}{target}"


print("| Engine | Scenario | Result |\n| --- | --- | --- |")
for row in rows:
    print(f"| {row['engine']} | {row['scenario']} | {cell(row)} |")
if not rows:
    print("| none | no rows | Both tests failed before measuring. See the job logs. |")
