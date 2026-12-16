# Classification and glossary conditions store plain JSON Logic over the asset's tags

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `jsonLogicTagParentVar.test.ts` (save/load round trip), `JSONLogicSearchClassBase.test.ts`
  (fields per index), `RuleEngineTagParentRuleTest` (server evaluation)
- **Related:** #28435

## Context

Workflow conditions and trigger filters, and Data Contract semantics, needed "the asset has a tag
from classification X" and "a term from glossary Y". A data asset has no classification or glossary
property (only a tag or a glossary term names its own parent), and the stored rule is read by the
server's json-logic-java `RuleEngine`, by the query-builder UI on reload, and by any client that
reads or writes the rule through the API.

A custom server operator would have made the rule unreadable to anything but this server version and
would have needed the same operator in every evaluator.

## Decision

The builder fields `tagClassification` ("Classification") and `termGlossary` ("Glossary") exist only
in the UI. On save, `in(var <field>, [parents])` is written as standard JSON Logic over `tags`:

```
some(tags, and[ source == "Classification" | "Glossary",
                or[ substr(tagFQN, 0, len("<parent>.")) == "<parent>.", ... ] ])
```

"Not in" is the same expression under `!`. On load, only this exact shape (matching `source`, a
prefix ending in `.`, and a length equal to the prefix length) is folded back into the field; any
other shape stays a plain rule.

- The `source` check keeps a classification and a glossary with the same name apart.
- The trailing `.` keeps `PII` from matching `PIIExtended.Email`, and covers nested tags and terms.
- `<parent>` is the parent's fully qualified name as stored, so quoted dotted names
  (`"pii.v2"`) match their tags' FQNs.
- Both fields check the entity's own tags, so they are not offered where the entity sits in that
  hierarchy: no "Glossary" on glossary or glossary-term rules, no "Classification" on tag rules
  (`TAG_PARENT_FIELDS_HIDDEN_FOR`). There they would read as "belongs to X".

## Consequences

- The server needs no new operator, and any JSON Logic evaluator gives the same answer.
- The rule names the parent by FQN, so renaming a classification or glossary leaves saved rules
  pointing at the old name.
- Only the entity's own `tags` are checked; column tags are not.
- The data-asset rules editor picks its own short field list, so it does not offer these fields.
- The pickers load up to 1000 classifications or glossaries, without paging.
- Changing the stored shape requires keeping the loader able to read rules saved in this one.
