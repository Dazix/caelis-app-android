#!/usr/bin/env python3
"""
Builds the compact elevation tiles served from https://dem.caelis-app.com (Cloudflare R2).

    python3 -m venv /tmp/dem-venv && /tmp/dem-venv/bin/pip install --require-hashes -r data_pipeline/requirements-dem.txt
    /tmp/dem-venv/bin/python -I data_pipeline/generate_dem.py <out_dir> --bbox=34,-25,71,44

The bounding box is south,west,north,east in whole degrees, and names tiles by their south-west
corner, both ends included: 71 is the tile that holds the North Cape. The source is the Skadi set of
the Tilezen terrain tiles (AWS Open Data), which is what the app downloads by itself.

Each tile is written twice, `v1/1s/N50/N50E014.dem` with every post (3601 x 3601) and `v1/3s/...` with
every third one (1201 x 1201; plain decimation, because an averaged or a maximum post moves the ridge
line). Every file is decoded again and compared before it gets its final name.

    magic   int32  0x4344454D ("CDEM")
    version int32  1
    side    int32  3601 or 1201
    payload gzip(big-endian int16 residuals, row by row from the north-west)

A residual is the height minus its prediction from the neighbours already known: W + N - NW inside,
W in row 0, N in column 0, 0 at the origin. The arithmetic wraps at 16 bits on both sides, which is
why a void (-32768) next to a mountain survives exactly. A change of this layout is a new path (`v2/`)
and a new constant in the app, never a new file under `v1/`: installed apps go on reading that.

A tile whose 1 arcsecond file is not smaller than Skadi's (open sea) is written in neither
resolution. A 404 means "take this one from Skadi" to the app, so leaving a tile out is always safe.

The run can be interrupted and started again: `index.tsv` in the output directory lists what is done.
upload_dem.py puts the result on R2 and keeps it within the free tier.
"""

import argparse
import concurrent.futures
import gzip
import os
import re
import struct
import sys
import time
import urllib.error
import urllib.request
import zlib
from typing import Callable, NamedTuple, Optional

import numpy as np

MAGIC = 0x4344454D
VERSION = 1
FULL_SIDE = 3601
COARSE_SIDE = 1201
HEADER = struct.Struct(">iii")

SKADI = "https://s3.amazonaws.com/elevation-tiles-prod/skadi"
USER_AGENT = "generate-dem/1"

# R2 gives 10 GB away. upload_dem.py sends nothing that would take the bucket past this.
LIMIT_BYTES = 9_800_000_000

NOTICE = """\
Compact elevation tiles for the Caelis app
==========================================

These files are a modified version of the Terrain Tiles by Tilezen, distributed through the AWS Open
Data programme (https://registry.opendata.aws/terrain-tiles/). MODIFIED: the heights were re-encoded
without loss (directory 1s) and resampled to every third post (directory 3s) for the Caelis app.
They are provided as they are, without warranty, and are not endorsed by any of the sources below.

Sources of the original data, as listed by Tilezen
(https://github.com/tilezen/joerd/blob/master/docs/attribution.md):

* ArcticDEM: DEM(s) were created from DigitalGlobe, Inc., imagery and funded under National Science
  Foundation awards 1043681, 1559691, and 1542736.
* Australia: (c) Commonwealth of Australia (Geoscience Australia) 2017. CC BY 4.0,
  https://creativecommons.org/licenses/by/4.0/
* Austria: (c) offene Daten Oesterreichs - Digitales Gelaendemodell (DGM) Oesterreich. CC BY 3.0 AT,
  https://creativecommons.org/licenses/by/3.0/at/
* Canada: contains information licensed under the Open Government Licence - Canada,
  https://open.canada.ca/en/open-government-licence-canada
* Europe: produced using Copernicus data and information funded by the European Union - EU-DEM layers.
* ETOPO1: U.S. National Oceanic and Atmospheric Administration.
* Mexico: Source: INEGI, Continental relief, 2016.
* New Zealand: Copyright 2011 Crown copyright (c) Land Information New Zealand and the New Zealand
  Government. CC BY, https://creativecommons.org/licenses/by/4.0/
* Norway: (c) Kartverket. CC BY 4.0, https://creativecommons.org/licenses/by/4.0/
* United Kingdom: (c) Environment Agency copyright and/or database right 2015. All rights reserved.
  Open Government Licence v3.0,
  https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/
* United States: 3DEP (formerly NED), GMTED2010 and SRTM courtesy of the U.S. Geological Survey. These
  parts are works of the United States Government and not subject to copyright (17 U.S.C. 403).
"""


