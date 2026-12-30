# Task notification templates cut the text that has no maximum length

- **Status:** Accepted
- **Revisions:** v1 2026-12-26 (initial)
- **Deciders:** manerow
- **Guard:** `TaskTemplateSlackLimitTest`, `NotificationTemplateHelperAdvancedTest`
- **Related:** #41684

## Context
Slack refuses a whole message when one section is over 3,000 characters. Comments, resolution
comments and descriptions have no maximum length, and a proposed change holds the old and the new
description in full, so one long text could stop a task notification from being delivered.

## Decision
- The template cuts each of those texts, and the Slack renderer cuts nothing. Only the template
  knows which text can grow, so the outcome, the links and the assignees are always shown.
- Comments, reasons and descriptions are cut at 1,000 characters, each value of a proposed change at
  300, and each list of a proposed change at 10 items followed by how many more there are.
- A text that can hold markup is cut with `{{{processMentions text 1000}}}`, which closes the tags
  the cut leaves open. `truncate` can cut inside a tag, which hides the rest of the message, so it
  is only used for text the template escapes.

## Consequences
- Every channel gets the shortened text, email included. The task link leads to the full text.
- A request that changes many fields at once can still exceed the limit, because the number of
  changed fields is not limited.
