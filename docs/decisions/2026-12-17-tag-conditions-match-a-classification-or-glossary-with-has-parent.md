# Tag conditions match a classification or glossary with hasParent

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** Ram Narayan Balaji, Karan Hotchandani
- **Guard:** `RuleEngineTagParentRuleTest` (evaluation), `JSONLogicSearchClassBase.tagParents.test.ts`
  (save/load round trip, picker), `QueryBuilderCanvas.test.tsx` and `QueryBuilderCanvas.utils.test.ts` (Source row),
  `DataContractSemanticRuleUtils.test.ts`, `DataContractSemanticsRuleIT`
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

A generic custom operator, `hasParent(fqn, [parentFqns])`, registered in `LogicOps` like `isOwner`,
is true when `fqn` sits under any of the parents, at any depth. The builder offers it as "Has a
parent" on the Tags field, beside a "Source" row (Classification or Glossary) in the same Tags group:

```
some(var tags, hasParent(var tagFQN, ["PII", "\"pii.v2\""]))
some(var tags, and(==(var source, "Glossary"), hasParent(var tagFQN, ["Business"])))
```

- Both are the builder's own output for a `some` group, so a saved rule reloads as written with
  no save/load rewrite, and the Source row shows on reload whether the rule was for a glossary.
- Our canvas draws a group that names a default subfield as one row on it. When such a group has
  other subfields too (Tags: the tag and its Source), each of its rows names its own subfield, and a
  lone row offers "Add condition" to add its sibling inside the group. This is display only; the
  canvas never reads or writes the JSON Logic.
- Whole segments of the quote-aware FQN split are compared, so `"pii.v2".email` is under
  `"pii.v2"`, `PIIx.Sensitive` is not under `PII`, and `Business.Finance.Revenue` is under both
  `Business` and `Business.Finance`. A FQN is not under itself; a malformed FQN is under nothing.
- The value picker of "Has a parent" is its own widget listing classifications (but
  Certification, which never appears in `tags`) and glossaries, labelled with their type; a name
  used by both is one option, and the Source row tells them apart.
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