class Row(NamedTuple):
    """One line of index.tsv. [status]: ok, larger (left to Skadi) or absent (Skadi has no such tile)."""

    name: str
    status: str
    skadi_bytes: int
    full_bytes: int
    coarse_bytes: int


def encode(grid: np.ndarray) -> bytes:
    side = grid.shape[0]
    if grid.shape != (side, side):
        raise ValueError(f"not a square grid: {grid.shape}")
    a = grid.astype(np.int32)
    predicted = np.zeros_like(a)
    predicted[0, 1:] = a[0, :-1]
    predicted[1:, 0] = a[:-1, 0]
    predicted[1:, 1:] = a[1:, :-1] + a[:-1, 1:] - a[:-1, :-1]
    residuals = (a - predicted).astype(np.int16)
    # mtime=0: the same tile has to give the same bytes, or every rebuild re-uploads the whole set.
    return HEADER.pack(MAGIC, VERSION, side) + gzip.compress(residuals.astype(">i2").tobytes(), 9, mtime=0)


def decode(data: bytes) -> np.ndarray:
    if len(data) < HEADER.size:
        raise ValueError("shorter than the header")
    magic, version, side = HEADER.unpack(data[: HEADER.size])
    if magic != MAGIC:
        raise ValueError(f"bad magic {magic:#x}")
    if version != VERSION:
        raise ValueError(f"unknown version {version}")
    if side < 2:
        raise ValueError(f"bad side {side}")
    try:
        payload = gzip.decompress(data[HEADER.size:])
    except (EOFError, OSError, zlib.error) as e:
        raise ValueError(f"damaged payload: {e}") from e
    if len(payload) != side * side * 2:
        raise ValueError(f"{len(payload)} bytes of residuals for a side of {side}")
    residuals = np.frombuffer(payload, ">i2").reshape(side, side).astype(np.int64)
    # The prediction undone is a running sum over rows and columns; int16 drops the wrapped bits.
    return residuals.cumsum(0).cumsum(1).astype(np.int16)


def tile_name(lat: int, lon: int) -> str:
    return f"{'N' if lat >= 0 else 'S'}{abs(lat):02d}{'E' if lon >= 0 else 'W'}{abs(lon):03d}"


def tile_names(bbox) -> list:
    south, west, north, east = bbox
    return [tile_name(lat, lon) for lat in range(south, north + 1) for lon in range(west, east + 1)]


def tile_path(out_dir: str, resolution: str, name: str) -> str:
    return os.path.join(out_dir, "v1", resolution, name[:3], name + ".dem")


def index_path(out_dir: str) -> str:
    return os.path.join(out_dir, "index.tsv")


def append_row(out_dir: str, row: Row) -> None:
    path = index_path(out_dir)
    torn = False
    if os.path.exists(path) and os.path.getsize(path) > 0:
        with open(path, "rb") as f:
            f.seek(-1, os.SEEK_END)
            torn = f.read(1) != b"\n"
    with open(path, "a", encoding="utf-8") as f:
        # A line cut off by a killed run must not swallow this one.
        f.write(("\n" if torn else "") + "\t".join(map(str, row)) + "\n")


def finished(out_dir: str) -> dict:
    """Rows of the index that still hold: their files are on disk with the recorded length."""
    rows = {}
    if not os.path.exists(index_path(out_dir)):
        return rows
    with open(index_path(out_dir), encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) != 5 or not all(p.isdigit() for p in parts[2:]):
                continue
            row = Row(parts[0], parts[1], *map(int, parts[2:]))
            if row.status == "ok" and not (
                _has_length(tile_path(out_dir, "1s", row.name), row.full_bytes)
                and _has_length(tile_path(out_dir, "3s", row.name), row.coarse_bytes)
            ):
                rows.pop(row.name, None)
                continue
            rows[row.name] = row
    return rows


def _has_length(path: str, length: int) -> bool:
    return os.path.isfile(path) and os.path.getsize(path) == length


def _write_verified(path: str, data: bytes, expected: np.ndarray) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    temporary = path + ".part"
    with open(temporary, "wb") as f:
        f.write(data)
    with open(temporary, "rb") as f:
        if not np.array_equal(decode(f.read()), expected):
            raise RuntimeError(f"{path} does not decode to its source")
    os.replace(temporary, path)


