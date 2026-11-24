# ORCID sample schema notes

## What is committed and what is not (repair-02, human decision)

Committed under `datasets/samples/orcid/`: `orcid-ids.txt` (100 ORCID iDs, one per line, sorted, `LC_ALL=C`) and `fetch-log.tsv` (`orcid<TAB>http_status`, all 200; no personal fields). The named records are NOT committed. `fetch_orcid.sh` writes them only to the local cache outside the repository: `$SCHOLARCHAIN_DATASET_CACHE/orcid-records.jsonl` (default `$TMPDIR/scholarchain-dataset-cache/`). Regenerate with `bash datasets/scripts/fetch_orcid.sh --force` (needs the OpenAlex and Crossref samples; about 1 request per second).

The field table below describes the cached projection (one JSON object per line, the schema is stable, measured on the 2026-11-24 fetch of 100 records). It is a minimised projection of `GET https://pub.orcid.org/v3.0/{orcid}/record` (Accept: application/json, anonymous). This is personal data: see the privacy note in `dataset-manifest.yaml`. Kept: iD, names, employment/education organisations, work summaries. Dropped: emails, addresses, researcher URLs, keywords, other identifiers, funding, peer reviews.

## Fields (cached projection, not committed)
| Field | Presence | Notes |
|---|---|---|
| `orcid` | 100/100 | Bare iD `0009-0004-8607-5819`; 4 groups of 4, final character may be `X` (checksum). Matches `^[0-9]{4}-[0-9]{4}-[0-9]{4}-[0-9]{3}[0-9X]$` |
| `last_modified` | 100/100 | Epoch milliseconds (`history.last-modified-date.value`) |
| `given_names` | nullable | |
| `family_name` | null in 2 of 100 | |
| `credit_name` | non-null in 10 of 100 | Name the holder prefers to publish under |
| `employments[]` | non-empty in 56 of 100 | `org`, `country` (ISO 2-letter), `org_id` (`{disambiguated-organization-identifier, disambiguation-source}`, example ROR `https://ror.org/01yqg2h08`), `role`, `start_year`, `end_year` (nulls common) |
| `educations[]` | non-empty in 40 of 100 | `org`, `country`, `org_id` |
| `works_total` | 100/100 | Public works groups on the record; 72 of 100 are non-zero |
| `works[]` | up to 20 per record | `title`, `year` (string, nullable), `external_ids[]` of `{type, value}` where type is `doi`, `arxiv`, `eid`, ... |

## Quirks
- Visibility is chosen by the holder: absent employment or works means not public, not nonexistent.
- DOI values in `external_ids` are as typed by the holder or the source: normalise (lower-case, strip `https://doi.org/`) before joining. 28 DOIs in the sample's works match DOIs in the DBLP sample.
- Names are free text in the holder's script; no particular order convention.
- Ownership of a work is asserted by the holder or a trusted source; not proof of authorship.
- A record can be deactivated or deleted later; re-fetch may return 404 or 409.

## Linkage keys
`orcid` (to DBLP `author/@orcid`, OpenAlex `author.orcid`/`raw_orcid`, Crossref `author[].ORCID` URL form), DOI in `works[].external_ids`, name and organisation as weak fallback evidence.
