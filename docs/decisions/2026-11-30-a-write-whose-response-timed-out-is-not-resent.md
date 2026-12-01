# A write whose response timed out is not resent, and deleteStale is sent once

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial)
- **Deciders:** harshsoni2024
- **Guard:** `ingestion/tests/unit/test_ometa_client_resilience.py` (`test_write_is_not_resent_after_its_read_timed_out`, `test_write_on_a_dropped_connection_is_resent`, `test_write_whose_tls_handshake_timed_out_is_resent`, `test_request_sent_once_is_not_resent_after_it_went_out`, `test_request_sent_once_whose_tls_handshake_timed_out_is_resent`, `test_request_sent_once_whose_connection_never_opened_is_retried`), `ingestion/tests/unit/topology/test_delete_stale.py` (`TestStaleDeleteIsSentOnce`)
- **Related:** #39361, #39304

## Context

The REST client's urllib3 transport retry resent a request once after a read timeout. It did this for
every method in urllib3's default allowed set, PUT and DELETE included. A read timeout does not mean
the server dropped the request. `DELETE /<entities>/deleteStale` deletes within the request, keeps
going after the client stops waiting, and commits each row on its own. For a scope whose stale
backlog ran past the 300-second read timeout, the client sent the call again at once. The server ran
a second pass over the same rows alongside the first, and the client gave up after twice the
timeout. Behind a gateway with a shorter timeout, the client's 503/504 retries resend the call up to
three more times. A proxy that closes the connection mid-call instead of answering gets it resent
too: urllib3 counts a dropped connection as a read error, and assumes the server may have started
the request.

## Decision

- After a read timeout, the transport resends only GET, HEAD, OPTIONS and TRACE (`TransportRetry`).
  A dropped connection is still retried for every method urllib3 allows. So is a TLS handshake that
  timed out: urllib3 reports it as a read timeout, but no request was sent.
- `deleteStale` is sent once. The per-call `retries=0` stops its 503/504 retries, and `sent_once()`
  stops the transport from resending it after any failure once it went out, a dropped connection
  included. A connection that never opened, or a TLS handshake that timed out, is still retried,
  since nothing was sent.
- Only a 404 to `deleteStale` means an older server and falls back to the legacy client-side delete.
  A call that gets no result fails instead. For example, a gateway error whose body the client
  cannot read returns nothing, and falling back on it would start a second pass, client-side.
- A caller whose write is safe to repeat retries it itself. A write that must not run twice goes
  inside `sent_once()`.

## Consequences

A long write that times out fails once instead of running twice. Whatever a failed `deleteStale`
left, the next run deletes, since it lists only live entities. There are two costs. A PUT sent over
a silently severed connection, which the server never received, now fails after the read timeout
instead of being resent; TCP keepalive makes that rare. On this branch that includes the final
pipeline status write, which retries by itself only on main (#38310): here the run logs the error,
and the stored status can stay `Running`. And a `deleteStale` that meets a 503 or a dropped
connection, as during a rolling restart, is not retried in the same run. Other writes are still
resent after a dropped connection, so one the server had started can run twice. Bounding the work
of each `deleteStale` call so a large backlog finishes within the timeout is separate work.
