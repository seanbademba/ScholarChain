def inst: {id, ror, display_name, country_code, type};
{id, orcid, display_name, works_count, cited_by_count, updated_date,
 last_known_institutions: [(.last_known_institutions // [])[] | inst],
 affiliations: [(.affiliations // [])[] | {institution: ((.institution // {}) | inst), years}]}
