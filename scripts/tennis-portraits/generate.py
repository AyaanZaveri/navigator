#!/usr/bin/env python3
"""Prepare a public portrait feed in a separate checkout. Never publish from here.

The roster supplies only Wikidata IDs and player display names. Licensing comes
from the individual Commons file, never from the P18 statement or the image URL.
https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia
"""
import argparse
from collections import Counter
import hashlib
import html
import json
import math
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.error import HTTPError
from urllib.parse import quote, urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener


# Start a new feed with the reference matchups, then rotate through all players.
FIRST = """
Q54812588 Q85518537 Q39263365 Q26840238 Q5812 Q21622022 Q50329570 Q17466583
Q17660516 Q17305299 Q19973674 Q62096129 Q20752045 Q20979382 Q23448791 Q42055714
Q13990552 Q24450982 Q34403 Q24159 Q54813043 Q29918446 Q22957410 Q64849968
Q107207693 Q186429 Q270249 Q19560013 Q18810082 Q22958938 Q24456716 Q114402278
Q65030599 Q48200561 Q11578 Q766964 Q17373391 Q311222 Q6761562 Q2380901
""".split()
AGENT = "NavigatorPortraits/1.0 (https://github.com/AyaanZaveri/navigator)"
FIELDS = "License|LicenseShortName|LicenseUrl|Artist|Attribution|Copyrighted|Restrictions"
CC = "creativecommons.org/"
RECIPE = 1  # Increment to reprocess previously accepted images after crop changes.


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def request(url, maximum):
    time.sleep(0.6)  # One request at a time, including thumbnails.
    with build_opener(NoRedirect).open(Request(url, headers={"User-Agent": AGENT}), timeout=30) as response:
        data = response.read(maximum + 1)
    if len(data) > maximum:
        raise ValueError("Wikimedia response exceeds the size limit")
    return data


def api(site, **params):
    query = urlencode(dict(format="json", formatversion=2, maxlag=5, **params))
    result = json.loads(request(f"https://{site}.org/w/api.php?{query}", 16 << 20))
    # imageinfo may offer older revisions even when every current file was returned.
    more = result.get("continue")
    history = (params.get("prop") == "imageinfo" and more and "iistart" in more
               and set(more) <= {"iistart", "continue"})
    if "error" in result or (more and not history):
        raise ValueError("Incomplete Wikimedia response")
    return result


def image_name(entity):
    claims = entity.get("claims", {}).get("P18", [])
    for rank in ("preferred", "normal"):
        candidates = [c["mainsnak"] for c in claims if c.get("rank") == rank]
        if candidates:
            # Never pick arbitrarily between different photos or infer a filename.
            if len(candidates) == 1 and candidates[0].get("datatype") == "commonsMedia":
                name = candidates[0].get("datavalue", {}).get("value")
                if isinstance(name, str) and "|" not in name and name.lower().endswith((".jpg", ".jpeg", ".png")):
                    return "File:" + name.replace("_", " ")
            return None


def source_pages(ids):
    found = api("www.wikidata", action="wbgetentities", ids="|".join(ids), props="claims")["entities"]
    names = {qid: image_name(found[qid]) for qid in ids}
    titles = list(dict.fromkeys(filter(None, names.values())))
    if not titles:
        return {}
    response = api("commons.wikimedia", action="query", titles="|".join(titles), redirects=1,
                   prop="imageinfo", iilimit=1, iiprop="url|sha1|mime|extmetadata|size",
                   iiextmetadatafilter=FIELDS, iiurlwidth=500)["query"]
    pages = {p["title"]: p for p in response["pages"]}
    for kind in ("redirects", "normalized"):
        for item in reversed(response.get(kind, [])):
            pages[item["from"]] = pages.get(item["to"])
    return {qid: pages.get(title) for qid, title in names.items()}


def plain(raw):
    return " ".join(html.unescape(re.sub(r"<[^>]*>", " ", raw)).split())


def license_url(fields):
    """Require the Commons license identifier, visible name and license URL to agree."""
    tag, name = fields.get("License"), fields.get("LicenseShortName")
    supplied = fields.get("LicenseUrl", "")
    if tag == "pd" and name == "Public domain" and fields.get("Copyrighted", "").lower() == "false" and not supplied:
        return "https://creativecommons.org/publicdomain/mark/1.0/"
    if tag == "cc0" and name == "CC0":
        path = "publicdomain/zero/1.0"
    elif tag == "cc-by-sa-3.0-pl" and name == "CC BY-SA 3.0 pl":
        path = "licenses/by-sa/3.0/pl"
    else:
        match = re.fullmatch(r"CC (BY(?:-SA)?) (1\.0|2\.0|2\.5|3\.0|4\.0)", name or "")
        if not match or tag != name.lower().replace(" ", "-"):
            return None
        path = f"licenses/{match[1].lower()}/{match[2]}"
    if re.fullmatch(r"https?://" + re.escape(CC + path) + r"(/deed\.en)?/?", supplied):
        return "https://" + CC + path + "/"


