#!/usr/bin/env python3
"""Extract the Atma Weapon 2026.2.2 preview pictures that the APK ships.

The source is the Atma Weapon 2026 release (its ZIP, or the installer "Atma Weapon.exe" or its
bare MSI). It is checked against the SHA-256s in android/app/src/main/assets/atma_previews.tsv,
then the indexed image streams are written, in index order, to
build/atma-previews/assets/atma/previews.bin. The Gradle build adds that folder to the APK's
assets (stored uncompressed, so the app reads each picture in place). Nothing of it goes in the
repository.
"""

import argparse
import hashlib
from pathlib import Path
import zipfile

ROOT = Path(__file__).resolve().parents[1]
INDEX = ROOT / "android/app/src/main/assets/atma_previews.tsv"
OUTPUT = ROOT / "build/atma-previews/assets/atma/previews.bin"
DEFAULT_SOURCE = ROOT / "analysis/Atma-Weapon-2026-preview-source.zip"


def read_index():
    sources, images = {}, []
    for line in INDEX.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        row = line.split("\t")
        if row[0] == "src":
            sources[row[1]] = int(row[2])
        elif row[0] == "img":
            ranges = [tuple(int(n) for n in part.split(":")) for part in row[3].split(",")]
            images.append((row[1], int(row[2]), ranges))
    return sources, images


def installers(path):
    """The installer candidates in a release ZIP, or the file itself."""
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as release:
            for name in release.namelist():
                if name.lower().endswith((".exe", ".msi")):
                    yield name, release.read(name)
    else:
        yield path.name, path.read_bytes()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source", nargs="?", type=Path, default=DEFAULT_SOURCE,
                        help="the Atma Weapon 2026 release ZIP, Atma Weapon.exe or its MSI")
    args = parser.parse_args()
    sources, images = read_index()
    for name, data in installers(args.source):
        base = sources.get(hashlib.sha256(data).hexdigest())
        if base is None:
            continue
        out = bytearray()
        for image, size, ranges in images:
            start = len(out)
            for offset, length in ranges:
                out += data[base + offset:base + offset + length]
            if len(out) - start != size:
                raise SystemExit(f"{image}: the index expects {size} bytes, the installer has {len(out) - start}")
        OUTPUT.parent.mkdir(parents=True, exist_ok=True)
        temp = OUTPUT.with_suffix(".tmp")
        temp.write_bytes(out)
        temp.replace(OUTPUT)
        print(f"{len(images)} pictures, {len(out):,} bytes from {name} -> {OUTPUT.relative_to(ROOT)}")
        return
    raise SystemExit(f"{args.source} has no Atma Weapon 2026.2.2 installer (checked by SHA-256)")


if __name__ == "__main__":
    main()
