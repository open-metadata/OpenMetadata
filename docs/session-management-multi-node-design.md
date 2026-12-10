# Multi-Node Session and WebSocket Session Management Design

## 1. Status

This document describes the current server-side session and websocket session design for
OpenMetadata issue [#21971](https://github.com/open-metadata/OpenMetadata/issues/21971).

The implementation is centered on these files:

- `openmetadata-service/src/main/java/org/openmetadata/service/security/session/SessionService.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/security/session/SessionStore.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/security/session/JdbcSessionStore.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/security/session/RedisSessionStore.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/security/session/SessionStoreFactory.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/security/JwtFilter.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/security/jwt/JWTTokenGenerator.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/socket/SocketAddressFilter.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/socket/WebSocketManager.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/OpenMetadataApplication.java`
- `openmetadata-service/src/main/java/org/openmetadata/service/cache/CacheBundle.java`

## 2. Problem

Server-managed login state used to depend on pod-local servlet state. That breaks in a multi-node
deployment because login, callback, refresh, logout, and websocket reconnects can land on different
pods.

The key failure modes are:

- A login or OIDC/SAML callback starts on one node and completes on another.
- Refresh state is unavailable when the request is routed to a different node.
- Logout or session revocation is not visible to all nodes.
- A websocket can remain connected after the browser session is revoked.
- A secure websocket handshake can be spoofed if the server trusts a client-supplied `userId`.

## 3. Goals

1. Store server-managed user sessions in a shared, authoritative backend.
2. Support both JDBC-backed sessions and Redis-backed sessions.
3. Bind the browser access JWTs OpenMetadata issues (Basic, LDAP, SAML) to the server-side session
   that issued them. Confidential OIDC browsers present the identity provider's own ID token
   instead (section 6.7).
4. Keep provider refresh tokens and OpenMetadata refresh tokens server-side.
5. Make refresh safe under cross-node concurrency.
6. Make logout and revocation visible to API and websocket paths.
7. Reject websocket handshakes whose token principal, cookie session, or requested socket user do not match.
8. Close websocket connections for revoked or expired sessions.

## 4. Non-Goals

1. Changing personal access token or bot token semantics.
2. Replacing the browser-managed public OIDC flow.
3. Making legacy JWTs without a `sessionId` claim retroactively session-bound.
4. Guaranteeing instant cross-node websocket disconnect without pub/sub. Without pub/sub, remote
   sockets are closed by periodic validation.

## 5. Architecture

### 5.1 Component Model

| Component | Responsibility |
| --- | --- |
| `SessionService` | Creates, activates, refreshes, revokes, expires, and prunes sessions. Owns the Caffeine near-cache and revocation listeners. |
| `SessionStore` | Shared persistence contract used by both JDBC and Redis stores. |
| `JdbcSessionStore` | Default store backed by the `user_session` table through `SessionRepository`. |
| `RedisSessionStore` | Optional Redis store with key TTLs, per-user status indexes, and Lua compare-and-set on `version` plus index maintenance. |
| `SessionStoreFactory` | Selects Redis when Redis cache is configured and available; otherwise uses JDBC. Refuses Redis-to-JDBC fallback when Redis is configured but unavailable. |
| `SessionCookieUtil` | Reads, writes, validates, and clears the opaque `OM_SESSION` cookie. |
| `JWTTokenGenerator` | Issues OpenMetadata JWTs and can include the `sessionId` claim for session-backed auth flows. |
| `JwtFilter` | Validates JWTs. If the JWT has `sessionId`, it reloads the session from the store and requires an active, unexpired, username-matching session. |
| `SocketAddressFilter` | Validates websocket handshake identity and session state before Socket.IO sees the connection. |
| `WebSocketManager` | Tracks sockets by user and by session, sends events, and disconnects revoked or inactive session sockets. |
| `OpenMetadataApplication` | Wires `SessionService` into auth handlers, websockets, revocation listeners, and the websocket session validator. |
| `CacheBundle` | Handles cache invalidation pub/sub. Session invalidation messages also disconnect sockets on remote pods. |

### 5.2 Storage Selection

`SessionStoreFactory` chooses the store at application startup:

- If `cache.provider = redis` and Redis is available, sessions use `RedisSessionStore`.
- If Redis is configured but unavailable, startup fails closed.
- If Redis is not configured, sessions use `JdbcSessionStore`.

The system does not fail over live from Redis to JDBC. Mixing stores would split active sessions
across backends and make revocation unpredictable.

### 5.3 Session Cache

Each pod keeps a local Caffeine near-cache:

- maximum size: `10_000`
- expire after access: `10s`

The cache is a performance optimization, not a correctness boundary. Security-sensitive checks use
fresh reloads where revocation must be observed immediately.

## 6. User Session Management

### 6.1 Session ID

`UserSession.id` is an opaque bearer secret carried in the `OM_SESSION` cookie.

It is generated by `SessionIdGenerator` from secure random bytes and base64url encoded without
padding. It is not a UUID.

### 6.2 Session Types

Current session types:

- `AUTH`: browser or interactive user auth session.
- `MCP`: reserved for future interactive MCP session support.

### 6.3 Session Status

`SessionStatus` values:

- `PENDING`: login started, callback not completed.
- `ACTIVE`: usable session.
- `REFRESHING`: one node holds the refresh lease.
- `REVOKED`: logout or session-limit revocation.
- `EXPIRED`: timeout reached.

### 6.4 Session Fields

The important logical fields are:

```json
{
  "id": "opaque-session-id",
  "type": "AUTH",
  "provider": "openmetadata",
  "status": "ACTIVE",
  "userId": "uuid",
  "username": "alice",
  "email": "alice@example.com",
  "omRefreshToken": "fernet:encrypted-token",
  "providerRefreshToken": "fernet:encrypted-provider-token",
  "providerRenewalDueAt": 1741200305000,
  "redirectUri": "https://ui.example.com/callback",
  "state": "oidc-state",
  "nonce": "oidc-nonce",
  "pkceVerifier": "pkce-verifier",
  "version": 7,
  "refreshLeaseUntil": 1741300000000,
  "createdAt": 1741200000000,
  "updatedAt": 1741200005000,
  "lastAccessedAt": 1741200005000,
  "expiresAt": 1743792000000,
  "idleExpiresAt": 1741804800000
}
```

Refresh tokens are encrypted before persistence with `Fernet.encryptIfApplies(...)`. If the Fernet
key is not configured, session creation fails instead of writing plaintext refresh tokens.

### 6.5 Session Creation

Basic, LDAP, and OpenMetadata login create an `ACTIVE` session directly:

1. Validate credentials.
2. Resolve the provisioned OpenMetadata user.
3. Persist or receive the OpenMetadata refresh token.
4. Create an `ACTIVE` `AUTH` session.
5. Encrypt and store the refresh token in the session.
6. Write the `OM_SESSION` cookie.
7. Return an OpenMetadata-signed JWT with a `sessionId` claim.

If user lookup or session creation fails after a refresh token is created, the refresh token is
deleted.

### 6.6 Pending Session Activation

SAML and confidential OIDC use pending sessions:

1. Login creates a `PENDING` `AUTH` session containing redirect state, OIDC state, nonce, and PKCE
   verifier when applicable. Its cookie replaces the browser's `OM_SESSION`, so confidential OIDC
   login first revokes the `ACTIVE` session that cookie named. Left active, that session would
   count toward `maxActiveSessionsPerUser` until it expired.
2. The callback loads the pending session from the shared store.
3. The user is created or updated.
4. The OpenMetadata refresh token is inserted.
5. `activatePendingSession` expires the pending session.
6. A brand-new active session ID is generated and stored.
7. The active session cookie replaces the pending cookie.
8. The browser receives its token: for SAML an OpenMetadata-signed JWT with the active session ID,
   for confidential OIDC the identity provider's own ID token from the code exchange.

Issuing a new active session ID during activation is the session fixation defense. The pre-auth
cookie value is never reused for the authenticated session.

If activation fails, the newly inserted refresh token is deleted and no token is handed out.

### 6.7 Refresh

Refresh is guarded by an optimistic lease:

1. Load the session from `OM_SESSION`.
2. Reject missing, expired, pending, revoked, or already expired sessions.
3. If another node holds a non-stale `REFRESHING` lease, return retry guidance through
   `SessionRefreshInProgressException`.
4. Acquire the lease by writing `REFRESHING`, setting `refreshLeaseUntil`, and incrementing
   `version` with compare-and-set.
5. The winning node decrypts the stored refresh token.
6. The provider or OpenMetadata refresh token is rotated as needed.
7. `completeRefresh` writes the refreshed session back to `ACTIVE`, clears the lease, updates idle
   expiry without extending beyond the absolute session expiry, and increments `version`.
8. The response carries the browser's next token: for Basic, LDAP and SAML a new
   OpenMetadata-signed JWT bound to the same session ID, for confidential OIDC the identity
   provider's next ID token (below).

Lease duration is currently `15s`.

A refresh that can never succeed answers `401` and revokes the session: an expired or unknown
OpenMetadata refresh token, a session with no refresh token, or an identity provider that rejected
the session's grant (below). The browser treats that `401` as "re-authenticate at the identity
provider" (one top-level `prompt=none` redirect, see
`openmetadata-ui/.../docs/auth-coordinator-flows.md`); an unexpected failure releases the lease and
answers `500`. A configured OIDC `prompt=login` still applies to that redirect: the login request
keeps it in place of `none`, so the provider asks for credentials.

