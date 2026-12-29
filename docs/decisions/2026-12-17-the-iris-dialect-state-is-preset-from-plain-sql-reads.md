# The IRIS dialect state is preset from plain SQL reads

- **Status:** Accepted
- **Revisions:** v1 2026-12-17 (initial)
- **Deciders:** The connector's authors
- **Guard:** `test_iris.py` (the version and dictionary-access tests) and `test_iris_access_guard.py`
- **Related:** [OpenMetadata #21743](https://github.com/open-metadata/OpenMetadata/issues/21743); the two limitations are
  described, with reproductions, at
  [https://github.com/musketeers-br/openmetadata-intersystems-iris-connector/blob/main/GAP-REPORT.md#gap-004--dialect-reads-the-server-version-through-the-native-api](https://github.com/musketeers-br/openmetadata-intersystems-iris-connector/blob/main/GAP-REPORT.md#gap-004--dialect-reads-the-server-version-through-the-native-api)
  and
  [https://github.com/musketeers-br/openmetadata-intersystems-iris-connector/blob/main/GAP-REPORT.md#gap-005--dialects-dictionary-access-probe-is-true-for-every-login](https://github.com/musketeers-br/openmetadata-intersystems-iris-connector/blob/main/GAP-REPORT.md#gap-005--dialects-dictionary-access-probe-is-true-for-every-login)

## Context

The official dialect reads the server version through the Native API, which needs an execute privilege a plain SQL login
does not hold. Its probe for dictionary access is true for every login, so it joins the class dictionary even for a login
that cannot read it. Either one fails an ingestion that the documented least-privilege login should complete.

## Decision

`iris/connection.py` sets two attributes the dialect already defines, once, when the engine is created and before its
first pooled connection, from one short-lived connection with the same credentials: `server_version_info`, from a plain
`SELECT $ZVERSION`, and the dictionary-access flag, from a real read of the dictionary. It is one function. There is no
SQL rewriting, no patching of the dialect's methods and no subclass.

## Consequences

- A login with `SELECT` on the target schemas ingests every feature.
- It costs one extra connection per engine.
- It is removed, the minimum dialect version raised and the gap closed, when a dialect release fixes the matching limit.
  A test flags a change of the pinned dialect version so the presets are re-evaluated.
- The dialect's other defects are reported, not patched.
