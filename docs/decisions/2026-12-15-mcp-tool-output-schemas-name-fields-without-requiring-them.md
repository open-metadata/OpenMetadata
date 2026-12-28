# MCP tool output schemas name a tool's fields without requiring any

- **Status:** Accepted
- **Revisions:** v1 2026-12-15 (initial)
- **Deciders:** Vishnu Jain
- **Guard:** `ToolOutputSchemaTest`
- **Related:** #37272

## Context

Every tool returns its result as `structuredContent` next to the JSON text, but no tool declared an
`outputSchema`, so clients could not tell what a result holds without reading one. When a tool does
declare one, the SDK checks each successful result against it and replaces a result that does not
match with an error. A result can legitimately differ from its usual shape: past the response
budget it becomes the `truncated` envelope, a held write adds `_operation`, and a batch read has
other keys than a single one.

## Decision

- Each tool in `tools.json` declares `outputSchema`: `"type": "object"` and a `properties` entry,
  with a description, for each top-level field its results can carry.
- A property names a `type` only where every path that returns it produces that type, and that type
  always includes `"null"`: results are serialized with nulls kept. No property is `required` and
  `additionalProperties` is never `false`, so the truncation envelope, a held write and a field
  added later all still match.
- A distribution tool whose result may omit `structuredContent` on purpose, such as an answer card
  shown only as text, declares no `outputSchema`: the SDK would turn that result into an error.

## Consequences

Clients see what each tool returns before calling it. A schema documents fields rather than
guaranteeing them; a stricter schema needs a test that runs the tool's real result through the
validator.
