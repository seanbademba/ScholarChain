# Tool versions

Observed with `--version` (or `version`) by documentation-engineer on 2026-11-29, on the build machine (macOS, arm64). Rows marked "not observed" come from pinned configuration, not from a version command.

| Tool | Observed output |
|---|---|
| Claude Code | `2.1.332 (Claude Code)` |
| JDK (`java -version`, `JAVA_HOME`) | `openjdk version "17.0.21.1" 2026-11-17 LTS`, Corretto-17.0.21.1.2 |
| git | `git version 2.54.0 (Apple Git-157)` |
| jq | `jq-1.7.1-apple` |
| bash | `GNU bash, version 3.2.57(1)-release (arm64-apple-darwin26)` |
| Terraform | `Terraform v1.17.2 on darwin_arm64` |
| Docker (`docker version`) | Client and Engine 29.9.3, API 1.56; Docker Desktop 4.99.0; containerd v2.4.2; runc 1.5.2 |

Not observed in this run (pinned or recorded elsewhere):

| Tool | Value | Source |
|---|---|---|
| sbt | 1.13.1 | `project/build.properties` (`sbt --version` triggers a permission prompt and was not run) |
| Scala | 3.3.9 | `project/Versions.scala` |
| scalafmt | 3.11.5 | `project/Versions.scala` |
| Spark / Hadoop (cluster) | 3.5.8 / 3.4.2 (EMR 7.14.0) | `project/Versions.scala` |
| AWS SDK for Java v2 | 2.55.6 | `project/Versions.scala` |
| Runtime image base | `eclipse-temurin:17.0.21.1_2-jre-jammy@sha256:0197d17e…a611` | `project/Versions.scala` |
| AWS CLI | not observed | `aws --version` was not run (no AWS commands in this run) |
| aws-docs MCP | 1.2.6 (pinned) | [docs/agents.md](agents.md) section 9 |
| Model configuration | not recorded | PENDING (human) |
