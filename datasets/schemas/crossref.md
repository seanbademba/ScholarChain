# Crossref sample schema notes

File: `datasets/samples/crossref/works.jsonl`, 150 lines, each line is the `message` object of `GET https://api.crossref.org/works/{doi}` with the `reference` array removed. `fetch-log.tsv` lists `doi<TAB>dblp_key<TAB>http_status` (all 200).

## Fields used downstream

| Field | Presence in sample | Notes |
|---|---|---|
| `DOI` | 150/150 | String as registered, example `10.1109/isscc19947.2020.9062984`. Compare lower-cased |
| `title` | 150/150 | Array of strings; use element 0 |
| `author` | 150/150 (array, 801 entries total) | Objects: `given`, `family`, `sequence` (`first`/`additional`), `affiliation` (array of `{name}`; 130 works have at least one), optional `ORCID`, `authenticated-orcid`, optional `suffix`; organisations use `name` instead of `given`/`family` |
| `author[].ORCID` | 49 works; 139 distinct iDs | Full URL form `https://orcid.org/0009-0003-2859-7136` (not the bare iD). Nullable (key absent) |
| `container-title` / `short-container-title` | arrays | Venue name; array may be empty |
| `issued` / `published` / `published-print` | `{"date-parts":[[2020,2]]}` | Year first, month and day optional; use `issued` |
| `type` | 150/150 | `proceedings-article` 137, `journal-article` 13 |
| `publisher`, `member`, `prefix` | present | Registrant |
| `page`, `volume`, `issue` | nullable | |
| `subject`, `license`, `link`, `relation` | optional | |
| `is-referenced-by-count`, `references-count`, `reference-count` | present | Counts; the reference list itself was dropped |

## Quirks
- `given` and `family` are separate; `family` can be absent (single-name authors), `given` can hold initials only. `sequence` gives author order.
- Author order and count may differ from DBLP and OpenAlex; do not join authors by position without checking counts.
- Affiliation strings are free text, sometimes comma-joined without spaces (`Alibaba,Sunnyvale,CA`).
- ORCID is self-asserted unless `authenticated-orcid` is true.
- `score` and `indexed` change between retrievals; ignore for checksums of semantics.

## Linkage keys
`DOI` (to DBLP `ee`, OpenAlex `doi`), `author[].ORCID` (to ORCID, OpenAlex, DBLP `author/@orcid`), title plus year as fallback.
