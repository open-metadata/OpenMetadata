# A user who may edit part of an AI asset may request its review

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** AI registry maintainers
- **Guard:** `AIRegistryWriteContractIT` and `RegistryAssetForm.utils.test.ts`
- **Related:** ADR:2026-12-21-changing-an-approved-ai-asset-returns-it-to-draft

## Context

Submitting a registry asset for review needed `EditAll`, because the submission was authorized as a patch of the status fields. A user who maintained only the description or the tags could not ask for a review.

## Decision

A user who may view an asset and edit at least one of its attributes may submit it for review. `EditTask` does not count, because it covers tasks and not the asset. An explicit deny on `EditStatus` refuses the submission whatever else the user may edit. Approving and rejecting keep their own rules.

## Consequences

The default policies let every signed-in user edit descriptions and tags, so by default anyone who can view a draft with reviewers can submit it. An organization that wants fewer submitters denies `EditStatus`. The page cannot tell that deny from an operation nobody granted, so a partial editor who is denied still sees Submit; the server refuses the request and the page shows why.
