# Repair 02 — gold-count validation and leakage boundaries

The reviewer found that the gold CSV evaluator counted repeated candidate IDs as independent reviewed pairs. The entity-resolution owner rejects repeated trimmed nonempty candidate IDs before evaluating any counts and makes the CLI exit 65 without an evaluation report on invalid gold inputs. Synthetic tests cover identical, contradictory, unsure and blank duplicate labels. Legitimate labels are used to tally existing frozen-policy decisions. The Phase 11 integration fixture verifies held-out decision invariance under label perturbation with ORCID evidence masked.

Direct ORCID masking addresses one source of leakage. The archived silver evaluation's candidate sampling and prior policy exposure remain disclosed. These synthetic checks supply no new human-reviewed gold labels and do not close the Phase 5 gold gate.
