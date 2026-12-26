# A configured acr_values is a sign-in requirement, checked against the ID token's acr claim

- **Status:** Accepted
- **Revisions:** v1 2026-11-28 (initial)
- **Deciders:** deepinsight coder
- **Guard:** `AuthenticationCodeFlowHandlerTest`, `TestLoginOidcHandlerTest`,
  `SsoOidcCallbackHardeningIT` (OC-29, OC-30)
- **Related:** #34096, ADR:2026-10-30-confidential-oidc-callback-takes-only-the-code,
  ADR:2026-11-12-a-failed-sso-sign-in-returns-to-the-sign-in-page

## Context
A confidential OIDC client sends the `acr_values` set in its custom params (`customParamKeyN` =
`acr_values`) on the browser's `/authorize` redirect, and the browser can edit that URL. Identity
providers treat `acr_values` as a voluntary request (OIDC Core 1.0 §3.1.2.1): a person who
downgrades or removes it is authenticated at the weaker level, and the ID token's `acr` claim says
so. The callback never read `acr`, so a password-only sign-in got a session on a deployment that
asked for multi-factor (#34096).

## Decision
- When `acr_values` is configured, the confidential OIDC callback (browser and MCP sign-in) and
  Test Login refuse an ID token whose `acr` claim is missing, blank, not a string, or not exactly
  one of the configured whitespace-separated values. The comparison is exact and case-sensitive.
- A refusal ends like a state, nonce or issuer mismatch: the callback answers 500 and no session is
  created.
- There is no setting to turn the check off. An `acr_values` a deployment configures is a
  requirement, not a hint.
- Token refresh and bearer-token verification do not check `acr`. OIDC Core 1.0 §12.2 lets a
  provider leave `acr` out of a refreshed ID token, and the session being renewed passed the check
  when it signed in.

## Consequences
- A deployment that sets `acr_values` with a provider that ignores it, or that answers with its own
  identifiers (Entra ID v2 tokens carry no `acr`), cannot sign in after upgrading. Test Login shows
  the mismatch before a configuration is saved; the fix is to list the `acr` values the provider
  returns, or to remove `acr_values`.
- A per-deployment way to relax this would be a new, explicit setting, recorded as an amendment;
  the default stays strict.
