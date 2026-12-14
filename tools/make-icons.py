"""Make every raster copy of the GG Suite logo from icon/ggsuite.svg.

The SVG is the one source. This renders it with a headless Chrome or Edge
(whichever is installed) into the window icons under src/ggsuite/ui/icons/,
packs those into icon/ggsuite.ico for Windows, and copies the SVG to the
project site. To change the logo, replace icon/ggsuite.svg (a square SVG)
and run:

    python tools/make-icons.py

The macOS icon is made from the same SVG by package-macos.sh. The full logo
with the name, for the README, is icon/wordmark.png.
"""
import os
import shutil
import struct
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SVG = os.path.join(ROOT, "icon", "ggsuite.svg")
ICONS = os.path.join(ROOT, "src", "ggsuite", "ui", "icons")
ICO = os.path.join(ROOT, "icon", "ggsuite.ico")
SITE = os.path.join(ROOT, "docs", "images", "ggsuite.svg")
SIZES = [16, 24, 32, 48, 64, 128, 256]
BOX = 256   # the SVG is drawn on a 256 by 256 canvas

BROWSERS = [
    os.environ.get("BROWSER_BIN", ""),
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
    "google-chrome", "chromium", "chromium-browser", "microsoft-edge",
]


def browser():
    for b in BROWSERS:
        if not b:
            continue
        found = b if os.path.isfile(b) else shutil.which(b)
        if found:
            return found
    sys.exit("No Chrome or Edge found; set BROWSER_BIN to one.")


def render(exe, size, out, profile):
    # A device scale factor draws the 256-pixel canvas at the size wanted, transparent around the tile.
    subprocess.run([exe, "--headless=new", "--disable-gpu", "--hide-scrollbars",
                    "--default-background-color=00000000", f"--user-data-dir={profile}",
                    f"--force-device-scale-factor={size / BOX}", f"--window-size={BOX},{BOX}",
                    f"--screenshot={out}", "file:///" + SVG.replace(os.sep, "/")],
                   check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if not os.path.isfile(out):
        sys.exit(f"The browser wrote no image for {size} pixels.")


def ico(pngs, out):
    # An icon file whose images are PNGs, which Windows reads at every size it lists.
    data = [open(p, "rb").read() for _, p in pngs]
    head = struct.pack("<HHH", 0, 1, len(pngs))
    offset = 6 + 16 * len(pngs)
    entries = b""
    for (size, _), blob in zip(pngs, data):
        side = 0 if size >= 256 else size
        entries += struct.pack("<BBBBHHII", side, side, 0, 0, 1, 32, len(blob), offset)
        offset += len(blob)
    with open(out, "wb") as f:
        f.write(head + entries + b"".join(data))


def main():
    exe = browser()
    with tempfile.TemporaryDirectory() as profile:
        made = []
        for size in SIZES:
            out = os.path.join(ICONS, f"ggsuite_{size}.png")
            render(exe, size, out, profile)
            made.append((size, out))
    ico([m for m in made if m[0] in (16, 24, 32, 48, 64, 256)], ICO)
    shutil.copyfile(SVG, SITE)
    print("Made", ", ".join(os.path.relpath(p, ROOT) for _, p in made), "and", os.path.relpath(ICO, ROOT))


if __name__ == "__main__":
    main()
