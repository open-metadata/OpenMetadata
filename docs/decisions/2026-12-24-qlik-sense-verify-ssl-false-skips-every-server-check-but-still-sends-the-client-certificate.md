# In the Qlik Sense connector `verifySSL: false` skips every check of the server, the host name included, but still sends the client certificate

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** Contributor implementation for #23074
- **Guard:** `ingestion/tests/unit/source/dashboard/qliksense/test_client.py`
- **Related:** open-metadata/OpenMetadata#23074, `qlikSenseConnection.json` `verifySSL`

## Context
The Qlik Sense connector always checked the server certificate against the configured root
certificate. A server with a self-signed certificate was refused, unless that same certificate was
given as the root certificate, and `validateHostName: false` did not change that.

## Decision
- The Qlik Sense connection has a boolean `verifySSL`, **default `true`**. A connection without the
  field, or with a blank value, is verified as before.
- With `false`, any server certificate is accepted and the root certificate is not read. The host
  name is not checked either, even with `validateHostName: true`: Python refuses to check the host
  name without verifying the certificate.
- With `false`, the client certificate is still sent, because Qlik authenticates the client with it.
- The field is a boolean, as in Grafana and Rill, and not the shared `no-ssl`/`ignore`/`validate`
  enum: here the scheme of `hostPort` (`wss` or `ws`) decides whether TLS is used, and
  `certificates` already holds the root certificate to validate against.

## Consequences
- Upgrading changes nothing for existing services; skipping the check is opt-in.
- With `false`, traffic is encrypted but nothing proves which server answers. Giving the
  self-signed certificate as the root certificate remains the safer choice.
- Changing the default, or moving to the shared enum, needs a new record.
