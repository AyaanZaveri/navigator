"""Markdown summary of STREAM_PRELOAD rows from the Aether and libmpv test logs."""
import json
import statistics
import sys

rows = []
for name in sys.argv[1:]:
    try:
        text = open(name, encoding="utf-8", errors="replace").read()
    except FileNotFoundError:
        continue
    for line in text.splitlines():
        marker = line.find("STREAM_PRELOAD ")
        if marker >= 0:
            rows.append(json.loads(line[marker + len("STREAM_PRELOAD "):]))


def median(values):
    values = [value for value in values if isinstance(value, (int, float))]
    return f"{statistics.median(values):.0f} ms" if values else "none"


print("| Engine | Scenario | Runs | Median ready | Median playing | Notes |")
print("| --- | --- | --- | --- | --- | --- |")
groups = {}
for row in rows:
    if row["scenario"] != "buffer-ahead":
        groups.setdefault((row["engine"], row["scenario"]), []).append(row)
for (engine, scenario), group in groups.items():
    notes = []
    if any(row.get("prepared") is False for row in group):
        notes.append("not prepared (the cache refused the origin)")
    if any(row.get("error") for row in group):
        notes.append("playback error")
    prepare = [row["prepareMs"] for row in group if row.get("prepared")]
    if prepare:
        notes.append(f"cache fill {median(prepare)}")
    print(f"| {engine} | {scenario} | {len(group)} | {median(row.get('readyMs') for row in group)} "
          f"| {median(row.get('playingMs') for row in group)} | {', '.join(notes)} |")

print()
print("| Engine | Buffered ahead each second (s) | Seconds with at least 20 s |")
print("| --- | --- | --- |")
for row in rows:
    if row["scenario"] == "buffer-ahead":
        ahead = row.get("ahead") or []
        enough = sum(1 for value in ahead if value >= 20)
        print(f"| {row['engine']} | {' '.join(f'{value:.0f}' for value in ahead)} | {enough} of {len(ahead)} |")
