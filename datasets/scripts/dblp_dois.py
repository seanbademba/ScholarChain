#!/usr/bin/env python3
"""List DOIs of the DBLP sample for enrichment: python3 -I dblp_dois.py SAMPLE_XML CAP

Output: TSV  doi<TAB>dblp_key<TAB>n_authors  (DOI lower-cased, one per record, first DOI <ee>).
Order (deterministic): records with >= 20 authors first, then records having a seed author,
then the remaining records; each group by DBLP key. Truncated to CAP lines.
"""
import re, sys

SEEDS = ["Maarten de Rijke", "Jimmy Lin", "Guido Zuccon"]
txt = open(sys.argv[1], 'rb').read().decode('latin-1')
cap = int(sys.argv[2])
rows = []
for m in re.finditer(r'<(article|inproceedings)\b[^>]*>.*?</\1>', txt, re.S):
    rec = m.group(0)
    key = re.search(r'key="([^"]+)"', rec).group(1)
    authors = re.findall(r'<author[^>]*>(.*?)</author>', rec)
    d = re.search(r'<ee[^>]*>https?://(?:dx\.)?doi\.org/(10\.[^<]+)</ee>', rec)
    if not d:
        continue
    grp = 0 if len(authors) >= 20 else (1 if any(a in SEEDS for a in authors) else 2)
    rows.append((grp, key, d.group(1).lower(), len(authors)))
rows.sort()
seen = set()
n = 0
for grp, key, doi, na in rows:
    if doi in seen:
        continue
    seen.add(doi)
    print('%s\t%s\t%d' % (doi, key, na))
    n += 1
    if n >= cap:
        break
