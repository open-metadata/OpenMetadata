# A rename rewrites only the leading FQN prefix

- **Status:** Accepted
- **Revisions:** v1 2026-12-29 (initial)
- **Deciders:** Sriharsha Chintalapani, Mohit Yadav
- **Guard:** `FqnPrefixRenameIT`, `EntityFqnRewriteIT`
  (`aRowWhoseNameDoesNotStartWithThePrefixKeepsItsNameAndHash`), `TagUsageRenameCaptureIT`
  (`aUsageWhoseTagNameDoesNotStartWithThePrefixKeepsItsNameAndHash`,
  `onlyTheLeadingPrefixIsRenamedWhenALaterSegmentContainsIt`)
- **Related:** #41931, #35560, #35571

## Context

Renaming a glossary, classification, domain, data product, tag, term or container moves every
descendant's FQN and FQN hash, and every tag usage and thread link that names one. The statements
did it with `REPLACE` over the whole value. A later segment that repeated the renamed name was
rewritten too, so the stored hash no longer matched the name and lookups by name returned 404; a
later segment that merely contained it (`Sales.PreSales.Leads`) had its text rewritten to
`Revenue.PreRevenue.Leads` while its hash kept `PreSales`.

## Decision

A rename replaces only the leading prefix of an FQN, FQN hash, tag FQN or link FQN: the new prefix
followed by everything after the old prefix's length. Segments after the prefix are never changed,
whatever they contain.

The test that the stored name starts with the old prefix belongs in the statement's `WHERE`
clause, never in a `CASE` in its `SET`: a row whose name does not start with the old prefix keeps
both its name and its hash, so the two never disagree. On MySQL that test is byte-exact.

## Consequences

Rows a rename left inconsistent before this rule stay as they are; a rename no longer repairs or
worsens them. A new statement that moves FQNs under a prefix must use the same leading-prefix form
and the same `WHERE` test. Statements that change only a hash column (`targetFQNHash`) need no
name test: a `LIKE '<hash>.%'` on a hash is already a leading-prefix test, because hash segments are
hex digits.
