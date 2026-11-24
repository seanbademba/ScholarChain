# OpenAlex sample schema notes

Files: `datasets/samples/openalex/works.jsonl` (150 works), `authors.jsonl` (300 authors), `fetch-log.tsv`, `authors-fetch-log.tsv` (all HTTP 200). One JSON object per line, as returned by `GET /works/doi:{doi}` and `GET /authors/{id}`, minus trimmed fields.
Trimmed from works: `abstract_inverted_index`, `related_works`, `counts_by_year`, `concepts`, `locations`, `keywords`. Trimmed from authors: `counts_by_year`, `x_concepts`, `topic_share`, `topics`.

## Work fields
| Field | Notes |
|---|---|
| `id` | `https://openalex.org/W3016082253` (prefix W). Strip the URL prefix to get the key |
| `doi` | Full URL, lower case, `https://doi.org/10.1109/isscc19947.2020.9062984`. Nullable in general; always present here (works were fetched by DOI) |
| `title`, `display_name` | Same text |
| `publication_year`, `publication_date` | `2020`, `2020-02-01` |
| `type` | `conference-paper` etc. |
| `ids` | `openalex`, `doi`, sometimes `mag`, `pmid` |
| `authorships[]` | 801 in the sample, in author order. See below |
| `primary_location`, `best_oa_location`, `open_access` | Source and license |
| `primary_topic`, `topics[]` | Topic id, display_name, subfield, field, domain, score |
| `referenced_works[]` | List of OpenAlex work URLs (citation edges); `referenced_works_count` |
| `cited_by_count`, `fwci` | Counts, change over time |
| `institutions`, `countries_distinct_count` | Aggregates |

### authorships[] entry
`author_position` (first/middle/last), `author.id` (`https://openalex.org/A5100295734`), `author.display_name`, `author.orcid` (714 of 801 non-null; full URL), `raw_author_name` (string as supplied by the publisher), `raw_orcid` (261 of 801 non-null: ORCID given by the source), `institutions[]` (753 of 801 entries non-empty; `id`, `display_name`, `ror`, `country_code`, `type`), `raw_affiliation_strings[]`, `affiliations[]`, `countries`, `is_corresponding`.

## Author fields
`id` (A-prefixed), `display_name`, `full_name`, `display_name_alternatives[]`, `orcid` (251 of 300 non-null, full URL; 49 null), `ids` (`openalex`, `orcid`, `observed_orcids`), `works_count`, `cited_by_count`, `summary_stats` (h-index, i10, 2yr mean citedness), `last_known_institutions[]` (293 of 300 non-empty), `affiliations[]` (institution plus years), `raw_author_names[]`, `created_date`, `updated_date`.

## Quirks
- `raw_author_name` is the source string (`Yi-Jung Su`); `author.display_name` is OpenAlex's canonical form and can be reordered or expanded (`Su Yi-Jung`, `Jun Yi Derek He`). Keep both.
- `author.orcid` is OpenAlex's resolved iD for the author profile; `raw_orcid` is what the publisher supplied. They can disagree or be null independently.
- Author profiles are algorithmic and can merge distinct people or split one person; treat `author.id` as a candidate, not ground truth.
- All identifiers are URLs; compare by suffix (`W...`, `A...`, bare ORCID).
- Citation and count fields change daily; `updated_date` marks the retrieval version.

## Linkage keys
`doi` (to DBLP `ee`, Crossref `DOI`), `author.orcid` and `raw_orcid` (to ORCID, DBLP `author/@orcid`, Crossref), `id` (OpenAlex internal), title plus year as fallback.
