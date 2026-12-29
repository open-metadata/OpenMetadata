# The policy editor previews bounded changes and exposes graph blocks

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** Access Control maintainers
- **Guard:** PolicyRules.test.tsx, RuleStorage.utils.test.ts
- **Related:** #41914, #41910

## Context

An impact preview compares principals with checks. Large requests multiply the work. The graph permission defaults to available and existing policies can also contain explicit allows.

## Decision

Enforce the evaluation schema limits of 25 principals and 50 checks in each preview. Abort superseded requests. The graph control creates and removes only dedicated ExecuteSparqlQuery denies. Preserve explicit grants and mixed rules so editing other permissions cannot remove them. Classic settings can manage explicit grants.

## Consequences

A preview covers the selected people, teams and assets. It cannot establish catalog-wide impact. Generated service agent rules name only selected parent service entity types, replace isOwner with isServiceOwner and stay separate from unrelated saved pipeline grants.
