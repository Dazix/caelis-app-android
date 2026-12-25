#!/usr/bin/env python3
"""
Fetches the place names of the built-in map from Wikidata (CC0) and writes
`data_pipeline/basemap_place_names.tsv`, which `generate_basemap.py` reads. Runs on the maintainer's
machine, never in the app or the build; the TSV is committed so a rebuild of `basemap.bin` is reproducible
without the network and the names can be reviewed in a diff.

    <venv>/bin/python -I data_pipeline/fetch_basemap_names.py <natural_earth_dir> <empty_cache_dir> [--out PATH]

<natural_earth_dir> holds the verified Natural Earth zips (`generate_basemap.py` downloads them);
<empty_cache_dir> receives the raw SPARQL answers (one JSON per batch) so a re-run after an interruption
does not ask again; refuses a non-empty one unless --resume. Only Natural Earth's WIKIDATAID of each place
goes over the wire (a public Wikidata item number: no position, nothing about a user), in batched queries
to https://query.wikidata.org/sparql with the generic User-Agent below.

Columns: `qid`, `local`, then one per app language (`generate_basemap.NAME_LANGUAGES`).
  * the language columns are the item's label in that language, empty when it has none (Wikidata's own
    fallback chains are not used: an English label shown to a Czech reader is decided by the app);
  * `local` is the place's native label (P1705) or, without one, its label in the official language of
    its country (P17 -> P37 -> P424), whichever the item has; several of either: the first by language
    code, so the file does not change between two runs.
"""

import argparse
import json
import os
import sys
import time
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import generate_basemap as gb  # noqa: E402

ENDPOINT = "https://query.wikidata.org/sparql"
USER_AGENT = "caelis-data-pipeline/1.0"
BATCH = 150
PAUSE_SECONDS = 2.0


def wanted_ids(directory):
    """Every Wikidata item the generator will look up: both levels, at the default thresholds."""
    ids = set()
    for name, floor in (("ne_50m_populated_places", gb.DEFAULT_MIN_POP50),
                        ("ne_10m_populated_places", gb.DEFAULT_MIN_POP10)):
        for rec, _pop, _capital, _xy in gb.place_records(directory, name, floor):
            qid = str(rec.get("WIKIDATAID") or "")
            if qid.startswith("Q") and qid[1:].isdigit():
                ids.add(qid)
    return sorted(ids, key=lambda q: int(q[1:]))


def query_for(batch):
    values = " ".join("wd:" + q for q in batch)
    labels = "\n  ".join(
        f'OPTIONAL {{ ?item rdfs:label ?l_{lang} . FILTER(LANG(?l_{lang}) = "{lang}") }}' for lang in gb.NAME_LANGUAGES)
    columns = " ".join(f"(SAMPLE(?l_{lang}) AS ?{lang})" for lang in gb.NAME_LANGUAGES)
    return f"""SELECT ?item {columns}
  (GROUP_CONCAT(DISTINCT CONCAT(LANG(?nat), "=", STR(?nat)); separator="\\t") AS ?native)
  (GROUP_CONCAT(DISTINCT CONCAT(STR(?code), "=", STR(?off)); separator="\\t") AS ?official)
WHERE {{
  VALUES ?item {{ {values} }}
  {labels}
  OPTIONAL {{ ?item wdt:P1705 ?nat }}
  OPTIONAL {{
    ?item wdt:P17 ?country . ?country wdt:P37 ?language . ?language wdt:P424 ?code .
    ?item rdfs:label ?off . FILTER(LANG(?off) = STR(?code))
  }}
}} GROUP BY ?item"""


def ask(query):
    request = urllib.request.Request(
        ENDPOINT, data=urllib.parse.urlencode({"query": query}).encode(),
        headers={"User-Agent": USER_AGENT, "Accept": "application/sparql-results+json"})
    for attempt in range(5):
        try:
            with urllib.request.urlopen(request, timeout=180) as response:
                return response.read()
        except Exception as error:  # a 429 or a timeout: wait and try again, then give up loudly
            wait = 10 * (attempt + 1)
            print(f"  {error}; retrying in {wait} s", file=sys.stderr)
            time.sleep(wait)
    sys.exit("Wikidata did not answer")


def fetch(ids, cache_dir):
    rows = {}
    for start in range(0, len(ids), BATCH):
        batch = ids[start:start + BATCH]
        path = os.path.join(cache_dir, f"batch_{start // BATCH:04d}.json")
        if os.path.exists(path):
            with open(path, "rb") as f:
                blob = f.read()
        else:
            blob = ask(query_for(batch))
            with open(path, "wb") as f:
                f.write(blob)
            time.sleep(PAUSE_SECONDS)
        for binding in json.loads(blob)["results"]["bindings"]:
            rows[binding["item"]["value"].rsplit("/", 1)[1]] = binding
    return rows


def pairs(cell):
    """'cs=Praha\\tde=Prag' -> [('cs', 'Praha'), ('de', 'Prag')] sorted by language code."""
    out = []
    for part in cell.split("\t"):
        if "=" in part:
            code, text = part.split("=", 1)
            if code and text:
                out.append((code, text))
    return sorted(out)


def row_for(binding):
    value = lambda key: binding.get(key, {}).get("value", "").strip()  # noqa: E731
    native = pairs(value("native"))
    official = pairs(value("official"))
    local = native[0][1] if native else (official[0][1] if official else "")
    return [local] + [value(lang) for lang in gb.NAME_LANGUAGES]


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("natural_earth_dir")
    ap.add_argument("cache_dir")
    ap.add_argument("--out", default=gb.NAMES_TSV)
    ap.add_argument("--resume", action="store_true", help="cache_dir already holds answers of an earlier run")
    args = ap.parse_args(argv)
    if os.path.exists(args.cache_dir) and os.listdir(args.cache_dir) and not args.resume:
        sys.exit(f"{args.cache_dir} is not empty (use --resume to reuse its answers)")
    os.makedirs(args.cache_dir, exist_ok=True)
    ids = wanted_ids(args.natural_earth_dir)
    print(f"{len(ids)} Wikidata items")
    rows = fetch(ids, args.cache_dir)
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("# Place names of the built-in map: Wikidata labels, CC0. Written by fetch_basemap_names.py,\n")
        f.write("# read by generate_basemap.py. `local` is the native label (P1705) or the label in the country's\n")
        f.write("# official language; an empty cell means Wikidata has no label in that language.\n")
        f.write("\t".join(["qid", "local"] + list(gb.NAME_LANGUAGES)) + "\n")
        kept = 0
        for qid in ids:
            if qid not in rows:
                continue
            cells = row_for(rows[qid])
            if any("\t" in c or "\n" in c for c in cells):
                continue  # cannot happen in a label; a TSV cell never carries one
            if not any(cells):
                continue
            f.write("\t".join([qid] + cells) + "\n")
            kept += 1
    print(f"{args.out}: {kept} of {len(ids)} items have a label")


if __name__ == "__main__":
    main()