def download(name: str) -> Optional[bytes]:
    """The `.hgt.gz` of a tile, or None when Skadi has none."""
    request = urllib.request.Request(f"{SKADI}/{name[:3]}/{name}.hgt.gz", headers={"User-Agent": USER_AGENT})
    for attempt in range(6):
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                body = response.read()
                expected = response.headers.get("Content-Length")
                if expected is not None and len(body) != int(expected):
                    raise OSError(f"{len(body)} of {expected} bytes")
                return body
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            if e.code < 500 and e.code != 429:
                raise
            error = e
        except OSError as e:
            error = e
        time.sleep(2 ** attempt)
    raise RuntimeError(f"{name}: {error}")


def process_tile(out_dir: str, name: str, fetch: Callable[[str], Optional[bytes]] = download) -> Row:
    raw = fetch(name)
    if raw is None:
        return Row(name, "absent", 0, 0, 0)
    samples = np.frombuffer(gzip.decompress(raw), ">i2")
    if samples.size != FULL_SIDE * FULL_SIDE:
        raise ValueError(f"{name}: {samples.size} posts, expected {FULL_SIDE} x {FULL_SIDE}")
    grid = samples.reshape(FULL_SIDE, FULL_SIDE).astype(np.int16)

    full = encode(grid)
    if len(full) >= len(raw):
        return Row(name, "larger", len(raw), 0, 0)
    coarse_grid = grid[::3, ::3]
    coarse = encode(coarse_grid)
    _write_verified(tile_path(out_dir, "1s", name), full, grid)
    _write_verified(tile_path(out_dir, "3s", name), coarse, coarse_grid)
    return Row(name, "ok", len(raw), len(full), len(coarse))


def bbox(text: str):
    """The type of a `south,west,north,east` argument."""
    if not re.fullmatch(r"-?\d+(,-?\d+){3}", text):
        raise argparse.ArgumentTypeError("expected south,west,north,east in whole degrees")
    south, west, north, east = map(int, text.split(","))
    if not (-90 <= south <= north <= 89 and -180 <= west <= east <= 179):
        raise argparse.ArgumentTypeError("corners out of range or swapped")
    return south, west, north, east


def main() -> int:
    parser = argparse.ArgumentParser(description="Build the compact elevation tiles.")
    parser.add_argument("out_dir")
    parser.add_argument("--bbox", type=bbox, required=True, help="south,west,north,east, both ends included")
    parser.add_argument("--jobs", type=int, default=os.cpu_count())
    args = parser.parse_args()

    os.makedirs(args.out_dir, exist_ok=True)
    with open(os.path.join(args.out_dir, "NOTICE.txt"), "w", encoding="utf-8") as f:
        f.write(NOTICE)

    names = tile_names(args.bbox)
    done = finished(args.out_dir)
    todo = [n for n in names if n not in done]
    print(f"{len(names)} tiles, {len(names) - len(todo)} already done", flush=True)

    failed = []
    with concurrent.futures.ProcessPoolExecutor(args.jobs) as pool:
        futures = {pool.submit(process_tile, args.out_dir, n): n for n in todo}
        for count, future in enumerate(concurrent.futures.as_completed(futures), 1):
            try:
                append_row(args.out_dir, future.result())
            except Exception as e:  # one bad tile must not lose the rest of an hours-long run
                failed.append(futures[future])
                print(f"FAILED {futures[future]}: {e}", file=sys.stderr, flush=True)
            if count % 50 == 0:
                print(f"{count}/{len(todo)}", flush=True)

    rows = [r for n, r in finished(args.out_dir).items() if n in set(names)]
    written = [r for r in rows if r.status == "ok"]
    full = sum(r.full_bytes for r in written)
    coarse = sum(r.coarse_bytes for r in written)
    print(f"written {len(written)} tiles: 1s {full:,} B + 3s {coarse:,} B = {full + coarse:,} B; "
          f"Skadi {sum(r.skadi_bytes for r in written):,} B")
    print(f"left to Skadi: {sum(r.status == 'larger' for r in rows)}, "
          f"absent there: {sum(r.status == 'absent' for r in rows)}, failed: {len(failed)}")
    if full + coarse > LIMIT_BYTES:
        print(f"{full + coarse - LIMIT_BYTES:,} B over the limit of {LIMIT_BYTES:,} B: upload_dem.py will refuse "
              "this set unless some of it is left out with --exclude")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
