# Sign-in ignores a configured OIDC prompt=none and max_age=0, and Test Login reads them the same way

- **Status:** Accepted
- **Revisions:** v1 2026-12-07 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `AuthenticationCodeFlowHandlerTest` (`normalizePrompt_treatsBlankAndNoneAsUnset`,
  `normalizeMaxAge_treatsBlankAndZeroAsUnsetAndKeepsPositiveValues`,
  `handleLogin_configuredPromptNone_isNotSent`); `TestLoginOidcHandlerTest`
  (`authorizeDropsPromptNoneButKeepsADeliberatePrompt`); `SsoOidcConfidentialLoginIT` (OC-05, a
  configured prompt=none or max_age=0 never reaches the provider)
- **Related:** #34967, #32671

## Context
The confidential OIDC login sent the configured `prompt` to the identity provider on every
sign-in, `none` included. With `prompt=none`, a user without a live provider session gets
`login_required`. The callback sends the browser to `/signin` without a reason code, so
auto-redirect starts the same request again and the user loops. Without auto-redirect, they can
never reach the provider's login form. Test Login dropped `prompt=none` before redirecting, so it
passed on a configuration that loops for real users. `max_age=0` had the same split until the live
login started ignoring it.

## Decision
- `AuthenticationCodeFlowHandler.normalizePrompt` treats a configured `none` as unset and logs a
  warning, the same way `normalizeMaxAge` treats `0`. Every other configured prompt (`login`,
  `consent`, `select_account`) is admin policy and is still sent, to browser and MCP sign-ins alike.
- The single silent re-authentication that the browser asks for itself (`?prompt=none` on the
  login request) is unchanged. It is the only way `prompt=none` reaches the provider, and its
  `login_required` answer falls back to an interactive sign-in.
- Test Login builds its authorization request through the same two normalizers and has no rules
  of its own, so it fails or passes on what users will actually send.

## Consequences
A user with a live provider session still signs in without a prompt, because the provider reuses
its session when no prompt is sent. A user without one sees the provider's login form instead of a
loop. An administrator can no longer require that sign-ins only succeed from an existing provider
session (for example, only from an identity-provider dashboard tile). Revisit this if that
becomes a real requirement; it would need its own setting and a sign-in page that explains the
refusal.
