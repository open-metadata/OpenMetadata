# LDAPS verifies the certificate issuer and host name by default

- **Status:** Accepted
- **Revisions:** v1 2026-12-16 (initial)
- **Deciders:** manerow
- **Guard:** `LdapUtilTest`, `SettingsMergeTest`
- **Related:** none

## Context

LDAP login over SSL offers four trust store types (`JVMDefault`, `CustomTrustStore`, `HostName`,
`TrustAll`), each with its own certificate checks. The defaults decide what a deployment gets when it
turns SSL on and sets nothing else, and the shipped configuration files and the schema have to agree
on them.

## Decision

- The shipped configuration files and the Helm chart's values set the trust store type to
  `JVMDefault` and `verifyHostname` and `examineValidityDates` to `true`. An admin turns a check off
  by setting it to `false`.
- In the schema, a missing `verifyHostname` or `examineValidityDates` means off (`false`). The
  configuration files turn the checks on by writing `true`; a missing value never does.
- Every type except `TrustAll` accepts only a certificate whose issuer is trusted: `HostName` checks
  the configured host names in addition to the JVM's trusted issuers, not instead of them.
- `TrustAll` stays available for development, and the server logs a warning when it builds the LDAP
  connection pool with it.

## Consequences

A directory with a self-signed or internal CA certificate needs `CustomTrustStore` with that CA. In
the default `AUTO` config source mode, the deployment settings reconciliation applies the new file
values to an install whose stored login provider matches the deployment's and whose stored value
still equals what the file last applied, so they reach such installs on upgrade, and the release that
ships them carries an upgrade note. `DB` mode, and a trust store edited in the UI, keep the stored
values: a check that was never stored stays off. The `HostName` issuer check is code and applies in
every mode. Revisit only if a type gains its own way to establish trust.