def source(page):
    if not page or not page.get("imageinfo"):
        return None
    info = page["imageinfo"][0]
    fields = {key: plain(v["value"]) for key, v in info.get("extmetadata", {}).items()}
    artist = fields.get("Artist", "")
    license_link = license_url(fields)
    if (not license_link or not artist or re.search(r"\b(unknown|anonymous)\b", artist, re.I)
            or fields.get("Restrictions") or info.get("mime") not in {"image/jpeg", "image/png"}):
        return None
    thumb = urlsplit(info.get("thumburl", ""))
    if (thumb.scheme != "https" or thumb.netloc not in ("thumb.wikimedia.org", "upload.wikimedia.org")
            or not thumb.path.startswith("/wikipedia/commons/") or ".." in thumb.path
            or not 160 <= info.get("thumbwidth", 0) <= 500 or not 160 <= info.get("thumbheight", 0) <= 2000):
        return None
    credit = dict(file=page["title"], artist=artist, attribution=fields.get("Attribution", ""),
                  license=fields["LicenseShortName"], link=license_link, revision=info["sha1"])
    return thumb._replace(query="", fragment="").geturl(), credit


def encode(processor, photo):
    if photo.startswith(b"\xff\xd8\xff"):
        suffix = ".jpg"
    elif photo.startswith(b"\x89PNG\r\n\x1a\n"):
        suffix = ".png"
    else:
        return None
    with tempfile.TemporaryDirectory() as folder:
        src = Path(folder) / ("original" + suffix)
        png, webp = Path(folder) / "photo.png", Path(folder) / "photo.webp"
        src.write_bytes(photo)
        run = subprocess.run([processor, src, png], capture_output=True, timeout=90)
        if run.returncode < 0:
            raise RuntimeError("Vision processor crashed")
        if run.returncode:
            return None
        yaw = float(run.stdout)
        if not math.isfinite(yaw) or abs(yaw) > 1.57:
            return None
        subprocess.run(["cwebp", "-quiet", "-q", "82", "-metadata", "none", png, "-o", webp],
                       check=True, timeout=30)
        data = webp.read_bytes()
        # VP8X with an alpha channel. The two 24-bit fields store width and height minus one.
        if (len(data) > 65536 or len(data) < 30 or data[8:16] != b"WEBPVP8X"
                or not data[20] & 16 or data[24:30] != b"\xfb\0\0\xfb\0\0"):
            return None
        return data, yaw


def derivative(processor, thumb, credit, old, folder):
    if old and old["revision"] == credit["revision"] and old["recipe"] == RECIPE:
        cached = folder / (old["image"] + ".webp")
        if cached.is_file() and hashlib.sha256(cached.read_bytes()).hexdigest() == old["image"]:
            return old["image"], old["yaw"]
    try:
        photo = request(thumb, 2 << 20)
    except HTTPError as error:
        if error.code == 404:
            return None
        raise
    encoded = encode(processor, photo)
    if not encoded:
        return None
    data, yaw = encoded
    digest = hashlib.sha256(data).hexdigest()
    (folder / (digest + ".webp")).write_bytes(data)
    return digest, yaw


def markdown(text):
    return re.sub(r"([\\`*_\[\]|~])", r"\\\1", html.escape(text, quote=False))


def credits(records):
    lines = ["# Athlete portrait credits", "",
             "Each photograph comes from Wikimedia Commons. Follow its title for the original file, "
             "creator details and source notices. Each adaptation keeps the license shown for that photo.",
             "", "Navigator crops and scales the photo, removes the background, softens the shoulders "
             "and encodes a transparent WebP. The app shades the image and may mirror it to face inward. "
             "No endorsement is implied. Earlier versions remain credited for devices with cached images.", ""]
    for row in sorted(records, key=lambda r: (r["name"], r["image"])):
        title = row["file"]
        url = "https://commons.wikimedia.org/wiki/" + quote(title.replace(" ", "_"), safe=":")
        author = markdown(row["artist"])
        if row["attribution"] and row["attribution"] != row["artist"]:
            author += " (" + markdown(row["attribution"]) + ")"
        lines.append(f"- **{markdown(row['name'])}** · [{markdown(title)}]({url}) · {author} · "
                     f"[{row['license']}]({row['link']}) · [WebP](portraits/{row['image']}.webp)")
    return "\n".join(lines) + "\n"


