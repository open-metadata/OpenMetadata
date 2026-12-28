# Pipeline triage is switched from the AI platform configuration and is off by default

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** Vishnu Jain, Pere Miquel Brull
- **Guard:** reviewer
- **Related:** #41333, open-metadata/openmetadata-collate#9960

## Context

Collate can triage failed ingestion pipeline runs inside the cluster with the AI Platform. Whether
it runs was read from an env var in code, while every other AI Platform setting is loaded from
`openmetadata.yaml` into `AiPlatformConfiguration`, which rejects unknown keys.

## Decision

`aiPlatformConfiguration.pipelineTriage.enabled` turns pipeline triage on, and defaults to false, the
same shape as `knowledgeBase.enabled`. OpenMetadata only defines the field and never reads it;
Collate reads it at startup. A missing `pipelineTriage` block means off.

## Consequences

A deployment turns triage on per cluster through its `openmetadata.yaml` (Collate maps it to
`PIPELINE_TRIAGE_ENABLED`). Removing or renaming the field breaks Collate's startup, so it changes
only together with Collate.
