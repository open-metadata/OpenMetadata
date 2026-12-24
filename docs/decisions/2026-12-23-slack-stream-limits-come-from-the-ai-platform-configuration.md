# Slack stream limits come from the AI platform configuration

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Vishnu Jain, Pere Miquel Brull
- **Guard:** reviewer
- **Related:** open-metadata/openmetadata-collate#10050,
  https://docs.slack.dev/reference/methods/chat.appendStream

## Context

Collate streams AI answers into Slack, and Slack caps a streamed message at 12,000 markdown
characters in total. Collate had that cap in code. Review asked for it in configuration, so a wrong
value can be fixed without a release, and every other AI Platform setting is loaded from
`openmetadata.yaml` into `AiPlatformConfiguration`, which rejects unknown keys.

## Decision

`aiPlatformConfiguration.slackStream.textLimit` (default 12000) sets how much text Collate streams
into one Slack message, and `stopTextReserve` (default 200) how much of it stays free for the status
line sent when the stream ends on a timeout or error. OpenMetadata only defines the fields and never
reads them; Collate reads them at startup. A missing `slackStream` block means the defaults.
`aiPlatformConfiguration` is not validated at load, so Collate itself refuses a `textLimit` that
leaves no room after `stopTextReserve`.

## Consequences

A deployment changes the limits through its `openmetadata.yaml` or the env vars Collate maps them
to. Removing or renaming the fields breaks Collate's startup, so they change only together with
Collate.
