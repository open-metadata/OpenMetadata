# Active Sessions identifies a session only by a hash of its session id

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** Rohit Jain, OpenMetadata UI team
- **Guard:** `ActiveSessionsIT#theListNeverRevealsASessionCookie`, `ActiveSessionsTest#theUsersViewNeverCarriesTheSessionCookie`, `ActiveSessionsTest#revokeUserSessionRefusesAnotherUsersSession`
- **Related:** open-metadata/openmetadata-collate#7254, ADR:2026-12-01-session-location-comes-from-proxy-geo-headers-and-the-ip-is-never-read

## Context
A user's sessions are listed so they can recognise and sign out a device. The natural id is the
session id, but the session id *is* the `OM_SESSION` cookie, and `/auth/refresh` accepts that cookie
as its only credential. Returning it would let anyone holding one token for a user refresh, and so
take over, every other session of that user, defeating the cookie's `HttpOnly` flag.

## Decision
Active Sessions identifies a session only by `UserSession.publicHandle()`, the hex SHA-256 of its
session id. No API returns the session id. `DELETE /v1/users/security/sessions/{handle}` accepts only
that handle and looks it up among the caller's own live sessions; a raw session id, another user's
handle or an unknown handle is treated as not found (404). Clients, including Collate's UI, treat
the handle as opaque.

## Consequences
The list can be shown to any holder of the user's token without exposing a credential. The handle is
stable for a session's lifetime and cannot be reversed, because the session id is a random 43-character
value. Changing the derivation changes every handle a client may hold, which is harmless because
handles are only read from a fresh list. Revisit only if handles must be shared across users or
stored outside a session's lifetime.
