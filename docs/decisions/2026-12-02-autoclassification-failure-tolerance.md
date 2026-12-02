# AutoClassification failure tolerance: skip a broken recognizer, fail loudly on a missing spaCy model

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** L7 lane (pin evidence read directly; Bai confirms with the batch)
- **Guard:** `smartmetadata-ingestion/tests/classification/test_recognizers.py` (`test_build_predefined_construction_failure_skips_recognizer`); `smartmetadata-ingestion/tests/classification/test_models.py` (`require_models_installed` warm-up tests); `smartmetadata-ingestion/tests/classification/test_workflow_ac.py` (`test_patch_failure_is_a_sink_failure` — the aligned D6 side)
- **Related:** upstream pin `a3012259ca`; verification `~/workspace/work/verify-agent-gaps/REPORT.md` (L7, D4–D6)

## Context

Pin's AutoClassification runtime (`TagProcessor`, `ingestion/src/metadata/pii/`) differs from this fork in three failure-handling spots:

- **D4** — `tag_analyzer.py:161-180` `get_recognizers_by` calls `PresidioRecognizerFactory.create_recognizer(recognizer)` with no try/except: a recognizer that fails to construct propagates and fails the whole column's classification. The fork's `_build_predefined` catches construction failures, logs them at error level, and skips that recognizer so the remaining recognizers still classify the column.
- **D5** — `presidio_utils.py:189-219` `_load_spacy_model` warns, then downloads a missing spaCy model at runtime. The fork's `require_models_installed` fails warm-up outright when a model is missing; models must be provisioned into the image (`smartmetadata-ingest install-classification-models`).
- **D6** — `patch_mixin.py:538-630` `patch_column_tags` re-raises non-412 `APIError`, and the sink calls it with no try/except, so a non-412 PATCH failure fails the sink step (412-exhaustion returns `None` and the sink only warns). The fork's `_write_results` used to downgrade every PATCH failure to a warning.

D6 was aligned in the same change (non-412 PATCH errors are now sink failures; `None` stays a warning). D4 and D5 are kept as named deviations, for the reasons below.

## Decision

- **D4 — keep the skip.** A recognizer that fails to construct is skipped with an error-level log line (`recognizer %r (%s) failed to construct; skipping`, `exc_info=True`); the column is still classified by the remaining recognizers. Pin's fail-the-column behavior is not adopted.
- **D5 — keep the loud warm-up failure.** A missing spaCy model fails the run at warm-up, before any engine is constructed. No model is ever downloaded at run time.

## Consequences

- D4 trades strict pin parity for containment: one broken recognizer (in practice a missing optional backend, which the factory already guards before construction) must not void the other recognizers' tags for a whole column. The failure stays visible — it is logged at error level with a traceback, and the column's remaining tags still land — so nothing is silently lost. Revisit if pin ever treats a construction failure as a per-recognizer skip itself, or if a broken recognizer is found to produce wrong tags rather than no tags.
- D5 trades pin's convenience for deployability: the deployed image is self-contained and runs are reproducible with no network at classification time (offline/air-gapped deploys, no per-run download latency or version drift). The cost is an explicit provisioning step at image build; a deployment that forgets it fails fast at warm-up with the provisioning command in the error message, rather than half-classifying. Revisit only if the deployment model changes to guarantee network access at run time.
- D6 is not a deviation: `_write_results` now records non-412 PATCH errors as sink failures (same call shape as the sample-store failure in the same function), and `patched is None` still only warns, matching pin's 412-exhaustion path.
