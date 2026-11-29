#!/usr/bin/env python3
"""Deterministic DBLP sample selection from a byte-range prefix of dblp.xml.gz.

Run with:  python3 -I select_dblp_sample.py PREFIX_GZ OUT_DIR [--cap N] [--extra-seeds K]

Selection rule (also recorded in dataset-manifest.yaml):
  universe  = <article>/<inproceedings> records in the prefix with year in [YEAR_MIN, YEAR_MAX]
              and at least one <ee> DOI link (doi.org/10.*)
  seeds     = SEEDS (exact DBLP author strings, including homonym suffix); with --extra-seeds K
              (default 0, the original behaviour) the K most prolific universe authors of
              VENUE_PREFIX records (record count descending, then author string) are appended
  tier 0    = universe records having a seed author
  tier 1    = universe records having an author who coauthored a tier-0 record, ordered by
              (key prefix VENUE_PREFIX first, then DBLP key), added until CAP - ARTICLE_RESERVE
              records; then the remaining slots, <article> records first (the first 64 MiB of
              dblp.xml.gz holds no qualifying journal articles, so these are inproceedings)
  tier 2    = the largest-team (>= MIN_BIG authors) universe records (any venue) that share
              at least one author with the selected set, added beyond CAP (at most BIG_N records)
Records are copied byte-for-byte (ISO-8859-1, character entities untouched).
Stdlib only. Streams the gzip prefix; a truncated final member is expected and tolerated.
"""
import json, re, sys, zlib, hashlib, collections

SEEDS = ["Maarten de Rijke", "Jimmy Lin", "Guido Zuccon"]
YEAR_MIN, YEAR_MAX = 2019, 2024
VENUE_PREFIX = "conf/sigir/"
MIN_BIG, BIG_N = 20, 2
CAP = 400
ARTICLE_RESERVE = 60
MAX_CAP = 2000          # hard bound on --cap
MAX_EXTRA_SEEDS = 50    # hard bound on --extra-seeds

REC = re.compile(r'<(article|inproceedings)\b[^>]*>.*?</\1>', re.S)


def read_prefix(path):
    d = zlib.decompressobj(31)
    out = []
    with open(path, 'rb') as f:
        while True:
            c = f.read(1 << 20)
            if not c:
                break
            try:
                out.append(d.decompress(c))
            except zlib.error:
                break
    return b''.join(out).decode('latin-1')


def info(rec):
    key = re.search(r'key="([^"]+)"', rec).group(1)
    y = re.search(r'<year>(\d+)</year>', rec)
    authors = re.findall(r'<author[^>]*>(.*?)</author>', rec)
    return key, int(y.group(1)) if y else 0, authors


def main():
    args = sys.argv[1:]
    cap = CAP
    extra = 0
    if '--cap' in args:
        i = args.index('--cap'); cap = int(args[i + 1]); del args[i:i + 2]
    if '--extra-seeds' in args:
        i = args.index('--extra-seeds'); extra = int(args[i + 1]); del args[i:i + 2]
    if not (1 <= cap <= MAX_CAP) or not (0 <= extra <= MAX_EXTRA_SEEDS):
        sys.exit('bounds: 1 <= --cap <= %d, 0 <= --extra-seeds <= %d' % (MAX_CAP, MAX_EXTRA_SEEDS))
    prefix, outdir = args
    txt = read_prefix(prefix)
    universe = []
    for m in REC.finditer(txt):
        rec = m.group(0)
        if 'doi.org/10.' not in rec:
            continue
        key, year, authors = info(rec)
        if YEAR_MIN <= year <= YEAR_MAX and authors:
            universe.append((key, year, authors, rec))
    universe.sort(key=lambda x: x[0])
    seeds = list(SEEDS)
    if extra:
        prolific = collections.Counter(a for key, _, authors, _ in universe
                                       if key.startswith(VENUE_PREFIX) for a in authors)
        ranked = sorted((a for a in prolific if a not in seeds), key=lambda a: (-prolific[a], a))
        seeds += ranked[:extra]
    chosen = {}
    for key, year, authors, rec in universe:
        if any(a in seeds for a in authors):
            chosen[key] = (year, authors, rec)
    tier0 = len(chosen)
    co = {a for _, (_, authors, _) in chosen.items() for a in authors}
    # tier 1 order: VENUE_PREFIX records first, then every other venue, each by DBLP key
    tier1_order = sorted(universe, key=lambda x: (not x[0].startswith(VENUE_PREFIX), x[0]))
    # first ARTICLE_RESERVE slots of the cap are held back for journal articles (rec starts <article)
    for key, year, authors, rec in tier1_order:
        if len(chosen) >= cap - ARTICLE_RESERVE:
            break
        if key not in chosen and any(a in co for a in authors):
            chosen[key] = (year, authors, rec)
    # second pass fills to CAP, journal articles first, then the remaining records
    second = sorted(universe, key=lambda x: (not x[3].startswith('<article'),
                                             not x[0].startswith(VENUE_PREFIX), x[0]))
    for key, year, authors, rec in second:
        if len(chosen) >= cap:
            break
        if key not in chosen and any(a in co for a in authors):
            chosen[key] = (year, authors, rec)
    tier1 = len(chosen) - tier0
    people = {a for _, (_, authors, _) in chosen.items() for a in authors}
    big = [(len(authors), key, year, authors, rec) for key, year, authors, rec in universe
           if len(authors) >= MIN_BIG and key not in chosen
           and any(a in people for a in authors)]
    big.sort(key=lambda x: (-x[0], x[1]))
    for n, key, year, authors, rec in big[:BIG_N]:
        chosen[key] = (year, authors, rec)
    tier2 = len(chosen) - tier0 - tier1
    people_final = {a for _, (_, authors, _) in chosen.items() for a in authors}
    keys = sorted(chosen)
    body = ''.join(chosen[k][2] + '\n' for k in keys)
    doc = ('<?xml version="1.0" encoding="ISO-8859-1"?>\n<!DOCTYPE dblp SYSTEM "dblp.dtd">\n<dblp>\n'
           + body + '</dblp>\n')
    with open(outdir + '/dblp-sample.xml', 'wb') as f:
        f.write(doc.encode('latin-1'))
    teams = [len(chosen[k][1]) for k in keys]
    report = {
        'prefix_sha256': hashlib.sha256(open(prefix, 'rb').read()).hexdigest(),
        'universe_records': len(universe), 'tier0': tier0, 'tier1': tier1, 'tier2': tier2,
        'records': len(keys), 'max_team': max(teams),
        'max_team_key': keys[teams.index(max(teams))], 'seeds': seeds,
        'distinct_authors': len(people_final),
        'distinct_authors_before_tier2': len(people),
    }
    print(json.dumps(report, indent=1))


if __name__ == '__main__':
    main()
