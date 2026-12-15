# MCP tool results drop characters a reader cannot see

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** `DefaultToolContextTest`
- **Related:** #37272

## Context

Tool results carry text that people wrote: descriptions, glossary definitions, comments. The MCP
tools spec says servers MUST sanitize tool outputs. Unicode tag characters can hide a whole
instruction inside a description that looks normal to the person who approves it, while the model
reads it, and bidirectional overrides make text display in a different order than it is read.

## Decision

- Every tool result, OpenMetadata's and a distribution's through `serializeWithinBudget`, has these
  code points removed after the size budget is applied: the bidirectional embeddings, overrides and
  isolates U+202A-U+202E and U+2066-U+2069, and the tag characters U+E0001 and U+E0020-U+E007F.
- Zero-width spaces and joiners, direction marks, the soft hyphen and the byte order mark stay,
  although GitHub's MCP server removes them. Persian and Indic text needs the zero-width non-joiner,
  emoji need the joiner, and CSV headers that connectors ingest often start with a byte order mark;
  removing them would change the text and make names that carry them impossible to look up again.
- The serialized JSON is stripped and, only when something was removed, read back as the
  structured content, so the text and `structuredContent` never differ. Our JSON writer leaves
  non-ASCII unescaped, so this reaches every string value.
- 2.1 sends no server instructions (that hook arrived with 2.2), so stripping these characters is
  the only defence here. Results are not wrapped in markers: that would change what every client
  and test parses, for a defence the vendors who use it describe as partial.

## Consequences

The stored metadata is unchanged; only what MCP returns is cleaned. An entity whose name contains a
bidirectional override or a tag character is returned without it, so a follow-up call with that
name will not find it. Such names have no legitimate use and are themselves a spoofing risk.
