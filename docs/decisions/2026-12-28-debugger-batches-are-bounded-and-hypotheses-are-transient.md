# The debugger bounds comparison requests and keeps what-if changes transient

- **Status:** Accepted
- **Revisions:** v1 2026-12-28 (initial)
- **Deciders:** Access Control maintainers
- **Guard:** Debugger.browser.test.tsx, Debugger.test.tsx
- **Related:** #41915, #41910

## Context

The evaluation API caps a request at 25 principals and 50 checks. Team and user search indexes page independently. Editing hypothetical facts must not change an asset.

## Decision

Fetch at most 12 results per index on a page so both kinds of principal fit in one evaluation. Submit batches of up to 50 checks sequentially to bound concurrent work. Send hypothetical owners, tags and domains only as evaluation inputs. Exclude hypothetical changes from saved catalog state.

## Consequences

Larger comparisons take more requests. Changing the selection cancels work for obsolete results, and a reload returns to the saved facts.
