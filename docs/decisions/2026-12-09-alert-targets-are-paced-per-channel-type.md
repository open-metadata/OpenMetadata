# Alert targets are paced per channel type, at the provider's documented limit

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial) · v2 2026-12-10 (the wait goes through a sleeper; the refusal is carried by the failed send) · v3 2026-12-10 (a rate is above zero) · v4 2026-12-10 (only a timeout is no answer)
- **Deciders:** Adrià Manero
- **Guard:** `TargetBucketTest`, `TargetPacingTest`, `NoAnswerTest`, `AlertLogConsumerPacingTest`, `ConfiguredRatesTest`, `RefusalTest`, `AlertDeliveryDefaultsTest`, `AlertDeliverySettingsCheckTest`
- **Related:** ADR:2026-12-09-change-event-consumers-run-on-their-own-runtime

## Context

An alert sends one message per matching event. A burst of changes (an ingestion run, a bulk edit)
sends hundreds of messages to the same Slack channel or Teams webhook in seconds. The providers
throttle a channel well below that, answer 429, and the alert records every refused message as a
failure. Nothing slowed the sends down, so a burst failed in full.

## Decision

- **Each target has a token bucket**, keyed by the target (a webhook URL or channel), shared by
  every alert on the server that sends to it. A send first asks how long it would wait; only a send
  that goes takes a permit. The bucket holds one send or one second's worth, whichever is more, so
  there is no long burst.
- **The rate is set per channel type**, never per destination. The defaults are each provider's
  documented limit for one channel, space or webhook, stated by each channel (`Channel.documentedMessagesPerSecond`):

  | Channel type | Default | Source |
  | --- | --- | --- |
  | Slack | 1 message a second | Slack's rate limits page: incoming webhooks, "1 per second", short bursts allowed (docs.slack.dev/apis/web-api/rate-limits) |
  | Google Chat | 1 message a second | Google Chat webhooks share the per-space quota of 1 write a second (developers.google.com/workspace/chat/quickstart/webhooks and /limits) |
  | Microsoft Teams | 4 messages a second | Teams incoming webhooks through Workflows: "more than four requests ... in a second" are throttled (learn.microsoft.com/en-us/microsoftteams/platform/webhooks-and-connectors/how-to/add-incoming-webhook) |
  | Webhook, Email | not paced | no documented limit |

  An admin changes them in the `alertDeliverySettings` system setting (`messagesPerSecond` by
  channel type); a server applies a change within 10 seconds, the longest it keeps the setting
  before reading it again. A channel type without a value is not paced. A rate is above zero: the
  settings write refuses one that is not with a 400, and a server reading one stored before that
  check paces that channel type as if it had no value. Each server applies the rate on its own, so
  N servers may send up to N times the rate.
- **A refusal slows the target down.** A 429 or 503 halves the target's rate, down to one send an
  hour; each minute without a refusal doubles it back, up to the configured rate. A target of an
  unpaced channel type that refuses is paced from one send a second, halved, and is unpaced again
  once it has grown back to one a second.
- **A target that does not answer in time is slowed down as one that refuses.** A send whose
  connect or read timed out, or whose whole exchange ran past its deadline, halves the target's
  rate the same way. A target that never answers would otherwise hold a worker for every event's
  timeout (at least 10 seconds), and twenty such alerts held every worker of two servers in the
  benchmark. A send that fails fast, on a refused connection, an unknown host or no route to the
  host, held no worker: it fails that event for that target, as before, and slows nothing, so one
  mistyped address never slows its alert's healthy destinations. A target that answers, even with
  an error, is not slowed either. For email, no answer is the mail library's own verdict: a
  connection that timed out within its 20-second session timeout. The alert's 30-second wait for
  an email's outcome running out is not, since it includes time the email queued behind others on
  the server. Every mailbox goes through the one mail server, so once the library says it timed
  out for one recipient of an event, the event's other recipients are not waited on again: they
  fail with its reason.
- **A refused send is retried once** when the target asks for a `Retry-After` under 30 seconds;
  otherwise it is a failure, as before. That short wait is the one deliberate sleep on a worker:
  once per target and event, under 30 seconds.
- **A rate never holds a worker.** An event whose targets are not all due parks the alert's turn
  until they are, and nothing of that event is sent; every target is checked before any permit is
  taken. A parked alert holds no worker.
- **A turn that should stop ends between two events,** even inside a batch, and commits what it
  sent, so a slow target cannot keep a worker for a whole batch past the turn's time.
- **At most 10,000 targets are tracked** on a server; the least recently used is dropped.

## Consequences

- A burst is delivered late rather than refused. Delivery latency for a busy channel grows with the
  burst: 600 events to one Slack channel take ten minutes.
- Pacing is per server. A shared limiter across servers would need a store every send consults; the
  refusal halving covers the gap.
- The Teams limit is for the Workflows webhook as Microsoft's Teams page states it. Power Automate
  also throttles the flow behind it by its own profile limits, which a refusal handles.
- An event waits until every one of its targets is due, so one target that times out on every send
  slows its whole alert, healthy destinations included, to about one event a minute (its rate
  halves on each timed out send and doubles back each quiet minute). Before, that target failed
  each event and the others delivered at once. A target that fails fast, such as a mistyped
  address, does not: it fails each event as before. Failing a slowed target's copy of the event instead would turn delay
  into loss for a target that is slow but alive; keeping a pending copy per target would need
  delivery rows per event and target, a retry queue. Neither is built in this release.
- To revisit: a provider changes its documented limit, or an admin needs a rate per destination, or
  alerts with one dead destination among healthy ones are seen to lag in production.

## Amendment

v2, 2026-12-10: the short Retry-After wait goes through the dispatch's `Sleeper`, which a server
gives as the thread's own sleep, and a target's refusal travels back with the failed send
(`SendFailed`) rather than in a thread-local. The rule is unchanged: one wait under 30 seconds, once
per target and event. See ADR:2026-12-10-alert-consumers-are-given-their-collaborators-never-read-them-from-statics.

v3, 2026-12-10: a rate of zero or below is refused when the setting is written, and one already
stored paces nothing. A rate of zero let one message through and then parked every alert of that
channel type for good, with no failure recorded.

v4, 2026-12-10: only a timeout is no answer: a connect or read timeout, the whole exchange's
deadline, or the mail library's own timeout. A refused connection, an unknown host or no route
fails fast and holds no worker, so it fails that event for that target, as before this record, and
does not slow the target. Slowing it would have slowed every destination of its alert, since an
event waits until all its targets are due.
