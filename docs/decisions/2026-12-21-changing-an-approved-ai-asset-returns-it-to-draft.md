# Changing an approved AI asset's definition returns it to Draft

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** AI registry maintainers
- **Guard:** `AIRegistryApprovalIT` and `RegistryDefinitionTest`
- **Related:** OpenMetadata PR #40365

## Context

An approved skill returned to Draft when its package changed. Applications, models, MCP servers and prompt templates kept their approval, so an owner could replace the text of an approved prompt without a review.

## Decision

An edit that changes the definition of an Approved asset moves it to Draft. `RegistryDefinition` lists the fields that make up each type's definition: what the asset runs and which data it reaches, including its declared data classification. Skills keep comparing their whole package.

Catalog metadata, metrics, documentation, and governance or compliance assessments are not part of the definition. A reference counts by its target's id, so renaming a linked asset keeps the approval.

The move also withdraws the registration status and the approver, so the next approval records the reviewer who gives it. An edit that a reviewer approved as a change request keeps the asset Approved. The rule applies to every author, including ingestion bots.

## Consequences

An MCP server whose ingested tools change needs another review. A PUT that omits a definition field keeps the stored value, so a connector that could not reach the server withdraws nothing; an empty list is a change. An asset under review keeps its stage: the edit opens a new review task, which replaces the current one a moment later. A decision on the current task before then still applies to the edited asset; skills refuse it, because they check the submitted version. A new field that alters behavior or data access must be added to `RegistryDefinition`.
