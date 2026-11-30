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

## Limit
A redacted copy is evidence derived from the original; it is not the create-only record itself. Verifying it against the original requires the private file and its SHA-256.
