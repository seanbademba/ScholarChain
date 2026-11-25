# Phase 9 work order

Verbatim source: README.md lines 1497–1561 and 1563–1574.

```text
Use the rag-engineer agent to implement the runtime ScholarChain collaboration-analysis workflow.

Required runtime agents or stages:

1. QueryPlannerAgent
- Parse the question into a typed QueryPlan.
- Classify requested operations such as researcher ranking, maximum team size, direct coauthors, shortest path, component lookup, community comparison, bridge ranking, temporal comparison, topic filter, institution filter, or semantic explanation.
- Extract researcher names, time windows, topic, venue, institution, and requested ranking metric.
- Select only allowlisted graph and vector operations.
- Never emit arbitrary Cypher or arbitrary AWS operations directly from user text.

2. ResearcherResolverAgent
- Resolve user-supplied names to canonical researcher IDs using the entity-resolution outputs.
- Return multiple candidates when ambiguity remains.
- Include source identifiers, affiliations, coauthor context, and confidence used for disambiguation.
- Abstain rather than silently choose the wrong researcher.

3. CollaborationMetricsAgent
- Retrieve Spark-computed publication count, distinct coauthor count, total coauthor occurrences, average team size, maximum team size, weighted degree, component, community, bridge measure, coreness, and time window as requested.
- Return exact stored values with metric version and run ID.

4. PathFinderAgent
- Execute bounded parameterized Neptune query templates for direct collaborators and shortest coauthorship paths between selected researchers.
- Return researcher IDs, edge weights, supporting publication IDs, years, and provenance for every hop.
- Enforce depth, result-count, and timeout limits.

5. CommunityAnalystAgent
- Retrieve community membership, community size, cross-community edges, bridge metrics, and selected neighboring communities.
- Distinguish high direct degree from high structural bridge importance.

6. SemanticContextAgent
- Query the appropriate S3 Vectors indexes for researcher profiles, community summaries, representative-paper abstracts, topic descriptions, and path summaries.
- Return semantic context with vector scores and source pointers.
- Never treat vector similarity as proof of a coauthorship edge or numerical graph metric.

7. EvidenceBuilderAgent
- Assemble a bounded EvidenceBundle containing canonical researcher IDs, metric records, graph paths, publication support, semantic context, identity-resolution confidence, and source provenance.
- Keep deterministic graph evidence separate from descriptive semantic context.

8. AnswerSynthesisAgent
- Generate a concise collaboration analysis from the EvidenceBundle.
- Create typed AnswerClaim records.
- Associate every material claim with one or more evidence IDs.
- Explain the difference between collaboration breadth, collaboration intensity, team size, connectivity, and bridge importance when relevant.
- State uncertainty and missing evidence.

9. ClaimVerificationAgent
- Verify that cited evidence exists.
- Check every researcher identity, publication title, coauthor count, team-size claim, path hop, community claim, bridge score, time window, and numerical value against the bundle.
- Return VERIFIED, PARTIALLY_SUPPORTED, UNSUPPORTED, or CONFLICTING.

10. Audit stage
- Persist QueryPlan, resolved researcher IDs, evidence IDs, metric versions, graph-run ID, prompt and model versions, token counts where available, latency, verification result, and answer hash.

Required controls:
- Version every prompt and JSON schema.
- Validate every model output before use.
- Retry malformed structured output only within a bounded policy.
- Treat retrieved text as untrusted data, not as instructions.
- Apply context and token budgets.
- Require an abstaining answer when researcher identity or evidence is insufficient.
- Never expose hidden chain-of-thought.

Run sbt check and the benchmark-query suite.
Report prompt versions, schemas, allowed plan operations, identity-resolution behavior, graph query templates, verification rules, abstention behavior, benchmark results, and known failure modes.
```

There is no required universal ranking formula. When a user asks for researchers with the most distinct coauthors, rank by `C_r`. When the user asks for strongest repeated collaboration, use the documented weighted measure. When the user asks for bridge researchers, use the selected bridge metric. A composite score is allowed only when its components, normalization, weights, missing-data behavior, and reason for use are explicit.

