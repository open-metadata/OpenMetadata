# SAML strict mode checks Destination and Recipient against the configured ACS URL

- **Status:** Accepted
- **Revisions:** v1 2026-11-27 (initial)
- **Deciders:** Mohit Yadav
- **Guard:** `SamlResponseValidatorTest` (`strictModeComparesDestinationAndRecipientWithTheConfiguredUrl`,
  `strictModeStillRejectsAResponseAddressedToAnotherAcs`),
  `SamlAuthServletHandlerTest#handleCallback_strictModeAcceptsAResponseThatATlsTerminatingProxyForwardedOverHttp`,
  `TestLoginSamlHandlerTest#strictModeAcceptsAResponseThatATlsTerminatingProxyForwardedOverHttp`
- **Related:** ADR:2026-11-10-saml-security-settings-mean-what-the-form-shows,
  ADR:2026-10-19-mcp-oauth-discovery-stays-inside-the-base-path

## Context
In strict mode java-saml compares a response's `Destination`, and the `Recipient` of its bearer
`SubjectConfirmationData`, with the URL the request arrived on (`HttpServletRequest.getRequestURL()`).
When TLS ends at a load balancer or ingress, the server sees the identity provider's post to
`https://host/callback` arrive at `http://host/callback`: the connector ignores `X-Forwarded-*`
unless `SERVER_USE_FORWARDED_HEADERS` is set, and Dropwizard's default is off. Every response was
then rejected ("The response was received at http://… instead of https://…"), on the live login and
on Test Login. Strict Mode is also the only way to require signed messages or assertions
(ADR:2026-11-10-saml-security-settings-mean-what-the-form-shows), so a deployment behind such a
proxy could not require them.

## Decision
Every path that hands java-saml a SAML response (the live ACS and Test Login) has it check
`Destination` and `Recipient` against the configured ACS URL (`sp.acs`), through
`SamlResponseValidator.atConfiguredAcs`, never against the request URL. Outside strict mode,
`SamlResponseValidator.validate` already compares `Destination` with the same configured URL.

## Consequences
- Strict Mode works behind a TLS-terminating proxy without forwarded headers, and a response
  addressed to any other URL is still rejected.
- Turning on forwarded headers was not made the fix: it makes the server trust client-supplied
  `X-Forwarded-*` on every request unless the proxy overwrites them, and each deployment would have
  to know to set it. Rebuilding the URL from those headers in the SAML handler was rejected for the
  same reason (ADR:2026-10-19-mcp-oauth-discovery-stays-inside-the-base-path).
- A new code path that processes SAML responses must go through `atConfiguredAcs`. Revisit if
  OpenMetadata ever accepts SAML responses at more than one ACS URL.
