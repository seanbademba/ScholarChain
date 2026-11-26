# Repair 01 — service compilation and test harness

The initial integration reached five passing storage tests, then service compilation failed while deriving the persisted `Finished` reader. Service-engineer switched to the validated shared `core.Codec` representation for `AnswerResponse` and made the HTTP handler adapter explicit.

Production service compilation then passed, but test compilation resolved the inherited MUnit `eventually` method instead of the fixture helper. Service-engineer renamed the fixture helper and removed an unused import. The orchestrator verified the repaired pre-review tree with six focused service tests and two bounded HTTP integration tests. See `test-report.md` for the distinct command outcomes.
