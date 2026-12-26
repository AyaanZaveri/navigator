#!/usr/bin/env python3
"""Builds Resources/ChannelLogos.tsv, the name index behind ChannelLogoCatalog.

Sources: the tv-logo/tv-logos file list, and iptv-org's channel and logo
lists for channels tv-logos lacks. Only names and addresses are bundled.
The app loads a picture from its own host when it needs one.

    python3 -I scripts/channel-logos/build_index.py

Rows are `key<TAB>country<TAB>address`, sorted by bytes for a binary search.
`t:` is a tv-logos path, `i:` an Imgur file, `w:` a Wikimedia Commons path.
"""
import json
import pathlib
import re
import unicodedata
import urllib.request

OUT = pathlib.Path(__file__).resolve().parents[2] / "Packages/NavigatorKit/Sources/NavigatorKit/Resources/ChannelLogos.tsv"
ANDROID_OUT = pathlib.Path(__file__).resolve().parents[3] / "android/core/src/main/resources/ChannelLogos.tsv"
# keep in step with ChannelLogoCatalog.tvLogosRevision. pinned, so a renamed file does not break the app.
REVISION = "d32e347bb7c4c640dceec23957802ad9182f58a6"
# a tile draws a logo about 200 pixels wide, so a smaller file looks soft. the
# least is for a channel that has no better one: the right logo, a little soft,
# still says more than the provider's.
MIN_WIDTH, LEAST_WIDTH = 300, 200

COUNTRIES = {
    "albania": "al", "argentina": "ar", "australia": "au", "austria": "at", "azerbaijan": "az", "belgium": "be",
    "brazil": "br", "bulgaria": "bg", "canada": "ca", "caribbean": "car", "chile": "cl", "costa-rica": "cr",
    "croatia": "hr", "czech-republic": "cz", "france": "fr", "germany": "de", "greece": "gr", "hong-kong": "hk",
    "hungary": "hu", "india": "in", "indonesia": "id", "international": "int", "ireland": "ie", "israel": "il",
    "italy": "it", "lebanon": "lb", "lithuania": "lt", "luxembourg": "lu", "malaysia": "my", "malta": "mt",
    "mexico": "mx", "netherlands": "nl", "new-zealand": "nz", "philippines": "ph", "poland": "pl", "portugal": "pt",
    "romania": "ro", "russia": "ru", "serbia": "rs", "singapore": "sg", "slovakia": "sk", "slovenia": "si",
    "south-africa": "za", "spain": "es", "switzerland": "ch", "turkey": "tr", "ukraine": "ua",
    "united-arab-emirates": "ae", "united-kingdom": "uk", "united-states": "us", "world-africa": "int",
    "world-asia": "int", "world-europe": "int", "world-latin-america": "lam", "world-middle-east": "int",
    "denmark": "dk", "finland": "fi", "iceland": "is", "norway": "no", "sweden": "se",
}
# file names that no channel is called by.
NAMES = {
    ("us", "cbs-logo-white"): ["cbs"],
    ("us", "fox-sports-1"): ["fs1"],
    ("us", "fox-sports-2"): ["fs2"],
    ("us", "cbs-sports-network"): ["cbssn"],
    ("us", "national-geographic"): ["natgeo"],
    ("us", "bloomberg-television"): ["bloomberg"],
    ("us", "ion-television"): ["ion"],
    ("us", "c-span-1"): ["cspan"],
}
# a better file than either collection has: theirs still show the glossy globe from 2013.
CHOSEN = {("abc", "us"): "w:thumb/2/2f/ABC-2021-LOGO.svg/960px-ABC-2021-LOGO.svg.png"}
# what a file name says about the drawing, best first.
STYLES = ["light", "default", "dark", "hz", "square", "icon", "alt", "framed", "hd"]


def fetch(url):
    # a generic name: these hosts refuse python's own.
    request = urllib.request.Request(url, headers={"User-Agent": "channel-logo-index/1.0"})
    with urllib.request.urlopen(request, timeout=120) as reply:
        return json.load(reply)


