# MCP registration is operator-controlled and administrators can revoke a whole client

- **Status:** Accepted
- **Revisions:** v1 2026-11-12 (initial) · v2 2026-11-12 (error callbacks and proxy attribution) · v3 2026-11-12 (administrator controls) · v4 2026-11-13 (token inventory and revocation) · v5 2026-12-16 (connections view, per-user revocation and the clients list count) · v6 2026-12-16 (usage rows name their credential)
- **Deciders:** Mohit Yadav
- **Guard:** `McpClientPolicyTest`, `McpOAuthClientResourceTest`, `McpGrantRevocationSqlIT`, `McpOAuthClientIT`, `AuthorizationHandlerTest`, `UserSSOOAuthProviderTest`, `OAuthHttpStatelessServerTransportProviderTest`, `McpConnectionServiceTest`, `McpConnectionResourceTest`, `McpGrantRevocationSqlIT`, `McpConnectionIT`, `AppRepositoryWindowedExtensionTest`, `McpCallerTest`, `McpUsageRecorderTest`
- **Related:** ADR:2026-10-23-mcp-sso-asks-consent-after-the-idp-round-trip, ADR:2026-10-29-mcp-access-tokens-are-stored-so-revoke-reaches-every-server

## Context

SSO consent does not give operators control over anonymous client registrations or a supported way
to inventory and revoke unwanted clients. Client names and callback addresses are supplied by the
registrant; neither is an attestation of trust. A registration is not evidence that tokens were issued.

## Decision

- Keep DCR enabled by default for existing client compatibility. Operators can disable new DCR
  with `dynamicClientRegistrationEnabled`; discovery then omits `registration_endpoint` and POST
  registration fails before its body is parsed. Existing clients remain usable.
- `allowedRedirectHosts` is an exact, case-insensitive HTTPS host allowlist; empty preserves open
  HTTPS registration. No suffix or wildcard matching is performed. Loopback and private-use native
  redirects have independent switches, both enabled by default for desktop compatibility.
- Reject redirect userinfo, fragments, missing web hosts, invalid ports, and redirect strings longer
  than 2048 characters. Check policy at registration, authorization, SSO consent, code issuance, and error callbacks.
  Rejected callbacks receive neither an error redirect nor a return link.
  Policy changes do not silently revoke issued grants; operators remove the client to revoke them.
- Rate limits trust forwarding headers only from loopback peers and use the rightmost validated,
  canonical IP address. Local proxies must append or overwrite the connecting client address;
  untrusted prefixes never select a quota. Invalid values fall back to the peer.
- Admin-only `GET /api/v1/mcp/clients` returns credential-free inventory, registration time and
  callbacks, ordered by client ID. `after` is the last client ID in the previous page; `limit` is
  1–1000 (default 100) to bound memory and response size. Since v5 the response is
  `{data, paging}`: `paging.total` counts every client and `paging.after` is the plain client ID
  to pass back, set only when another page follows.
- Admin-only `DELETE /api/v1/mcp/clients/{clientId}` deletes the client and pending logins in one
  transaction. Existing foreign-key cascades delete authorization codes, access tokens and refresh
  tokens. The database-backed access-token check makes revocation effective across nodes.
- Removal blocks that client ID. It is not a publisher/domain ban: an attacker may register another
  ID while unrestricted DCR remains enabled. Use the registration switch or redirect policy for that.

## Consequences

No database migration or cleanup of existing registrations is performed automatically. Client
removal is destructive for legitimate integrations too: they must register and authorize again.
The separate new-spec feature will add metadata documents and pre-registration; neither is part
of this security patch. Server-side incident investigation remains necessary after deployment.

## Amendment v2 — error callbacks and proxy attribution

The redirect boundary also applies to authorization errors and pending IdP error callbacks.
Local proxies must append or overwrite the actual connecting address in `X-Forwarded-For`;
rate limits use only the validated, canonical rightmost address. This prevents client-supplied
prefixes or equivalent IP spellings from selecting a fresh quota.

## Amendment v3 — administrator controls

The administrator MCP configuration page exposes the existing server enable flag and registration
policy, plus paginated client inventory and confirmed revocation. Availability is enforced before
the transport by the request-time filter, returning 404 as specified in
ADR:2026-11-12-mcp-turns-off-at-request-time. Disabling preserves registration and grant rows; it is
not equivalent to revoking a client. Administrative REST endpoints remain available while disabled.

## Amendment v4 — token inventory and revocation

The client inventory reports active access-token and refresh-token counts at query time. Active
means stored and unexpired; revoked refresh tokens are excluded. Counts are not a live connection
indicator. No token values, hashes or encrypted credentials are selected for this response.

