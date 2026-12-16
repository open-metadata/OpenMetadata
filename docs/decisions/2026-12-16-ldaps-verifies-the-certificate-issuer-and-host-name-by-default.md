# LDAPS verifies the certificate issuer and host name by default

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** manerow
- **Guard:** `LdapUtilTest`
- **Related:** none

## Context

LDAP login over SSL offers four trust store types (`JVMDefault`, `CustomTrustStore`, `HostName`,
`TrustAll`), each with its own certificate checks. The defaults decide what a deployment gets when it
turns SSL on and sets nothing else, and the shipped configuration files and the schema have to agree
on them.

## Decision

- The shipped default trust store type is `JVMDefault`.
- `verifyHostname` and `examineValidityDates` default to `true` in the schema and in the shipped
  configuration files. An admin turns a check off by setting it to `false`.
- Every type except `TrustAll` accepts only a certificate whose issuer is trusted: `HostName` checks
  the configured host names in addition to the JVM's trusted issuers, not instead of them.
- `TrustAll` stays available for development, and the server logs a warning when it builds the LDAP
  connection pool with it.

## Consequences

A directory with a self-signed or internal CA certificate needs `CustomTrustStore` with that CA. In
the default `AUTO` config source mode, the deployment settings reconciliation applies a changed file
default to an install that never set the value and whose stored login provider matches the
deployment's, so these defaults reach such installs on upgrade, and the release that ships them
carries an upgrade note. `DB` mode keeps the stored values. Revisit only if a type gains its own way to establish trust.
