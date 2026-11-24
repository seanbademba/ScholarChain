# Entity-resolution evaluation (policy er-policy-v1, policy file er-policy-file-v1)

LABELS: SILVER labels derived from ORCID evidence; human-reviewed gold labels PENDING. Positives: mention pairs with the same ORCID. Negatives: mention pairs
with different ORCIDs (same-name homonyms and variant names). Pairs come from the Hadoop
name blocks. Thresholds: accept 0.92, reject 0.35 (from
configuration). Policy file sha256 94bf07632e52eebcb27846b71fbaa20b240d3cb221653c8a642c306b9f95f745.

## 1. Headline: false-positive rates on the negatives (ORCID hidden from the features)
- orcid-differ-same-name: 32 negatives; accepted (false positives) 9 = 28.1%; rejected 13; unresolved 10; conflict 0
- orcid-differ-variant-name: 1030 negatives; accepted (false positives) 2 = 0.2%; rejected 961; unresolved 67; conflict 0
- all negatives: 1062; accepted (false positives) 11 = 1.0%

A false positive is a pair of DIFFERENT people (different ORCIDs) that the policy accepted
as the same person. These rates, not the aggregate precision below, measure the merge
risk. The negative sets are small (counts above), so each rate has a wide interval.

## 2. Confusion per category (ORCID hidden)
### orcid-differ-same-name
pairs 32; precision 0.000, recall undefined (on decided undefined), F1 undefined, abstention rate 0.313

| | accepted | rejected | unresolved | conflict |
| --- | --- | --- | --- | --- |
| true match | 0 | 0 | 0 | 0 |
| true non-match | 9 | 13 | 10 | 0 |

### orcid-differ-variant-name
pairs 1030; precision 0.000, recall undefined (on decided undefined), F1 undefined, abstention rate 0.065

| | accepted | rejected | unresolved | conflict |
| --- | --- | --- | --- | --- |
| true match | 0 | 0 | 0 | 0 |
| true non-match | 2 | 961 | 67 | 0 |

### orcid-equal
pairs 25700; precision 1.000, recall 0.127 (on decided 0.661), F1 0.225, abstention rate 0.808

| | accepted | rejected | unresolved | conflict |
| --- | --- | --- | --- | --- |
| true match | 3259 | 1671 | 20770 | 0 |
| true non-match | 0 | 0 | 0 | 0 |

## 3. Aggregate metrics (ORCID hidden)
pairs 26762; precision 0.997, recall 0.127 (on decided 0.661), F1 0.225, abstention rate 0.779

| | accepted | rejected | unresolved | conflict |
| --- | --- | --- | --- | --- |
| true match | 3259 | 1671 | 20770 | 0 |
| true non-match | 11 | 974 | 77 | 0 |

BASE-RATE CAVEAT: 96.0% of the silver pairs are positives. A policy that
accepted every pair would score precision 0.960 here, so a high precision
says little. Recall counts every rejected or unresolved true match as a miss. Precision is
"undefined" when nothing is accepted (it is not 0). The silver set is cross-source
same-person pairs of ORCID-carrying authors, not a sample of all candidate pairs.

## 4. Leakage disclosure
The rules, the weights, the 0.8 name-similarity cutoff and the `initialsCompatible` change
(first given name compared when token counts differ) were set or adjusted with the
ORCID-labeled silver data in view. Hiding ORCID from the features removes the decisive
evidence but NOT this design-time exposure. The figures above are therefore NOT a clean
held-out estimate. Only human gold labels on a split that was frozen before tuning can give
one (see the review queue and the gold evaluation path).

## 5. ORCID-visible run (NOT a quality estimate: the labels and the decisive evidence coincide)
pairs 26762; precision 1.000, recall 1.000 (on decided 1.000), F1 1.000, abstention rate 0.000

| | accepted | rejected | unresolved | conflict |
| --- | --- | --- | --- | --- |
| true match | 25700 | 0 | 0 | 0 |
| true non-match | 0 | 0 | 0 | 1062 |

