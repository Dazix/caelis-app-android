#!/usr/bin/env python3
"""
Uploads the tiles built by generate_dem.py to Cloudflare R2, and refuses to outgrow its free tier.

    /tmp/dem-venv/bin/python data_pipeline/upload_dem.py <out_dir> <remote>:caelis-dem --dry-run
    /tmp/dem-venv/bin/python data_pipeline/upload_dem.py <out_dir> <remote>:caelis-dem

<remote> is the name given to R2 in `rclone config`. Before anything is sent, the size the bucket would
have afterwards is added up: what it holds now, with this set over it. Past LIMIT_BYTES nothing is sent
and the exit code is 1. There is no switch to override it; leave squares out with
`--exclude=south,west,north,east` (both ends included, repeatable), which the app then takes from Skadi.
Excluding does not delete what the bucket already holds, and that goes on counting.

Only this bucket is counted. The free tier belongs to the whole Cloudflare account, so another bucket
in it needs a lower limit here.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
from typing import Dict, Sequence, Tuple

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from generate_dem import LIMIT_BYTES, bbox  # noqa: E402

Box = Tuple[int, int, int, int]

HEADERS = (
    "--header-upload", "Content-Type: application/octet-stream",
    "--header-upload", "Cache-Control: public, max-age=31536000",
)
# rclone 1.60 (Ubuntu) looks each uploaded file up in a way R2 answers with 501 and then sends it again.
# `rclone check` afterwards compares every checksum, so nothing goes unverified.
COPY_FLAGS = ("--s3-no-check-bucket", "--s3-no-head", "--transfers", "16", "--stats", "30s", "--stats-one-line", "-v")


def run_rclone(arguments: Sequence[str], capture: bool = False) -> str:
    result = subprocess.run(["rclone", *arguments], check=True, text=True, stdout=subprocess.PIPE if capture else None)
    return result.stdout or ""


def local_files(out_dir: str, exclude: Sequence[Box]) -> Dict[str, int]:
    """Path in the bucket to size, of the finished tiles outside [exclude]."""
    files = {}
    for directory, _, names in os.walk(os.path.join(out_dir, "v1")):
        for name in names:
            tile = re.fullmatch(r"([NS])(\d{2})([EW])(\d{3})\.dem", name)
            if tile is None:
                continue
            lat = int(tile[2]) * (1 if tile[1] == "N" else -1)
            lon = int(tile[4]) * (1 if tile[3] == "E" else -1)
            if any(south <= lat <= north and west <= lon <= east for south, west, north, east in exclude):
                continue
            path = os.path.join(directory, name)
            files[os.path.relpath(path, out_dir).replace(os.sep, "/")] = os.path.getsize(path)
    return files


def upload(out_dir: str, remote: str, exclude: Sequence[Box], limit: int = LIMIT_BYTES,
           dry_run: bool = False, rclone=run_rclone) -> int:
    files = local_files(out_dir, exclude)
    if not files:
        print(f"no tiles in {out_dir}", file=sys.stderr)
        return 1
    # The licences of the data ask for it, so a set without it is not to be uploaded.
    files["NOTICE.txt"] = os.path.getsize(os.path.join(out_dir, "NOTICE.txt"))

    bucket = {o["Path"]: o["Size"] for o in json.loads(rclone(["lsjson", "-R", "--files-only", remote], capture=True))}
    total = sum({**bucket, **files}.values())
    print(f"{len(files)} files, {sum(files.values()):,} B; the bucket holds {sum(bucket.values()):,} B now "
          f"and would hold {total:,} B of {limit:,} B", flush=True)
    if total > limit:
        print(f"REFUSED: {total - limit:,} B over the limit, nothing was sent. Leave squares out with --exclude, "
              "or delete from the bucket what is no longer used.", file=sys.stderr)
        return 1
    if dry_run:
        return 0

    with tempfile.NamedTemporaryFile("w", encoding="utf-8", suffix=".txt") as listing:
        listing.write("".join(f"{path}\n" for path in sorted(files)))
        listing.flush()
        selection = ["--files-from-raw", listing.name]
        rclone(["copy", out_dir, remote, *selection, *COPY_FLAGS, *HEADERS])
        rclone(["check", out_dir, remote, *selection, "--one-way"])
    print("uploaded, every checksum matches")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Upload the compact elevation tiles to R2.")
    parser.add_argument("out_dir")
    parser.add_argument("remote", help="<rclone remote>:<bucket>")
    parser.add_argument("--exclude", type=bbox, action="append", default=[], help="south,west,north,east, both ends included")
    parser.add_argument("--dry-run", action="store_true", help="only add up the sizes")
    args = parser.parse_args()
    return upload(args.out_dir, args.remote, args.exclude, dry_run=args.dry_run)


if __name__ == "__main__":
    sys.exit(main())
