# SDK calls report a server error as the exception for its status

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `ServerErrorsKeepTheirTypeTest` in `openmetadata-sdk`
- **Related:** https://github.com/open-metadata/OpenMetadata/pull/39582

## Context
The Java SDK turns an error response into a typed exception: `InvalidRequestException` for a 400,
`ForbiddenException` for a 403, and so on, each carrying the status. `create()`, `get()` and
`patch()` let that exception reach the caller. `update()`, the static entity `patch()` helpers and
several `TableService` and `TestCaseService` methods caught every exception and threw a new plain
`OpenMetadataException` with no status, keeping the typed one only as its cause.

So a caller that catches `InvalidRequestException` around `update()` never catches anything.
Integration tests worked around it, about 140 assertions dig the status out of the cause, and a
test written the natural way (#39252) failed on its first nightly.

## Decision
- A server error reaches the caller of any SDK service or entity call as the SDK exception for its
  status, unchanged.
- A method wraps only a failure that happens inside the SDK itself, such as JSON it cannot
  produce or read, and catches that specific type rather than `Exception`.

## Consequences
Callers can catch the typed exception, and `getStatusCode()` reports the server's status. Callers
that caught `OpenMetadataException` keep working, since the typed exceptions extend it. What
changes for them: such an error no longer carries the `Failed to update entity: ` prefix (or the
CSV, column or JSON patch equivalents), and its cause is no longer the typed exception. The fluent
helpers that rethrow a `RuntimeException` are not covered by this record.
