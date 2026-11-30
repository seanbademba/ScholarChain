# Deployment evidence: redaction procedure

Deployment records written by the operator scripts under `reports/deployments/**` and `reports/releases/**` contain the AWS account ID inside ARNs and bucket names. The human decided on 2026-11-30 that:
- **Originals stay unchanged and private.** Each original record is moved, byte for byte, to `$HOME/scholarchain-private/evidence/`, outside the repository. Its SHA-256 is recorded before and after the move. Records are create-only, so an original is never edited.
- **The repository carries a redacted copy**, stored here as `<record-name>.redacted.json`.

## Procedure (reproducible)
1. `shasum -a 256 <record>` gives `ORIG_SHA`.
2. The human runs `mv <record> $HOME/scholarchain-private/evidence/`, then `shasum -a 256` on the moved file. It must equal `ORIG_SHA`.
3. Make the redacted copy:
   ```
   sed 's/<12-digit account id>/<ACCOUNT_ID>/g' <original>
   ```
   piped through jq, which prepends:
   ```
   {"redaction":{"redacted":true,"replaced":"AWS account ID -> <ACCOUNT_ID>","originalFile":…,"originalSha256":ORIG_SHA,"originalStoredAt":"private evidence directory, outside the repository"}}
   ```
   Everything else is unchanged: failure details, timestamps, execution outcome, run IDs, S3 version IDs, ETags and dataset SHA-256s.
4. Check that no 12-digit number remains outside hex hashes or ETags (`grep -E '[0-9]{12}'`), and that the copy contains no key-like strings.

## Records
| Redacted copy | Original SHA-256 | Result |
|---|---|---|
| `pipeline-p14-enriched-01.redacted.json` | `d9436e75962b2745f9383adb3d6b1c92925f3643094c16c8869526c90504a05d` | **failed.** The EMR step exited 64 after 11 s, with the duplicate `hadoop jar` main-class argument, at revision `a30d6b7`. It was fixed in REV2. |

| `pipeline-p14-enriched-02.redacted.json` | `9d5f1da3bd20244bfebf22d1df9b992d5eb9adb28007aa92181c303286cab3dc` | **failed after 5m46s**, at revision `b1946816`. **Distributed Hadoop completed on EMR** (run `run:v1:74766ccdb53b521bac139175ce3836ca795e979cb080da7948fd2903846edf3a`, output `curated/phase12/p14-enriched-02/hadoop`). ER then failed with `UnsupportedClassVersionError`: class version 61 on a Java 8 `java`. |
| `pipeline-p14-enriched-03.redacted.json` | `3ed707cae6ded719e9577c4655faffc990346794bff83bc0d600b4b1993a1615` | **failed at Spark**, at revision `971b1537`, on cluster `j-03265491WL0YVK37UGSR`. Java 17 was verified, and two stages completed on EMR: **distributed Hadoop** (`run:v1:b2d3f6ea11bc9bb5a91f8af98e476f9add2b1f2915b85d425b3a730408d16069`) and **ER** (`run:v1:0767d840cb08367187aa94c8ce32711c0d08ce2e1e64bf8cda3b2b1fed31f305`, 591,954 decisions). The Spark YARN app `application_1796043210016_0004` started, then failed with `LzoCodec not found`, inherited from the EMR `io.compression.codecs`. |
| `pipeline-p14-enriched-04.redacted.json` | `9cb5853aae85e467dab6fa54d3e201345c04697a6b25702c9d744b5a353c3b62` | **failed at Spark coreness**, at revision `102c75bc`. The LZO fix worked. Two stages completed: **Hadoop** (`v1-f8b72ad454942739cf2952ac1df08ac886647ca565c5d3f38137d2dd2e8e54f2`, manifest sha256 `77c0eb01…0a56`) and **ER** (`v1-32667f12829f4dc808814e1caace1b59096b10b9ac98786e90c11b12364903a9`, 591,954 decisions). Reliable checkpoints went to driver-local storage under YARN. Diagnosis by Codex, with diagnostic evidence kept privately. |

## Limit
A redacted copy is evidence derived from the original; it is not the create-only record itself. Verifying it against the original requires the private file and its SHA-256.