When the lease finds no active session, the confidential OIDC and SAML refreshes say why
(`SessionService.describeMissingSession`): `401 Session revoked` for a session OpenMetadata revoked
on purpose (the per-user session cap, an administrator, a logout), `401 No active session` for
anything else (expired, unknown, no cookie). The browser signs out on the first instead of
re-authenticating: under `maxActiveSessionsPerUser`, a silently re-established session would evict
another of the user's sessions, which would do the same in turn.

**Confidential OIDC: the provider's own token.** OpenMetadata issues no token of its own after an
OIDC sign-in. The callback hands the browser the identity provider's ID token from the code
exchange and keeps the provider's refresh token, encrypted, in the session. Every refresh redeems
it for the provider's next ID token with a refresh-token grant (`OidcProviderTokenRefresher`) while
the node holds the lease, before rotating the OpenMetadata refresh token, so a rejected or failed
grant leaves that token untouched. The provider therefore decides:

- what the token says: `JwtFilter` resolves the principal from the provider's own claims, so
  `jwtPrincipalClaimsMapping` and `emailClaim` work with any claim the provider sends (#32000);
- how long it lasts: its `exp`. `oidcConfiguration.tokenValidity` is ignored for OIDC, and so is
  `oidcConfiguration.endSessionWithProvider`, since every session now follows the provider (#33553);
- whether the session goes on: a provider that rejects the refresh token ends the OpenMetadata
  session too. Keycloak counts refresh-token use as activity, so its short SSO idle timeout stays
  alive while the user is active in OpenMetadata.

Outcomes:

- `RENEWED` with an ID token that outlives the browser's one-minute renewal margin: the response
  carries it and its expiry, and a rotated provider refresh token is stored. The session's
  `expiresAt` does **not** move. A successful grant says nothing about the provider's browser
  session (Entra ID refresh tokens survive single sign-out), so only a new sign-in starts a new
  session lifetime; the browser attempts it silently when the session ends.
- Nothing to renew with: a `RENEWED` response without a usable ID token (OpenID Connect allows a
  refresh response without one), or a session holding no provider refresh token because the
  provider issued none (Okta, Entra ID and Auth0 need `offline_access`; Google issues one only on a
  consent screen). The OpenMetadata refresh token is deleted, the session is revoked, and the
  refresh answers `401`, so the browser signs in again at the provider. Test Login reports this
  case (stage `TOKEN_REFRESHED`) before the configuration is saved.
- `REJECTED` — `invalid_grant` or `invalid_token`: the provider ended the grant (sign-out where its
  refresh tokens are bound to its session, maximum session age, disabled user, revoked token). The
  just-rotated OpenMetadata refresh token is deleted, the session is revoked, and the refresh
  answers `401 Identity provider session ended`.
- `UNAVAILABLE` — timeouts, 5xx, unparseable responses, and errors about the client rather than the
  user (`invalid_client`, `unauthorized_client`) are not a verdict. With no token to hand out, the
  refresh answers `503` and releases the lease; the session is kept so a later refresh can renew it.

`providerRenewalDueAt` records when the browser's current ID token expires.

The provider's ID token carries no `sessionId`, so logout, an administrator's revocation and the
per-user cap take effect at the browser's next refresh rather than its next request: the session
can no longer be refreshed, while an ID token already handed out stays valid until its `exp`, as in
the public OIDC flow. `JwtFilter` accepts a provider token only when its audience names a
configured client and, for confidential clients, its issuer is the one in the provider's discovery
document, whose `jwks_uri` it trusts alongside `publicKeyUrls`.

Basic, LDAP and SAML sessions have no provider to contact: their JWTs get the full `tokenValidity`,
the session ends at `sessionExpiry`, and the browser re-authenticates silently.

### 6.8 Logout and Revocation

Logout calls `SessionService.revokeSession(request, response)`:

1. Read `OM_SESSION`.
2. Reload the session from the authoritative store.
3. Write `REVOKED` with compare-and-set.
4. Clear `refreshLeaseUntil`.
5. Clear the `OM_SESSION` cookie.
6. Notify local revocation listeners.

Session limit enforcement also uses `revokeSession` for least-recently-used active sessions.

The limit is configured by `authenticationConfiguration.maxActiveSessionsPerUser`, exposed through
`AUTHENTICATION_MAX_ACTIVE_SESSIONS_PER_USER` in `openmetadata.yaml`. The default is `5`; values
below `1` fall back to the default.

### 6.9 Expiration and Cleanup

`SessionService` runs cleanup every `15m`:

- mark expired sessions as `EXPIRED`
- prune `REVOKED` and `EXPIRED` rows after `7d`
- process in bounded batches

For Redis, primary keys have TTLs and cleanup methods are no-ops. Session correctness still relies
on in-process status and expiry checks.

Default timeouts:

- pending session timeout: `10m`
- authenticated session expiry: `authenticationConfiguration.sessionExpiry`, default `7d`; a
  successful provider refresh-token grant never extends it
- confidential OIDC browser token: the identity provider's ID token `exp`; every refresh renews it at
  the provider
- refresh lease: `15s`
- cleanup retention: `7d`

The `OM_SESSION` cookie max age is rewritten during refresh lease acquisition and is capped at the
remaining effective session lifetime.

## 7. Session-Bound JWTs

Basic, LDAP and SAML return OpenMetadata-signed access JWTs with:

```json
{
  "sub": "alice",
  "tokenType": "OM_USER",
  "sessionId": "opaque-session-id"
}
```

`JwtFilter` handles the claim as follows:

1. Validate the JWT signature, expiry, token type, principal, and token-specific rules.
2. If there is no `sessionId` claim, preserve existing stateless behavior.
3. If `sessionId` exists, call `SessionService.getFreshSessionById(sessionId)`.
4. Require:
   - session exists
   - status is `ACTIVE`
   - session is not expired
   - session username matches the JWT principal
5. Reject the token when any check fails.

This means session-backed browser API requests now consult the shared session store. That is an
intentional tradeoff in the current implementation: revocation is observed on the next request
instead of waiting for access-token expiry. PATs, bot tokens, legacy JWTs without `sessionId`, and
identity-provider tokens (public OIDC, and confidential OIDC since it hands out the provider's ID
token, section 6.7) remain stateless.

## 8. WebSocket Session Management

### 8.1 Handshake Validation

`SocketAddressFilter` runs before the Socket.IO server receives the connection.

When secure websocket connections are enabled:

1. Extract and validate the `Authorization` header.
2. Resolve the token principal from JWT claims.
3. Resolve the principal's user UUID server-side.
4. Reject the request if the query `userId` is present and does not match the resolved user UUID.
5. Inject the server-resolved `UserId` header for `WebSocketManager`.
6. If the JWT has `sessionId`, inject a `SessionId` header.
7. Validate `OM_SESSION` when present:
   - reload the session fresh
   - require `ACTIVE`
   - require not expired
   - require session username to match the token principal
   - require cookie session ID to match token `sessionId` when both are present
   - require the session's provider to be the configured one (`SessionService.isFromAnotherProvider`)

If no `OM_SESSION` cookie is present:

- session-bound JWTs are accepted because `JwtFilter` has already validated the session ID
  against `SessionService`
- legacy secure JWTs without `sessionId` are rejected with `401 Session is required`
- non-secure websocket mode remains compatible with existing query-based behavior

The filter no longer forwards trust from the user-supplied `userId` query parameter when secure
mode is enabled.

### 8.2 Socket Tracking

`WebSocketManager` maintains these local maps per pod:

- `activityFeedEndpoints`: `userId -> socketId -> SocketIoSocket`
- `socketSessionIds`: `socketId -> sessionId`
- `socketSessionValidatedAt`: `socketId -> last session recheck`
- `socketTokenExpiries` (`SocketTokenExpiries`): `socketId -> exp` of the token a socket without a
  session was accepted on

On connection:

1. Read `UserId` from the injected header, falling back to query only for legacy/non-secure paths.
2. Read `SessionId` from the injected header, falling back to query `sessionId` only for legacy
   paths.
3. Store the socket in the user's local socket map.
4. Store the socket-to-session mapping when a session ID is available.
5. Store the token expiry when the handshake stamped one (`TokenExpiresAt`, epoch milliseconds). The
   handshake stamps it only when it accepted the socket without a session; a value the server cannot
   read counts as expired. A client's own `TokenExpiresAt` header is always dropped.

On every disconnect path, all per-socket maps are cleaned up, so they stay bounded by the live
connections.

The connection log records user and remote address only. It does not log initial headers, so bearer
tokens are not written to logs.

### 8.3 Revocation-Driven Disconnect

`SessionService` exposes revocation listeners. `OpenMetadataApplication` registers a listener that:

1. Converts the revoked session's `userId` to UUID.
2. Calls `WebSocketManager.disconnectForSession(userId, sessionId)` on the local pod.
3. Publishes a `"session"` invalidation message through cache invalidation pub/sub when available.

`CacheBundle` handles remote `"session"` invalidation messages:

- if the message has a session ID, call `disconnectForSession(userId, sessionId)`
- if no session ID is present, fall back to `disconnectAllForUser(userId)` for backward
  compatibility

This gives targeted disconnects. Logging out one browser session does not force-close other
sessions for the same user.

Deleting a user, soft or hard, ends all their sockets, including those opened with a token that
carries no session, which session revocation cannot reach. `UserRepository.beginDeleteLifecycle`,
which every delete path runs, hands `WebSocketManager.endAccessForUser(userId)` to
`PostCommitActionQueue`, so inside a transaction scope it runs after the commit. It closes the
user's sockets on the local pod and publishes a `"session"` message with the user id and no session
ID, which peers answer with `disconnectAllForUser(userId)`.

### 8.4 Periodic WebSocket Validation

`OpenMetadataApplication.WebSocketSessionValidator` runs every `60s` by default. Operators can tune
the interval with the `openmetadata.websocketSessionValidationIntervalSeconds` system property or
the `WEBSOCKET_SESSION_VALIDATION_INTERVAL_SECONDS` environment variable. Values below `15s` are
clamped to `15s`.

Each run calls `WebSocketManager.disconnectInactiveSessions(sessionService, intervalMillis)`, which:

1. Iterates local sockets with known `sessionId`.
2. Reloads a socket's session fresh through `SessionService.getFreshSessionById` only when that
   socket's revalidation interval is due.
3. Disconnects sockets whose session is missing, not `ACTIVE`, expired, issued by a provider other
   than the one the push-feed handshake filter validates under, or owned by a different user.
4. Sends `tokenExpiredChannel` to each socket without a session whose token `exp` is before now, then
   disconnects it. A socket whose token has no `exp` is not bounded by expiry.
5. For each user holding a socket without a session, checks that the user still exists
   (`PushFeedUserPresence`, a cached lookup) and disconnects all their sockets when not. A failed
   lookup is not a deletion; the next pass tries again.

This is the fallback when there is no cross-pod pub/sub. With JDBC and no pub/sub, a socket on a
remote node is closed within the validator interval instead of immediately; for a deleted user it
is the interval plus the 30 s entity cache.

The UI retries a server close only when `tokenExpiredChannel` came first: it reconnects with the
token it holds now, which it renews before `exp`. Every other server close is final
(ADR:2026-11-26-a-push-feed-socket-without-a-session-ends-when-its-token-expires-or-its-user-is-deleted).

A security reload that changes the configured provider closes every socket on that server, with or
without a session (`closeSocketsOnProviderSwitch`). A socket whose handshake was validated just
before the switch can register after that close; registration compares the provider stamped at the
handshake (`AuthProvider` header) with the one the handshake filter validates under now
(`SocketAddressFilter.validatingProvider`) and closes the socket on a mismatch. Registration and the
sweep read the filter rather than the published configuration because a reload publishes before it
initializes the new authenticator and rolls back if that fails; only a reload that succeeded
rebuilds the filter, so a failed reload closes no socket.

## 9. End-to-End Flow

```mermaid
flowchart TD
  Browser["Browser / UI"]
  NodeA["OpenMetadata Pod A"]
  NodeB["OpenMetadata Pod B"]
  AuthHandlers["Auth handlers<br/>Basic / LDAP / SAML / OIDC"]
  SessionServiceA["SessionService A"]
  SessionServiceB["SessionService B"]
  Store[("Shared SessionStore<br/>JDBC user_session or Redis")]
  JwtFilter["JwtFilter"]
  SocketFilter["SocketAddressFilter"]
  WebSocketManagerA["WebSocketManager A"]
  WebSocketManagerB["WebSocketManager B"]
  PubSub["Cache invalidation pub/sub<br/>optional"]
  Validator["WebSocketSessionValidator<br/>default 60s, min 15s"]

  Browser -->|"login / callback"| NodeA
  NodeA --> AuthHandlers
  AuthHandlers --> SessionServiceA
  SessionServiceA -->|"create PENDING or ACTIVE<br/>activate pending<br/>encrypt refresh tokens"| Store
  SessionServiceA -->|"Set-Cookie: OM_SESSION"| Browser
  AuthHandlers -->|"JWT with sessionId"| Browser

  Browser -->|"API request<br/>Bearer JWT(sessionId)"| NodeB
  NodeB --> JwtFilter
  JwtFilter --> SessionServiceB
  SessionServiceB -->|"fresh session lookup"| Store
  JwtFilter -->|"allow only ACTIVE + unexpired + matching username"| NodeB

  Browser -->|"websocket handshake<br/>Authorization + OM_SESSION"| NodeB
  NodeB --> SocketFilter
  SocketFilter -->|"validate JWT principal<br/>resolve user UUID<br/>validate session"| SessionServiceB
  SocketFilter -->|"inject UserId + SessionId"| WebSocketManagerB
  WebSocketManagerB -->|"track user -> sockets<br/>track socket -> session"| WebSocketManagerB

  Browser -->|"logout / revoke"| NodeA
  NodeA --> SessionServiceA
  SessionServiceA -->|"mark REVOKED"| Store
  SessionServiceA -->|"local disconnectForSession"| WebSocketManagerA
  SessionServiceA -->|"publish session invalidation"| PubSub
  PubSub -->|"remote disconnectForSession"| WebSocketManagerB

  Validator --> WebSocketManagerB
  WebSocketManagerB -->|"fresh validate socket sessions"| SessionServiceB
  SessionServiceB --> Store
  WebSocketManagerB -->|"disconnect inactive sockets"| Browser
```

## 10. Consistency Model

### 10.1 API Requests

For tokens with `sessionId`, the session store is authoritative. A revoked or expired session is
rejected on the next API request that uses that token.

For tokens without `sessionId`, existing stateless behavior is preserved.

### 10.2 Refresh

Refresh uses optimistic compare-and-set on `version`, so only one node can hold the refresh lease
for a session at a time.

JDBC implements this through the session repository update path. Redis implements it with a Lua CAS
script over the stored session JSON. The Redis script also removes the session ID from all
non-terminal per-user status indexes and adds it to the target non-terminal index before returning,
so the JSON write and index movement succeed or fail together.

### 10.3 WebSockets

Websocket consistency has two layers:

- event-driven disconnect through local revocation listeners and optional cache invalidation pub/sub
- polling-based validation with a `60s` default interval and `15s` minimum

The event path is immediate when revocation or a user delete occurs on the same pod or pub/sub
delivers the remote event. The polling path bounds staleness when pub/sub is unavailable, and each
socket is fresh loaded at most once per validation interval.

A socket without a session is bounded by its token: it closes at the first pass after `exp`, so at
most one interval late. Its user's deletion closes it at once on the pod that ran the delete, on
peers through pub/sub, and on peers without pub/sub at the next pass after the entity cache drops
the user.

## 11. Operational Characteristics

| Path | Store behavior |
| --- | --- |
| Login | create active or pending session |
| OIDC/SAML callback | fresh load pending session, expire pending session, create active session |
| Session-bound API request | fresh load session by `sessionId` |
| Refresh | load session, acquire CAS lease, complete CAS update |
| Logout | fresh load session, CAS revoke, clear cookie |
| WebSocket handshake | validate JWT, optionally fresh load cookie session |
| WebSocket validator | throttled fresh load for each tracked socket with `sessionId`; cached user lookup for each user holding a socket without one |
| User delete | close the user's sockets on this pod, publish a `"session"` revoke without a session ID |

Redis deployments should monitor Redis availability as auth-critical infrastructure. When Redis is
configured for sessions, the service refuses to start without it.

## 12. Security Properties

1. `OM_SESSION` is opaque and high entropy.
2. `OM_SESSION` is written as an HTTP-only cookie.
3. Provider refresh tokens and OpenMetadata refresh tokens are encrypted at rest.
4. Refresh tokens are not returned to the browser by server-managed auth flows.
5. Pending-session activation issues a brand-new active session ID.
6. Session-bound JWTs are invalid once the backing session is revoked, expired, deleted, or owned by
   a different user.
7. Secure websocket mode derives socket user identity from the JWT principal, not from query params.
8. Websocket logs do not include initial headers or bearer tokens.
9. Revocation targets the revoked session instead of disconnecting every socket for the user.
10. Identity-provider tokens are accepted only when their audience names a configured client and,
    for confidential clients, their issuer is the provider's discovery issuer: providers such as
    Google and Entra ID sign every application's tokens with the same keys.

## 13. Test Coverage

Relevant unit coverage includes:

- `SessionServiceTest`
- `SessionCookieUtilTest`
- `SessionTimeoutResolverTest`
- `OidcProviderTokenRefresherTest`
- `ProviderTokenValidatorTest`
- `SessionStoreContractTest`
- `RedisSessionStoreTest`
- `JwtFilterTest`
- `BasicAuthServletHandlerTest`
- `LdapAuthServletHandlerTest`
- `SamlAuthServletHandlerTest`
- `AuthenticationCodeFlowHandlerTest`
- `SocketAddressFilterTest`
- `WebSocketManagerTest`

Relevant integration coverage includes:

- `SessionMultiNodeIT`
- `SessionRedisMultiNodeIT`
- `SessionMultiNodeCluster`

Important scenarios covered or expected from this suite:

- login on one node and refresh/logout on another
- pending OIDC/SAML callback state loaded from shared session storage
- refresh lease contention
- stale cache behavior after revocation
- Redis-backed cross-node sessions
- websocket principal binding
- per-session websocket disconnect
- session-bound JWT rejection for revoked sessions
- provider refresh-token grant outcomes: renewed with and without rotation, with and without an ID
  token, rejected (`invalid_grant`, `invalid_token`), no verdict (5xx, timeouts, parse errors,
  `invalid_client`, `unauthorized_client`) (`OidcProviderTokenRefresherTest`)
- a refresh returns the provider's next ID token and its expiry; a rejected grant, a session without
  a provider refresh token, or a renewal without a usable ID token answers `401` and revokes; no
  verdict answers `503` and keeps the session; `endSessionWithProvider` no longer decides whether
  the provider's refresh token is kept; an expired OpenMetadata refresh token answers `401`, not
  `500` (`AuthenticationCodeFlowHandlerTest`)
- provider tokens issued to another client or by another issuer are rejected, including a
  multi-tenant Entra issuer filled in from the token's tenant (`ProviderTokenValidatorTest`,
  `JwtFilterTest`)
- a renewed or rescheduled provider grant never moves `expiresAt` (`SessionServiceTest`); the
  provider tokens and schedule round-trip through the store (`SessionStoreContractTest`)

## 14. Tradeoff Resolutions

1. Session-bound browser API requests intentionally reload session state on JWT validation. This is
   the chosen correctness boundary: logout and revocation are observed on the next browser API
   request instead of waiting for access-token expiry.
2. Tokens without `sessionId` remain on existing JWT semantics. This preserves PAT, bot, public OIDC,
   and rolling-upgrade compatibility. New server-managed auth responses include `sessionId`.
3. Non-secure websocket mode remains query-param based only for backward compatibility. Production
   deployments should keep secure websocket connections enabled so `SocketAddressFilter` derives the
   socket user from the JWT principal and records the session ID.
4. The active-session cap is now configurable with
   `authenticationConfiguration.maxActiveSessionsPerUser` and
   `AUTHENTICATION_MAX_ACTIVE_SESSIONS_PER_USER`; the default remains `5`.
5. Secure, session-managed websocket handshakes now record a session ID from the JWT claim or
   `OM_SESSION` cookie. The validator checks those sockets on a configurable interval with a `60s`
   default and `15s` minimum; sockets without session IDs (public-client SSO, bot and personal access
   tokens) are bounded by their token's `exp` and their user's continued existence, not a session
   (ADR:2026-11-26-a-push-feed-socket-without-a-session-ends-when-its-token-expires-or-its-user-is-deleted).
6. Cross-pod websocket revocation has two paths: cache invalidation pub/sub for immediate targeted
   disconnects when available, and the configurable websocket validator as the bounded-staleness
   fallback for JDBC-only deployments.