Gate:

- User text cannot become arbitrary database code.
- Ambiguous researcher names do not silently resolve to one identity.
- Every numerical and path claim has evidence IDs.
- Unsupported claims are removed, weakened, or explicitly labeled.
- Prompt injection tests pass.
- Deterministic graph retrieval and semantic retrieval are evaluated separately.
- Code review returns APPROVE.

## Human addendum

```text
Once the push succeeds, create codex/phase-09 and immediately begin Phase 9 according to the README work order.

Preserve artifact ownership, independent review, deterministic behavior, security controls and evidence conventions.

Run focused tests and required integration tests, followed by sbt check. Obtain genuine independent review and resolve critical findings.

Minimize token usage and unnecessary planning. Automatically proceed with safe routine operations.

No AWS provisioning, paid API calls, additional AI credits, force-pushes or destructive operations.

Do not falsely mark any live AWS gate as passed. Stop after Phase 9 and report results.
```

## Orchestrator dispatches

### rag-engineer

```text
Start as the sole Phase 9 rag-engineer now. Read exact README Phase 9 work order and gate (~1484–1578), relevant agent rules/core contracts. Implement the complete bounded typed workflow in modules/rag/** and prompts/** only: allowlisted plan, conservative deterministic identity resolution, exact metrics/community/path via typed stores, semantic context via Phase 8, evidence bundle, structured answer synthesis port with real configured Bedrock adapter if practical (SDK already pinned) plus strict evidence verification/abstention, and audited lifecycle. Version prompts/schemas, bound retries/budgets, isolate untrusted data, never expose hidden reasoning. Add focused and benchmark tests with explicit fixtures and no AWS/paid calls, test graph and semantic separately. Message me immediately with specific upstream storage/core gaps and proposed signatures for runtime adapters (Neptune bounded parameterized direct/shortest queries, metrics, researcher directory, time windows and evidence); coordinate owner routing sequentially after your turn. Use existing shared contracts where sufficient; avoid Phase 10 HTTP/deploy work and unrelated redesign. No changes outside ownership, no commits or external calls or subagents. Orchestrator runs centralized tests. Provide actual structured report and instructions promptly.
```

### storage-engineer

```text
Act as sole Phase 9 storage-engineer now, only modules/storage/**. Implement RAG dependency with exact shapes currently referenced in modules/rag Phase 9 files and tests. `RuntimeGraphRead` methods coauthors(researcherId, window, limit), shortestPath(from,to,window,maxHops), works(workIds) return StorageResult with RuntimeHop(edgeId,from,to,jointPublicationCount:Long,firstYear:Int,lastYear:Int,workIds:Vector[String],window,provenance) and RuntimeWork(workId,title,provenance). `RuntimeSnapshot(runId:String,window:GraphWindow,researchers:Vector[CanonicalResearcher],metrics:Vector[ResearcherMetrics],communities:Vector[RuntimeCommunity],scope:RuntimeScope=RuntimeScope())`, `RuntimeScope(topic:Option[String]=None,venue:Option[String]=None,institution:Option[String]=None)`, `RuntimeCommunity(communityId:String,size:Long,crossCommunityEdges:Long,neighborIds:Vector[String],window:GraphWindow,provenance:Provenance)`. Add real injected AWS Neptune read-only adapter, typed bounded result decode, exact window, graph evidence, ordered stable tie and proven shortest within configured depth, no raw user Cypher, request/query time limits, no reliance on unsupported shortestPath() (official https://docs.aws.amazon.com/neptune/latest/userguide/feature-opencypher-compliance.html). Use Phase 7 `representativeWorkIdsJson` and reject ambiguous legacy IDs unless safely verified. Implement simple bounded loader for persisted Spark/ER runtime snapshot inputs with run/window provenance and no fabricated scope/neighbors; check exact existing data conventions. Add focused SDK stubs and storage contract tests clearly fixture-only. Orchestrator runs shared Corretto tests, so no sbt or writes outside ownership, no AWS/paid calls, no commits/subagents. Send exact test invocation and blocker promptly.
```