def generate(roster, output, processor, limit, athletes=None):
    lines = roster.read_text(encoding="utf-8").splitlines()
    if not lines or lines[0] != "# navigator-tennis-v1" or not 1 <= limit <= 500:
        raise ValueError("Expected the v1 tennis roster and a batch size from 1 to 500")
    players = {}
    for line in lines[1:]:
        qid, tour, _, name, *_ = line.split("\t")
        if not re.fullmatch(r"Q[1-9][0-9]{0,11}", qid) or qid in players or tour not in ("ATP", "WTA"):
            raise ValueError("Invalid tennis player record")
        players[qid] = name
    if athletes:
        rows = athletes.read_text(encoding="utf-8").splitlines()
        if not rows or rows[0] != "# navigator-athletes-v1" or len(rows) < 2:
            raise ValueError("Expected the v1 athlete roster")
        seen = set()
        for row in rows[1:]:
            qid, sport, country, name, *_ = row.split("\t")
            if (not re.fullmatch(r"Q[1-9][0-9]{0,11}", qid) or not re.fullmatch("[A-Z]{2,20}", sport)
                    or sport in ("ATP", "WTA") or not re.fullmatch("[A-Z]{3}|---", country)
                    or not name.strip() or (qid, sport) in seen):
                raise ValueError("Invalid athlete record")
            seen.add((qid, sport))
            # An athlete in several disciplines has only one photo and one credit.
            players.setdefault(qid, name)
    if not 1 <= len(players) <= 30000:
        raise ValueError("Invalid roster size")

    folder, state = output / "portraits", output / "state.json"
    folder.mkdir(parents=True, exist_ok=True)
    if (output / "index.tsv").exists() and not state.exists():
        raise ValueError("Missing portrait history. Restore state.json before updating.")
    data = json.loads(state.read_text()) if state.exists() else {"checked": {}, "current": {}, "credits": {}}
    checked, current, history = data["checked"], data["current"], data["credits"]
    for qid in current.keys() - players.keys():
        del current[qid]
    priority = {qid: i for i, qid in enumerate(FIRST)}
    batch = sorted(players, key=lambda q: (checked.get(q, 0), priority.get(q, len(FIRST))))[:limit]
    now = int(time.time())
    for start in range(0, len(batch), 8):
        ids = batch[start:start + 8]
        pages = source_pages(ids)
        for qid in ids:
            checked[qid] = now
            old = history.get(current.pop(qid, None))
            photo = source(pages.get(qid))
            if not photo:
                continue
            thumb, credit = photo
            result = derivative(processor, thumb, credit, old, folder)
            if not result:
                continue
            image, yaw = result
            key = qid + "-" + image
            history[key] = dict(credit, name=players[qid], image=image, yaw=yaw, recipe=RECIPE)
            current[qid] = key

    # The same group photo can be linked from both athletes' pages. Its
    # largest face is not a reliable way to tell which player is which.
    uses = Counter(history[key]["revision"] for key in current.values())
    index = ["# navigator-portraits-v1"]
    for qid, key in sorted(current.items()):
        row = history[key]
        if uses[row["revision"]] > 1:
            continue
        index.append(f"{qid}\t{row['image']}\t{row['yaw']:.8f}")
    blob = ("\n".join(index) + "\n").encode()
    state.write_text(json.dumps(data, ensure_ascii=False, sort_keys=True, indent=2) + "\n", encoding="utf-8")
    (output / "CREDITS.md").write_text(credits(history.values()), encoding="utf-8")
    (output / "index.sha256").write_text(hashlib.sha256(blob).hexdigest() + "\n")
    (output / "index.tsv").write_bytes(blob)
    print(f"Checked {len(batch)} players. {len(index)-1} of {len(players)} have portraits.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("roster", "output", "processor"):
        parser.add_argument("--" + arg, required=True, type=Path)
    parser.add_argument("--athletes", type=Path)
    parser.add_argument("--limit", type=int, default=50)
    args = parser.parse_args()
    generate(args.roster, args.output, args.processor.resolve(), args.limit, args.athletes)
