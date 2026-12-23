# Tag conditions match a classification or glossary with hasParent

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Ram Narayan Balaji, Karan Hotchandani
- **Guard:** `RuleEngineHasParentRuleTest` (evaluation), `JSONLogicSearchClassBase.tagParents.test.ts`
  (save/load round trip, picker), `DataContractSemanticRuleUtils.test.ts`, `DataContractSemanticsRuleIT`
- **Related:** #28435

## Context

Workflow conditions and trigger filters, and Data Contract semantics, needed "the asset has a tag
from classification X" and "a term from glossary Y". A data asset has no classification or glossary
property: a tag label names its parent only through the first segments of its `tagFQN`, and glossary
terms sit in the same `tags` list as classification tags, told apart by `source`.

Rewriting the query builder's JSON Logic on save and parsing it back on load was rejected: it ties
every stored rule to react-awesome-query-builder's output format, so an upgrade that changes it
breaks saved rules. Deriving per-purpose variables (classification names, glossary names) in the
rule engine was rejected too: each new "parent" request (parent domains, …) would add another one.

## Decision

A generic custom operator, `hasParent(fqn, [parentLinks])`, registered in `LogicOps` like `isOwner`
and evaluated inside a `some` over a list field. Each parent is an entity link, so it names both
the kind and the FQN of the parent. The builder offers it as "Has a parent" on the Tags field, one
row with one value picker:

```
some(var tags, hasParent(var tagFQN, ["<#E::classification::PII>", "<#E::glossary::Business>"]))
```

- It is the builder's own output for a `some` group, so a saved rule reloads as written with no
  save/load rewrite, and needs no second row or group header to say classification or glossary.
- The current list element is under a parent when its kind equals the link's entity type and the
  parent's FQN segments prefix its own. A tag label's kind comes from its `source`
  (Classification, Glossary); an entity reference's from its `type`. So a classification and a
  glossary with the same name are two parents, and one never matches the other's tags.
- Whole segments of the quote-aware FQN split are compared, so `"pii.v2".email` is under
  `"pii.v2"`, `PIIx.Sensitive` is not under `PII`, and `Business.Finance.Revenue` is under both
  `Business` and `Business.Finance`. A FQN is not under itself; a malformed FQN or link, or a link
  to another kind, matches nothing.
- The picker is a generic widget that lists whatever the field's `parentAsyncFetch` returns. For
  Tags: classifications (but Certification, which never appears in `tags`) and glossaries, saved
  as links, labelled with their kind and sorted by name across both.
- Another parent relation is UI configuration only. Subdomains under a domain:
  `some(var domains, hasParent(var fullyQualifiedName, ["<#E::domain::Engineering>"]))` already
  evaluates; the builder needs the operator on that subfield and a `parentAsyncFetch` listing
  domains as links.
- Offered wherever the Tags field is: workflow builder and data-asset rules (shared field config)
  and contract semantics (its own Tags field).
- In contract semantics, Tags, Glossary Term and Tier all read `{"var":"tags"}`. A rule with no
  stored tree (written through the API) is parsed from its JSON Logic, and the builder opens
  `tags` in the first field that claims it, so the Tags field claims it first; otherwise a
  Has-parent rule would open in Tier, which has no such operator, and be dropped.

## Consequences

- An evaluator without `LogicOps` (a bare json-logic library) cannot evaluate the rule.
- The rule names the parent by FQN, so renaming a classification or glossary leaves saved rules
  pointing at the old name.
- Only the Tags field has the operator; Column Tags does not.
- A contract Glossary Term or Tier rule written through the API without a tree now opens as a
  Tags row (it opened as Tier before). It saves back to the same JSON Logic either way.
- The picker loads up to 1000 classifications and 1000 glossaries, without paging.
