# Classification and glossary conditions store plain JSON Logic over the asset's tags

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** Ram Narayan Balaji
- **Guard:** `jsonLogicTagParentVar.test.ts` (save/load round trip), `RuleEngineTagParentRuleTest` (server evaluation)
- **Related:** #28435

## Context

Workflow conditions, Data Contract semantics and data-asset rules needed "the asset has a tag from
classification X" and "a term from glossary Y". A serialized entity has no classification or
glossary property, and the stored rule is read by the server's json-logic-java `RuleEngine`, by the
query-builder UI on reload, and by any client that reads or writes the rule through the API.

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

## Consequences

- The server needs no new operator, and any JSON Logic evaluator gives the same answer.
- The rule names the parent by FQN, so renaming a classification or glossary leaves saved rules
  pointing at the old name.
- Only table-level `tags` are checked; column tags are not.
- Changing the stored shape requires keeping the loader able to read rules saved in this one.