Administrators may call `DELETE /api/v1/mcp/clients/{clientId}/tokens` to revoke all existing tokens,
authorization codes and pending sign-ins while keeping the registration. A known client with no
grants returns 204; an unknown client returns 404. Fresh user authorization remains possible.
The UI distinguishes **Revoke tokens** from **Remove client**, with a confirmation for each.

Issuance and revocation serialize on the client row in the database, across server instances.
The issuance transaction revalidates pending consent or the presented code/refresh token and
performs all grant writes on the same connection. Repositories resolve the transaction-scoped
DAO, cleared in a finally block. An exchange that wins the lock completes before revocation
removes its tokens; an exchange that loses finds its old grant gone. Protocol errors still commit
single-use authorization-code consumption, so an incorrect PKCE verifier cannot retry the code.

Password verification and LDAP calls finish before acquiring the client lock. Login and consent
responses are written only after the grant transaction commits, so slow external services or
browser sockets cannot hold the shared client lock. The pending request is re-read under the lock
to reject revocation during authentication; a client removed before locking produces a 400 response.

## Amendment v5 — connections view and per-user revocation

Admin-only `GET /api/v1/mcp/connections` lists, over a window (`startTs`/`endTs`, default the last
30 days; `limit` 1–1000, default 25; `offset`), one row per user and OAuth client and one per user
and client label, with no new table. OAuth rows come from live grants: a grant is the refresh-token
rows that share one `expires_at` with at least one unrevoked, unexpired row; its earliest row is
the sign-in and its latest the last refresh. Spellings of one name on one client are one row. A
user and client that only a live access token still connects is listed too, with times from its
access tokens: a refresh just before the grant's end issues an access token that outlives the
refresh token, and the cleanup job may delete the expired refresh rows first. Both revoke scopes
delete those access tokens.
Usage rows do not record the token or OAuth client yet, so OAuth rows show the last refresh, not
calls. Other rows group recorded calls by user and User-Agent label: `Bot` when the user is a bot,
linked to the bot that owns the user (a bot's name need not equal its user's), otherwise `Unknown`.
No token values or hashes are selected.

`DELETE /api/v1/mcp/connections/{userName}/clients/{clientId}` ends one user's grant, codes and
waiting consents on one client inside the client lock issuance takes; an unknown client is 404.
User names compare as `revokeAllGrantsOfUser` compares them: plainly on MySQL, `LOWER()` on
PostgreSQL. `DELETE /api/v1/mcp/connections/{userName}` ends every grant of the user: it locks the
user's clients in client ID order, then runs the same revoke as deleting the user, in one
transaction. The lock also covers every client with a pending request not yet tied to a user: a
first Basic Auth sign-in writes its code under the client lock before any saved row names the user,
so the revoke waits for it and ends that code too. Both return 204 and end sessions only; the user
can sign in again.

An `Unknown` row offers revoking the user's personal access tokens through the existing user token
endpoint while the user holds any, with a warning that this also stops their other API use with
those tokens. With none left it shows no action and no "revoked" state: the view cannot tell a
revoked token from one that never existed, so it does not claim either.

Recording the token kind, OAuth client and acting bot per call takes two releases, because servers
of a release read usage rows strictly and Collate's billing and telemetry read them too, so a new
field would fail those reads during a rolling upgrade or after a rollback. This release writes no
new field and reads MCP usage rows leniently (`AppRepository.listAppExtensionInWindowByName`); the
next release writes the fields, and the view can then attribute calls to grants and kinds.

## Amendment v6 — usage rows name their credential

This is the second of the two releases v5 described: it must ship in a later release than v5, never
in the same one or a patch of it. v5 reaches 2.1 through its backport (#40826), so a 2.1 server must be on a
patch that includes it before it meets rows this release writes, whether in a rolling upgrade or
after a rollback. Each MCP usage row now records `tokenKind` (`OAuth`,
`PersonalAccessToken`, `Bot` or `Other`), `oauthClientId` for an OAuth access token, and
`actingBotUser`, the bot user behind an `X-Impersonate-User` call, whose `userName` stays the user it
acted as. The kind comes from the verified token's claims: a user token that names a client is
`OAuth`, since only an MCP client's sign-in issues one; a token the recorder cannot decode is
`Other`, because recording never fails the call it records.

The connections view groups calls by those fields too. An OAuth call joins the row of its live
grant, which then shows calls and last use. Calls through a grant that has ended, revoked or
expired, stay as an OAuth row with no last refresh and no revoke, under the client's registered
name while it exists, until they leave the window, so an administrator can still see what a client
did after it was cut off. Personal access token calls get their own row with the token
revoke. A bot's calls as a user are a `Bot` row on that user, linked to the bot that owns the bot
user. Rows recorded before this release, and `Other` tokens, keep the v5 grouping as `Unknown`, so
for one window after upgrading a user may show an `Unknown` row next to a `PersonalAccessToken` row
for the same client label.
