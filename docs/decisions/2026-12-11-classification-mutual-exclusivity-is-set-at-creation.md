# A classification's Mutually Exclusive setting is fixed at creation

- **Status:** Accepted
- **Revisions:** v1 2026-12-11 (initial)
- **Deciders:** governance team, Ayush Shah
- **Guard:** `ClassificationResourceIT.patchAndPut_keepMutuallyExclusiveAsCreated`; `TagsForm.test.tsx`
  ("disables Mutually Exclusive when editing a classification, even with EditAll")
- **Related:** #40212, #40213, #40244 (closed: the editable alternative)

## Context

`ClassificationRepository.ClassificationUpdater.entitySpecificUpdate` resets `mutuallyExclusive` to
the stored value on every PUT and PATCH, so a change is accepted with 200 and silently dropped. The
edit form still offered the toggle (#40212), and #40244 proposed making the field editable. The
rule existed only as a one-line code comment and a PR description.

Switching the setting after tags are in use breaks data either way:

- **Off → on.** Assets that collected several of the classification's tags while it was
  non-exclusive keep them. `EntityRepository.validateTags` runs `checkMutuallyExclusive` on every
  write, so every later update to such an asset fails until someone removes the extra tags by hand.
- **On → off.** System classifications such as PII and Tier ship as exclusive
  (`piiTagsWithRecognizers.json`, `tierTags.json`), and governance relies on an asset carrying at
  most one of their tags.

## Decision

`mutuallyExclusive` is set when a classification is created and never changes afterwards:

- The server keeps the stored value on PUT and PATCH and still answers 200. It does not return 400,
  because PUT clients, ingestion connectors among them, send the full entity back.
- The UI disables the Mutually Exclusive toggle while editing a classification.
- To get the other setting, create a new classification and move the tags.

## Consequences

- An API client that sends a different value gets a success response with the field unchanged; it
  has to read the response to notice.
- Revisiting this needs a migration path for assets that already hold several tags of the
  classification (off → on), and an audit of the readers that assume system classifications are
  exclusive (on → off).
