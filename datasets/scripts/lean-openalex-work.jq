def inst: {id, ror, display_name, country_code, type};
{id, doi, title, display_name, publication_year, publication_date, type, language, cited_by_count, updated_date,
 ids: ((.ids // {}) | {doi}),
 open_access: ((.open_access // {}) | {is_oa, oa_status, oa_url}),
 primary_location: (.primary_location | if . == null then null else {landing_page_url, source: (.source | if . == null then null else {id, display_name, type} end)} end),
 primary_topic: (.primary_topic | if . == null then null else {id, display_name, score} end),
 topics: [(.topics // [])[] | {id, display_name, score}],
 authorships: [(.authorships // [])[] | {author_position, raw_author_name, raw_orcid, raw_affiliation_strings, is_corresponding,
   author: ((.author // {}) | {id, display_name, orcid}),
   institutions: [(.institutions // [])[] | inst]}]}
