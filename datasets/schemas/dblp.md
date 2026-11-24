# DBLP sample schema notes

Files: `datasets/samples/dblp/dblp-sample.xml` (402 records, ISO-8859-1), `dblp.dtd` (needed for character entities), `selection-report.json`, `remote-headers.txt` (HTTP response headers of `dblp.xml.gz` observed live, 2026-11-24).

Venue concentration: 375 of 402 records (93.3%) are SIGIR (`conf/sigir/`), because the selection seeds are IR authors. Do not treat the sample as venue-representative.

Provenance note on `selection-report.json` (F13): the committed file was edited by hand in repair-01, not emitted verbatim by `select_dblp_sample.py`. The fields `distinct_authors` (871) and `distinct_authors_before_tier2` (808) were added or corrected by hand. Verified afterwards by recount on `dblp-sample.xml`: 871 distinct author strings in all 402 records; 808 distinct author strings after excluding the two tier-2 records (`conf/isscc/JiaoHJSHYLCCLHY20`, `conf/isscc/ParkLPPLPHPYLLL22`). The current script emits both fields itself, so a rebuild reproduces them. Its sha256 is in the manifest and `checksums.sha256`.

Synthetic journal-article stand-in: `datasets/fixtures/synthetic/dblp-articles.xml` (not real data, not part of the sample; see `datasets/fixtures/synthetic/README.md`).
Document shape (exactly as published): `<?xml version="1.0" encoding="ISO-8859-1"?>`, `<!DOCTYPE dblp SYSTEM "dblp.dtd">`, root `<dblp>`, then one record element per publication. Parse with the DTD loaded (for example `xmllint --noout --loaddtd`) or entities such as `&uuml;` and `&eacute;` fail.

## Record element (`inproceedings`; `article` has the same shape with `journal`, `volume`, `number` instead of `booktitle`)

| Field | Occurrence in sample | Notes |
|---|---|---|
| `@key` | 402/402, never null | DBLP key, unique. Example `conf/aaai/BaiSLXTX0021`. First path segment is the type (`conf`, `journals`), second the venue stream |
| `@mdate` | 402/402 | Last modification date `YYYY-MM-DD`, example `2023-09-30` |
| `author` (repeated) | 2022 elements, 871 distinct strings; at least 1 per record | Document order is author order. Optional attribute `orcid` on 1038 elements (499 distinct iDs). Text is HTML-entity encoded (`Bj&ouml;rn`) |
| `title` | 402/402 | Ends with a full stop in DBLP. May contain entities |
| `pages` | 401/402 | Free text such as `12526-12534`; can be a single page or missing |
| `year` | 402/402 | 4 digits; this sample covers 2019-2024 |
| `booktitle` | 402/402 (inproceedings) | Venue short name: `SIGIR` 375, `AAAI` 13, `JCDL` 9, `ISSCC` 2, `IJCNN` 1, `CHI Extended Abstracts` 1, `DialDoc@ACL` 1 |
| `ee` (repeated) | 511 elements; every record has at least one DOI link | URL, `https://doi.org/10.xxxx/...`; optional `type="oa"` (15). Example `https://doi.org/10.1609/aaai.v35i14.17485` |
| `crossref` | 402/402 | Key of the proceedings record, example `conf/aaai/2021` (not a Crossref DOI) |
| `url` | 402/402 | Relative dblp page, example `db/conf/aaai/aaai2021.html#BaiSLXTX0021` |

## Identifiers
- DBLP key: `conf/<stream>/<AuthorInitialsYY>` pattern, case-sensitive, example `conf/isscc/JiaoHJSHYLCCLHY20`.
- DOI: from `ee` text after `https://doi.org/`. Case-insensitive; lower-case before joining (the sample DOI list is lower-cased).
- ORCID: 16 characters `0000-0002-8933-647X` (last character may be `X`), only in the `orcid` attribute of `author`.

## Quirks
- Homonym suffix: dblp disambiguates same-named people with a four-digit suffix, example `He Bai 0002`, `Peng Shi 0010`, `Yuqing Xie 0001`. The suffix is part of the string, is not a person identifier outside dblp, and must be stripped for name comparison but kept for dblp-internal identity.
- Character entities: names and titles use named entities from the DTD (`&uuml;`, `&eacute;`, ...). Decode before normalising.
- Records can be glued together without newline in the full file (`</incollection><incollection ...`); the sample has one record per element block.
- Author order is the published order; the sample's largest team is 33 authors (`conf/isscc/JiaoHJSHYLCCLHY20`).
- `year` is the proceedings year, which can differ from the DOI registration year in Crossref/OpenAlex.
- No abstracts, no affiliations, no citations.

## Linkage keys
`@key` (internal), DOI from `ee` (to Crossref and OpenAlex), `author/@orcid` (to ORCID, OpenAlex, Crossref), normalised `title` + `year` + first author (fallback).
