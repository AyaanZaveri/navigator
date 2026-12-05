"""Compare PREVIEW_LATENCY and ORIGIN_STATS rows from the preview A/B logs.

Engine labels look like "libmpv-macos/v0.8.1/4k-debrid": the implementation,
the release, and the origin profile. One Markdown table per profile.
"""
import json
import pathlib
import statistics
import sys

rows, stats = [], []
for root in sys.argv[1:]:
    for path in sorted(pathlib.Path(root).rglob("*.log")):
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            for marker, bucket in (("PREVIEW_LATENCY ", rows), ("ORIGIN_STATS ", stats)):
                at = line.find(marker)
                if at >= 0:
                    try:
                        bucket.append(json.loads(line[at + len(marker):]))
                    except json.JSONDecodeError:
                        pass


def split(label):
    parts = label.split("/")
    impl = parts[0].replace("-macos", "").replace("-darwin", "")
    return impl, parts[1] if len(parts) > 2 else "", parts[-1] if len(parts) > 1 else ""


def column(impl, release):
    name = {"aether": "AetherEngine", "libmpv": "libmpv", "aiostreams-direct": "AIOStreams direct"}.get(impl, impl)
    return f"{name} {release}".strip()


table = {}
for row in rows:
    impl, release, profile = split(row["engine"])
    cells = table.setdefault(profile, {}).setdefault(column(impl, release), {})
    scenario = row["scenario"]

    def put(metric, value):
        if isinstance(value, (int, float)):
            cells.setdefault(metric, []).append(float(value))

    if scenario in ("first-hover", "cached-intra-gop", "after-seek", "after-idle", "after-idle-uncached"):
        put(f"{scenario} (ms)", row["ms"] if row.get("image") else 6000)
    elif scenario == "later-hover":
        put("later-hover (ms)", row["ms"] if row.get("image") else 6000)
    elif scenario == "jump-scrub":
        put("jump: first new picture (ms)", row["firstMs"])
        put("jump: final settle (ms)", row["settleMs"])
    elif scenario == "continuous-scrub":
        put("continuous: settle (ms)", row["settleMs"])
        put("continuous: pictures while moving", row["picturesDuringMotion"])
    elif scenario == "watched-grid":
        put("watched: grid frames after 90 s (70 s paused)", row["frames"])
    elif scenario == "watched-hover":
        put("watched: useful picture (ms)", row["usefulMs"])
        put("watched: exact frame (ms)", row["exactMs"] if row.get("image") else 6000)
        put("watched: instant share (%)", 100.0 if row.get("instant") else 0.0)
    elif scenario == "watched-summary":
        put("watched: playback stalls", row["stalls"])
    elif scenario == "local-scrub":
        put("slow local scrub: keyframes shown while moving", row["keyframesShownWhileMoving"])
        put("slow local scrub: settle (ms)", row["settleMs"])
    elif scenario == "fast-scrub":
        put("fast scrub: settle (ms)", row["settleMs"])
        put("fast scrub: passed frames shown", row["passedKeyframesShown"])
for row in stats:
    impl, release, profile = split(row["engine"])
    cells = table.setdefault(profile, {}).setdefault(column(impl, release), {})
    cells.setdefault("origin connections", []).append(float(row.get("connections", 0)))
    cells.setdefault("origin requests", []).append(float(row.get("requests", 0)))
    cells.setdefault("origin MB served", []).append(row.get("bytes", 0) / 1e6)

ORDER = ["first-hover (ms)", "cached-intra-gop (ms)", "later-hover (ms)", "jump: first new picture (ms)",
         "jump: final settle (ms)", "continuous: settle (ms)", "continuous: pictures while moving",
         "after-seek (ms)", "after-idle (ms)", "after-idle-uncached (ms)", "fast scrub: settle (ms)",
         "fast scrub: passed frames shown", "watched: grid frames after 90 s (70 s paused)", "watched: instant share (%)",
         "watched: useful picture (ms)", "watched: exact frame (ms)", "watched: playback stalls",
         "slow local scrub: keyframes shown while moving", "slow local scrub: settle (ms)",
         "origin connections", "origin requests", "origin MB served"]
COLUMNS = ["AetherEngine v0.7.7", "AetherEngine v0.8.1", "AetherEngine fixed",
           "libmpv v0.7.7", "libmpv v0.8.1", "libmpv fixed",
           "AIOStreams direct v0.7.7", "AIOStreams direct v0.8.1"]


def fmt(values):
    if not values:
        return ""
    if len(values) == 1:
        return f"{values[0]:.0f}"
    return f"{statistics.median(values):.0f} (max {max(values):.0f})"


print("# Seek preview A/B: 0.7.7, 0.8.1, the fix, and AIOStreams direct\n")
print("Medians across hovers and repeats; the largest value is in parentheses. "
      "6000 ms means no picture within the 6 s limit. Lower is better, except for frame counts.\n")
for profile in sorted(table):
    columns = [c for c in COLUMNS if c in table[profile]] + sorted(set(table[profile]) - set(COLUMNS))
    print(f"## {profile}\n")
    print("| Metric | " + " | ".join(columns) + " |")
    print("| --- | " + " | ".join("---:" for _ in columns) + " |")
    for metric in ORDER:
        if metric.endswith("(%)"):
            values = [f"{statistics.mean(v):.0f}" if (v := table[profile][c].get(metric)) else "" for c in columns]
        else:
            values = [fmt(table[profile][c].get(metric, [])) for c in columns]
        if any(values):
            print(f"| {metric} | " + " | ".join(values) + " |")
    print()