## 6. Threshold sensitivity (ORCID hidden; hard rules and bounded pairs unchanged; the adjudicator abstains)
| accept | reject | accepted | precision | recall | abstention | false positives |
| --- | --- | --- | --- | --- | --- | --- |
| 0.80 | 0.10 | 4911 | 0.994 | 0.190 | 0.789 | 31 |
| 0.80 | 0.20 | 4911 | 0.994 | 0.190 | 0.760 | 31 |
| 0.80 | 0.35 | 4911 | 0.994 | 0.190 | 0.718 | 31 |
| 0.80 | 0.50 | 4911 | 0.994 | 0.190 | 0.643 | 31 |
| 0.85 | 0.10 | 4413 | 0.994 | 0.171 | 0.808 | 26 |
| 0.85 | 0.20 | 4413 | 0.994 | 0.171 | 0.778 | 26 |
| 0.85 | 0.35 | 4413 | 0.994 | 0.171 | 0.736 | 26 |
| 0.85 | 0.50 | 4413 | 0.994 | 0.171 | 0.662 | 26 |
| 0.90 | 0.10 | 3540 | 0.996 | 0.137 | 0.840 | 15 |
| 0.90 | 0.20 | 3540 | 0.996 | 0.137 | 0.811 | 15 |
| 0.90 | 0.35 | 3540 | 0.996 | 0.137 | 0.769 | 15 |
| 0.90 | 0.50 | 3540 | 0.996 | 0.137 | 0.695 | 15 |
| 0.92 | 0.10 | 3270 | 0.997 | 0.127 | 0.850 | 11 |
| 0.92 | 0.20 | 3270 | 0.997 | 0.127 | 0.821 | 11 |
| 0.92 | 0.35 | 3270 | 0.997 | 0.127 | 0.779 | 11 |
| 0.92 | 0.50 | 3270 | 0.997 | 0.127 | 0.705 | 11 |
| 0.95 | 0.10 | 2774 | 0.996 | 0.108 | 0.869 | 10 |
| 0.95 | 0.20 | 2774 | 0.996 | 0.108 | 0.840 | 10 |
| 0.95 | 0.35 | 2774 | 0.996 | 0.108 | 0.798 | 10 |
| 0.95 | 0.50 | 2774 | 0.996 | 0.108 | 0.723 | 10 |
| 0.98 | 0.10 | 2064 | 0.996 | 0.080 | 0.895 | 8 |
| 0.98 | 0.20 | 2064 | 0.996 | 0.080 | 0.866 | 8 |
| 0.98 | 0.35 | 2064 | 0.996 | 0.080 | 0.824 | 8 |
| 0.98 | 0.50 | 2064 | 0.996 | 0.080 | 0.750 | 8 |

## 7. Metrics by match path
### ORCID hidden
| path | pairs | TP | FP | rejected | unresolved | conflict | precision |
| --- | --- | --- | --- | --- | --- | --- | --- |
| adjudication (llm_abstained) | 284 | 0 | 0 | 0 | 284 | 0 | undefined |
| bounded-candidate-cap | 12774 | 0 | 0 | 0 | 12774 | 0 | undefined |
| hard-rule | 249 | 0 | 0 | 249 | 0 | 0 | undefined |
| score | 5666 | 3259 | 11 | 2396 | 0 | 0 | 0.997 |
| score (llm_unavailable: budget exhausted) | 7789 | 0 | 0 | 0 | 7789 | 0 | undefined |

### ORCID visible (production)
| path | pairs | TP | FP | rejected | unresolved | conflict | precision |
| --- | --- | --- | --- | --- | --- | --- | --- |
| exact-id | 25700 | 25700 | 0 | 0 | 0 | 0 | 1.000 |
| hard-rule | 1062 | 0 | 0 | 0 | 0 | 1062 | undefined |

The adjudication path only abstains (offline adjudicator). LLM-adjudicated accuracy cannot be measured without a real model adapter.

## 8. Work resolution (proxy)
PROXY (not human-labeled; DOI-derived silver). Positives: 450 DOI-linked work
pairs. Negatives: 300 hardest same-year different-DOI work pairs of another
source. Rule under test: title similarity >= 0.9 and year gap <= 1
(DOI hidden).

TP 416, FP 0, FN 34; precision 1.000, recall 0.924.
The shipped work rule (exact DOI plus year and author gates) accepts all DOI-verified
pairs by construction, so this proxy only shows how far DOI-free evidence would get.

## 9. Calibration of the held-out score (score-decided pairs only)
- [0.0, 0.1): 933 pairs, observed match rate 0.468
- [0.1, 0.2): 10695 pairs, observed match rate 0.984
- [0.2, 0.3): 1439 pairs, observed match rate 0.961
- [0.3, 0.4): 2736 pairs, observed match rate 0.994
- [0.4, 0.5): 758 pairs, observed match rate 0.992
- [0.5, 0.6): 2686 pairs, observed match rate 0.998
- [0.6, 0.7): 1693 pairs, observed match rate 0.992
- [0.7, 0.8): 661 pairs, observed match rate 0.979
- [0.8, 0.9): 1372 pairs, observed match rate 0.988
- [0.9, 1.0): 3540 pairs, observed match rate 0.996

