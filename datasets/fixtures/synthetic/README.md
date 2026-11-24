# Synthetic fixtures (NOT real data)

`dblp-articles.xml` is a SYNTHETIC test fixture written by dataset-engineer in Phase 3 repair-02 (human decision). It is not DBLP data and must never be counted as, mixed into, or reported as part of any real dataset.

- 7 `<article>` records with journal, volume, number, pages and `ee` DOI links. One record (`Article07`) has 22 authors; one has no pages; one has a single author; one carries a non-DOI `ee`.
- Keys start with `synthetic/journals/test/`. Names are `Synthetic Author A01` ... `B22`. The one `orcid` attribute is the all-zero placeholder `0000-0000-0000-0000`, not a real iD.
- DOIs use the conventional example prefix `10.5555` with suffix `synthetic.NNNN` (`10.5555/synthetic.0001` ...). They are not registered works.
- Why: the real bounded DBLP sample holds only `inproceedings` (the first 256 MiB of the live file hold 7 article records), so journal-article parsing needs a stand-in.
- Structure: same DOCTYPE and root as DBLP, with `SYSTEM "../../samples/dblp/dblp.dtd"` (the real DTD is not duplicated).
- Validate: `cd datasets/fixtures/synthetic && xmllint --noout --valid dblp-articles.xml` (DTD-valid). `validate-manifest.sh` checks it separately and never adds it to real totals.
- Listed under the `fixtures` section of `datasets/dataset-manifest.yaml` with its checksum, not under `datasets[]`, and not in `datasets/checksums.sha256` (which covers only `samples/`).
