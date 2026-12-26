# Login redirect targets come from configuration, and the UI landing page is trusted with and without the base path

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** a-kash-singh
- **Guard:** `AuthenticationCodeFlowHandlerTest` (`requireRedirectUri_trustsTheLandingUnderTheCallbackBasePath`, `requireRedirectUri_rejectsAnyOtherPathOnTheCallbackHost`), `SamlAuthServletHandlerTest` (`handleLogin_trustsAuthCallbackRouteUnderTheAcsBasePath`, `handleLogin_rejectsAuthCallbackUnderAnotherPathOnTheAcsHost`, `handleLogin_rejectsAuthCallbackUnderAnApiCallbackAcs`)
- **Related:** #26551, #26311

## Context
A login round-trip ends by redirecting the browser to the `redirectUri` it started with, so the
server checks that value against a set of trusted targets. Under a base path
(`BASE_PATH=/openmetadata/`) the UI lands on `<origin>/openmetadata/auth/callback`, which the set
did not contain. `serverUrl` cannot be relied on for it: it is often left at its localhost default
(#26311), and the SAML set never reads it.

## Decision
- Every trusted target is derived from configuration. Nothing is read from the request, so no
  header or parameter can add a target.
- The UI landing page is trusted at `<origin>/auth/callback` and at `<origin><base>/auth/callback`:
  - OIDC: `<base>` is the path of the configured callback URL minus its trailing `/callback`.
  - SAML: `<base>` is the path of the ACS URL minus `/api/v1/saml/acs`, or minus `/callback` (the
    two forms `SamlValidator` accepts). A `/callback` ACS whose remaining path contains `/api/`
    names no base path, and no landing page is trusted under it.
- The origin-only entry stays trusted, because deployments redirect the bare `/auth/callback` to
  the base path at their ingress.
- Any other path on the host stays refused.

## Consequences
SSO works under a base path without changing `serverUrl` or adding
`additionalTrustedRedirectUris`. A wrong callback or ACS URL already breaks login at the identity
provider, so deriving trust from them adds no target an administrator did not configure. Revisit
this if the UI's landing route moves, or if a third ACS form is accepted.