## 10. Error analysis (held-out)
### False positives (accepted, true non-match): 11
- liang wang | liang wang [orcid-differ-same-name] accepted conf 1.000 reasons name_exact,coauthor_overlap,shared_coauthor,linked_work_position,score_above_accept candidate mcand:v1:ca7ae9339ca01665b71d725a7b72f48f86a738f1f9c5d460c4084db893e9e7cb
- liang wang | liang wang [orcid-differ-same-name] accepted conf 1.000 reasons name_exact,coauthor_overlap,shared_coauthor,linked_work_position,score_above_accept candidate mcand:v1:3d30b52b39377f8a1c474034211c9d6c94380cdb81692b9cc5dd445e886b5aef
- ana lucic | ana lucic [orcid-differ-same-name] accepted conf 1.000 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,linked_work_position,score_above_accept candidate mcand:v1:2614a3d5da6ed8f9f126a239660ac6a41323a2b518c663a53a343a124d6b71f1
- min zhang | min zhang [orcid-differ-same-name] accepted conf 0.997 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,venue_overlap,institution_equal,score_above_accept candidate mcand:v1:8fb77556a5b68e1f826ac5eeae79a2067f36054c3201251f9e30811a52ebd596
- min zhang | min zhang [orcid-differ-same-name] accepted conf 0.996 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,venue_overlap,institution_equal,score_above_accept candidate mcand:v1:f20ac7470de05995e8b4c88a3f15bce21e63ac9f86f43de94f0a5972d4fb597d
- wei chen | wei chen [orcid-differ-same-name] accepted conf 0.992 reasons name_exact,coauthor_overlap,shared_coauthor,score_above_accept candidate mcand:v1:fe87ee79080b8e65786793d8767df4eded0ea267d28a668a9c8d1fdcc8665d3d
- wei chen | wei chen [orcid-differ-same-name] accepted conf 0.990 reasons name_exact,coauthor_overlap,shared_coauthor,score_above_accept candidate mcand:v1:ad140c7c843555376aaed2ec1ccee5ea6dd5f8f2e79cfebd714d6e382e95eb04
- wei chen | wei chen [orcid-differ-same-name] accepted conf 0.983 reasons name_exact,coauthor_overlap,shared_coauthor,institution_differs,score_above_accept candidate mcand:v1:317eb82fd19a15a00ce596824c4f92fd5cfa6a033bccb6ea97ba6b826d511255
- shuyi wang | shuai wang [orcid-differ-variant-name] accepted conf 0.979 reasons name_similar,large_block,coauthor_overlap,shared_coauthor,venue_overlap,institution_equal,score_above_accept candidate mcand:v1:629a89586bf73776fe305af0b82fade05817face5591f4e6d95a197770bdf2dc
- ana lucic | ana lucic [orcid-differ-same-name] accepted conf 0.973 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,score_above_accept candidate mcand:v1:c779593613a9c05a32ae387261be82476d13ceb573f8998f2ff3949dd15984a5
- yiqun liu | yu an liu [orcid-differ-variant-name] accepted conf 0.928 reasons large_block,coauthor_overlap,shared_coauthor,venue_overlap,institution_differs,score_above_accept candidate mcand:v1:74a31d979a9b62a5cb107237c4f1250f010c1e0ebc24c83df0d2b18a9839a5de
### False negatives (rejected, true match): 1671
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:00225d50fbbfca290772819c3a95b0d84febf7563f1eed00fcdfb9aa571aa60f
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:0173ade914a477eb0e435ffec46119a14a55a371f29a1b48ac76657fc8934d61
- maarten rijke | maarten de rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:017dacc24de75b5277aaf74dc32ae00c08e0c8f17a9cad409ff0495e161f34b9
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:07f1612e8e85c5ee354cc9d1faf5494abecf378da3361bbd26042e7025db3234
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:0bd661ed7367c56dcb1bdc39ca74c4b144282ee9151e7f227f01cd7e1a450a05
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:0eb69e75861de45bb812975562d4c2c9c0d387417db94ba92d654937993688a0
- maarten rijke | maarten de rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:0f7acc8d8261c89480b574f9d8edaa37206e03050b004f732bf0d2f827d7b6c0
- maarten rijke | maarten de rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:105182ff499a9f3384f81286b371e65cdc48af78d82026d44bf3eb0b831e4173
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:11921917d9b8e8d23c75359da84538c82069517b5e4bbeb2e8c8a01c51046f96
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:126a96228be110158605f9add251ed67ad29b40675dea6fee082e4883fcc1526
- maarten rijke | maarten de rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:148bcaa83302fbb3c5c84489a4263b77d5e7e96ce06d3ff9dfb38fc1a8cb1ff4
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:1cb20aab506b05e0a1c0fa0f1ba9ff6a33b72433497f038abcf2e1b5496bf185
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:213f4e8cd7f371632bcdcc0a02de030f8112123b54681278ae8752bcb0905b6f
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:239845cbf75aef2c83289ac94bcf89cfc4e5bf18f95afc40661d9dd2f208d8b5
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:2aca03026852b4d47c48c6e4c3e35ab753ea298de0a144ebc4dd4b78698cfb66
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:2c3b6a57ecec279d12279ab7eb3891d92fad8ae9e44216bdbcbeb3d16446f4b3
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:2c52201e344828128280bd4b744f25b4987ae2c7d34e274be9498a85243cf92d
- maarten rijke | maarten de rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:2d1d5c3520a07a175a7fe66f3ce69e488066ad3ba2a72b1434bdeac5ccec6d78
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:2d1db1e395a82109447ffc01a5c6eac13c5d88ba04edfe950dfb70dc3000b61f
- maarten de rijke | maarten rijke [orcid-equal] rejected conf 0.151 reasons initials_compatible,name_similar,large_block,institution_equal,score_below_reject candidate mcand:v1:2d5f07078748e5b3a65f08cbf01cd9e96e307e18ee8c8876d44d58d923ac95ee
### Highest-confidence unresolved true matches: 20770 unresolved in total
- shengyao zhuang | shengyao zhuang [orcid-equal] unresolved conf 0.920 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,score_borderline,llm_unavailable candidate mcand:v1:606b843aa0b547d12095575d5fb5f3dd641c260100b0a25dda155d259523ddd7
- shengyao zhuang | shengyao zhuang [orcid-equal] unresolved conf 0.920 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,score_borderline,llm_unavailable candidate mcand:v1:d0da895843f0ece86ee28c77ec7f7ce38d753e9d3edf036a1d73a35789069531
- shengyao zhuang | shengyao zhuang [orcid-equal] unresolved conf 0.920 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,score_borderline,llm_unavailable candidate mcand:v1:f8b011af47b27f811d6cafc3566f3727511cc31ea09182372275682c3ac43487
- zhumin chen | zhumin chen [orcid-equal] unresolved conf 0.920 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,score_borderline,llm_abstained candidate mcand:v1:04ee675bf78aca00961bf8eeadccb8a73c6f2a587ca5fedacb6068e77056e50c
- zhumin chen | zhumin chen [orcid-equal] unresolved conf 0.920 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,score_borderline,llm_unavailable candidate mcand:v1:20e53587a3591620c4f75a9322002d1a39e1b3252aebadf7e8c9d178989ac2d8
- jiaxin mao | jiaxin mao [orcid-equal] unresolved conf 0.920 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,venue_overlap,institution_differs,score_borderline,llm_unavailable candidate mcand:v1:4279d1e20c31b952ed0081021ff2a826f89e1095169c6173710ee41628546278
- paul thomas | paul thomas [orcid-equal] unresolved conf 0.920 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,venue_overlap,score_borderline,llm_unavailable candidate mcand:v1:cdff7acc87f5ad9d3592486768dd2e093353e3a3cbf1ed38bffe613080983c7d
- zhaochun ren | zhaochun ren [orcid-equal] unresolved conf 0.919 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,score_borderline,llm_unavailable candidate mcand:v1:43016e04a2127bdea2ac27c310d5e6f4e46f55f515906786ef53b59ece218790
- zhaochun ren | zhaochun ren [orcid-equal] unresolved conf 0.919 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,score_borderline,llm_unavailable candidate mcand:v1:4f61408b648e3deebb8f483923b0c4b0c496dd8b215ef9693db57ad49fee4b47
- zhaochun ren | zhaochun ren [orcid-equal] unresolved conf 0.919 reasons name_exact,large_block,coauthor_overlap,shared_coauthor,institution_differs,score_borderline,llm_unavailable candidate mcand:v1:75aaf3af594240a61ddeb4dc1b7c56ef6db654639583434fc4b58d3dae3078db

## 11. Review queue
210 pairs for human labeling, strata: backfill mention pair 9; cross-source mention pair 30; false-negative (held-out) 20; false-positive (held-out) 11; high-confidence abstention 25; homonym-risk name block 30; name variant 30; same-source mention pair 30; work-to-work (DOI) 25.
Labels are blank: no label is filled by the system.

## 12. Limits
- The candidate cap (`er.max-candidates-per-record`) is applied per side: a pair is kept
  when either mention keeps it in its top-N, so a mention can end with more than N pairs.
  Dropped pairs stay unresolved (`candidate_cap_exceeded`) and are counted per block.
- Everything runs in memory on one JVM: the sample scale only. A full corpus needs a
  partitioned (Spark) implementation of the same policy.
- Citation-neighbourhood evidence is not available in the Phase 4 datasets and is not used.
