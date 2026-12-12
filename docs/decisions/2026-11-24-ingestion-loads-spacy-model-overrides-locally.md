# Ingestion loads per-workflow spaCy model overrides locally

- **Status:** Accepted
- **Revisions:** v1 2026-11-24 (initial) · v2 2026-11-30 (block Presidio auto-download on overrides) · v3 2026-12-02 (configure per-workflow `spacyModel` in Auto Classification schemas/UI instead of process env vars; restrict overrides to installed spaCy model packages) · v4 2026-12-03 (look up selected entry point via package metadata, reject non-entity pipelines such as `fr_dep_news_trf`, keep per-language grouping in `any` mode, reject `spacyModel` on legacy `pii-processor`, normalize explicit null to omission) · v5 2026-12-04 (disallow non-null `spacyModel` when `classificationLanguage` is `any` across UI, Java API, YAML/workflow parsing, and PII runtime; keep UI `spacyModel` visible and disabled under `Any` with clear-on-save warning)
- **Deciders:** iamkiayun, stout-yeoman
- **Guard:** `test_model_loading.py`, `test_presidio_utils.py`, `test_tag_analyzer_any_language.py`, `test_tag_processor.py`, `test_workflow_parse.py`, `test_classification_workflow.py`, `IngestionPipelineRepositoryTest`, `IngestionPipelineResourceIT`, `IngestionWorkflowForm.test.tsx`, `AutoClassificationSpacyModel.browser.test.tsx`
- **Related:** https://github.com/open-metadata/OpenMetadata/issues/32073, https://github.com/open-metadata/OpenMetadata/pull/38551, ADR:2026-11-03-classification-model-outages-fail-after-sampling

## Context

Deployments may need a stronger or custom spaCy model (such as `en_core_web_trf` for uppercase names in a French workflow) on one Auto Classification pipeline while keeping the faster default CNN models on every other workflow, and while keeping release-pinned model provisioning reproducible.

## Decision

The three Auto Classification pipeline schemas (`databaseServiceAutoClassificationPipeline.json`, `storageServiceAutoClassificationPipeline.json`, and `messagingServiceAutoClassificationPipeline.json`) expose an optional `spacyModel` string field alongside `classificationLanguage`, rendered in the Auto Classification UI. Leaving `spacyModel` blank keeps the release-pinned default model for the selected `classificationLanguage`.

When `spacyModel` is set:

1. Server-side `IngestionPipelineRepository.prepare()` validation (covering create, PUT, and PATCH; explicit `null` is normalized to omission so stored configs always satisfy the string schema), UI validation, YAML/workflow parsing (`metadata.ingestion.api.parser` and `AutoClassificationWorkflow`), and ingestion runtime validation all require a plain spaCy package identifier matching `^[A-Za-z][A-Za-z0-9_]*$` (max 128 chars) AND reject setting a non-null `spacyModel` when `classificationLanguage` is `any`. In the UI, switching **Classification Language** to `Any` keeps **spaCy Model** visible and disabled with helper text, warns if an existing override will be cleared on save, and omits/removes `spacyModel` on save. At runtime, `_load_configured_spacy_model` looks up only the selected `spacy_models` entry point via `importlib.metadata.entry_points` inside the typed error boundary (so a broken unrelated model never aborts startup, and filesystem paths, `blank:` shortcuts, or arbitrary non-model Python modules are never loaded). After loading, it rejects pipelines that have no active entity-producing component (no active pipe assigning `doc.ents` or `span_ruler` with `annotate_ents=True`, such as `fr_dep_news_trf`) while accepting built-in NER, `entity_ruler`, and custom components that declare `assigns=["doc.ents"]`.
2. Configured overrides are loaded once via `_PreloadedSpacyNlpEngine` and are never downloaded at runtime (neither by OpenMetadata nor by Presidio's `SpacyNlpEngine._download_spacy_model_if_needed`). If the package is missing, fails to import/load (including missing optional dependencies such as `spacy-transformers`), or lacks an active entity component, the runner raises `ClassificationModelLoadError` in the `configured_model_load` phase and follows `ADR:2026-11-03-classification-model-outages-fail-after-sampling`.
3. `spacyModel` is valid only for a specific `classificationLanguage` (such as `en` or `fr`), where it is registered under that Presidio language code so recognizers for that language and `any` run against it. Workflows with `classificationLanguage: any` cannot configure a `spacyModel` override: each recognizer language group runs with its own release-pinned default model via `load_nlp_engine_for_language` and shares the column-scoped `NlpArtifacts` memo per `(effective_lang, value)`.
4. `spacyModel` is supported only by `tag-pii-processor`. Configuring `spacyModel` with the deprecated `pii-processor` raises a configuration error guiding migration to `tag-pii-processor`.
5. `metadata install-classification-models` and `AUTO_CLASSIFICATION_LANGUAGES` continue to provision only the release-pinned OpenMetadata models.

## Consequences

Pipeline owners can opt individual specific-language Auto Classification workflows into models such as `en_core_web_trf` directly from the UI or YAML without affecting other workflows, while multi-language `any` workflows stay explicitly bound to each language's default model. Operators still install the chosen spaCy model package in the ingestion runner's Python environment ahead of time; if it is absent, sampling finishes and the workflow reports an actionable `configured_model_load` error.
