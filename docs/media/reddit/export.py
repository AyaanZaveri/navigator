"""Package the two galleries as ZIP files and standalone HTML previews."""

import base64
import html
import io
import json
import re
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OUTPUT = ROOT / "exports"
SLIDES = (
    "01-Navigator.png",
    "02-Downloads.png",
    "03-Seek.gif",
    "04-Skip.png",
    "05-Ask.png",
)


def export(theme):
    source = ROOT / theme
    archive = io.BytesIO()
    offsets = []
    # Store each image once. The preview reads the uncompressed payloads by offset.
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_STORED) as bundle:
        for name in SLIDES:
            data = (source / "gallery" / name).read_bytes()
            bundle.writestr(zipfile.ZipInfo(name), data)
            end = archive.tell()
            media_type = "image/gif" if name.endswith(".gif") else "image/png"
            offsets.append([end - len(data), end, media_type])

    title, body = (ROOT / "post.txt").read_text(encoding="utf-8").strip().split("\n\n", 1)
    template = (ROOT / "preview.html.in").read_text(encoding="utf-8")
    values = {
        "theme": theme,
        "label": theme.title(),
        "title": html.escape(title, quote=False),
        "body": html.escape(body, quote=False),
        "archive": base64.b64encode(archive.getvalue()).decode("ascii"),
        "still": base64.b64encode((source / "seek-still.png").read_bytes()).decode("ascii"),
        "offsets": json.dumps(offsets),
    }
    page = re.sub(r"@@(\w+)@@", lambda match: values[match[1]], template)
    (OUTPUT / f"Gallery-{theme.title()}.zip").write_bytes(archive.getvalue())
    (OUTPUT / f"Preview-{theme.title()}.html").write_text(page, encoding="utf-8")


if __name__ == "__main__":
    OUTPUT.mkdir(exist_ok=True)
    for appearance in ("dark", "light"):
        export(appearance)