def key(name):
    """The same steps as ChannelLogoCatalog.key(for:)."""
    name = unicodedata.normalize("NFKD", name.replace("℠", " "))
    name = "".join(c for c in name if not unicodedata.combining(c)).lower()
    name = name.replace("&", " and ").replace("+", " plus ")
    return re.sub(r"[^a-z0-9]+", "", name)


def tv_logos():
    """Best file per (key, country), by the least said about its style."""
    best = {}
    tree = fetch(f"https://api.github.com/repos/tv-logo/tv-logos/git/trees/{REVISION}?recursive=1")
    if tree.get("truncated"):
        raise SystemExit("The tv-logos file list came back cut off.")
    for path in (item["path"] for item in tree["tree"]):
        parts = path.split("/")
        if parts[0] != "countries" or not path.endswith(".png"):
            continue
        folder = parts[2] if parts[1] == "nordic" else parts[1]
        country = COUNTRIES.get(folder)
        if not country:
            continue
        stem = re.sub(r"-[a-z]{2,3}$", "", parts[-1][:-4])
        names = [*NAMES.get((country, stem), [])]
        rank = len(names) == 0
        words = stem.split("-")
        styles = 0
        while len(words) > 1 and words[-1] in STYLES:
            styles += 1 + STYLES.index(words.pop())
        names.append(key("-".join(words)))
        # a local station's file names its call sign: abc-7-kabc-us.png.
        if country == "us":
            names += [word for word in words[1:] if re.fullmatch(r"[kw][a-z]{2,3}", word) and any(c.isdigit() for c in stem)]
        for name in names:
            entry = (rank and styles, len(path), path)
            if len(name) > 1 and entry < best.get((name, country), (999,)):
                best[(name, country)] = entry
    return {names: "t:" + entry[2].removeprefix("countries/").removesuffix(".png") for names, entry in best.items()}


def place(logo):
    """Where the app finds a logo, and how good the file is: less is better. None for a file it cannot use."""
    # hosts that belong to other apps change files without notice.
    imgur, commons = "https://i.imgur.com/", "https://upload.wikimedia.org/wikipedia/commons/"
    width, form, url = logo["width"] or 0, logo["format"], logo["url"]
    if url.startswith(commons) and form == "SVG" and "/thumb/" not in url:
        # the host draws one as a picture.
        path = url.removeprefix(commons)
        return "w:thumb/" + path + "/960px-" + path.rsplit("/", 1)[-1] + ".png", 0
    for prefix, short in ((imgur, "i:"), (commons, "w:")):
        # a jpeg has a box around the logo.
        if url.startswith(prefix) and form == "PNG" and width >= LEAST_WIDTH:
            return short + url.removeprefix(prefix), 0 if width >= MIN_WIDTH else 1
    return None


def iptv_org():
    channels = {c["id"]: c for c in fetch("https://iptv-org.github.io/api/channels.json") if not c["is_nsfw"]}
    best = {}
    for logo in fetch("https://iptv-org.github.io/api/logos.json"):
        channel = channels.get(logo["channel"])
        found = place(logo) if channel and logo["in_use"] else None
        if found:
            address, grade = found
            entry = (grade, logo["feed"] is not None, address)
            best[channel["id"]] = min(entry, best.get(channel["id"], entry))
    rows = {}
    # a channel's own name wins over another channel's old name.
    for field in ("name", "alt_names"):
        for identifier, (_, _, address) in best.items():
            channel = channels[identifier]
            country = {"GB": "uk", "INT": "int"}.get(channel["country"], channel["country"].lower())
            for name in [channel["name"]] if field == "name" else channel["alt_names"]:
                if len(key(name)) > 1:
                    rows.setdefault((key(name), country), address)
    return rows


def main():
    rows = iptv_org() | tv_logos() | CHOSEN
    lines = sorted(f"{name}\t{country}\t{address}\n".encode() for (name, country), address in rows.items())
    OUT.write_bytes(b"".join(lines))
    # the kotlin core reads its own copy.
    ANDROID_OUT.write_bytes(OUT.read_bytes())
    print(f"{len(lines)} names, {OUT.stat().st_size // 1024} KB")


if __name__ == "__main__":
    main()
