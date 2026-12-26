# A task or announcement alert is scoped by the asset the task or announcement is about

- **Status:** Accepted
- **Revisions:** v1 2026-12-25 (initial)
- **Deciders:** manerow
- **Guard:** `AlertsRuleEvaluatorThreadScopeTest`, `TaskAlertFiltersIT`
- **Related:** #30558, #30555,
  ADR:2026-11-03-reading-an-entity-announcement-needs-view-on-its-asset

## Context
Alerts on `task` could only be filtered by mentioned users, and alerts on `announcement` not at all,
so every such alert notified about every task or announcement in the platform. Offering them the
filters asset alerts have is not enough by itself: a task is named `TASK-00042` and has no owners,
and an announcement is named after itself, so an owner or FQN filter on them would never match.

## Decision
- `filterByFqn` matches a task or an announcement on its own FQN or on the FQN of the asset it is
  about, that asset's descendants included, as it does for a conversation.
- `filterByOwnerName` matches a task on the current owners of the asset it is about. An announcement
  keeps matching on its own stored owners, which it takes from its asset when it is written.
- `filterByDomain` is unchanged: both already store the domains of their asset.
- An announcement's asset is compared by the name in its `entityLink` and never read from it.
- `filterByGeneralMetadataEvents` is not offered: it matches changes to a description or tags, which
  is not what happens to a task or an announcement.
- `matchAnySource` still sees `task` and `announcement`, not the type of the asset.

## Consequences
- The rule belongs to the filters, not to the source. An alert on every source that includes an owner
  or an FQN now also receives the tasks and announcements about the matching assets, and one that
  excludes them stops receiving those. Conversations already behaved this way.
- A rename leaves the old name in an announcement's `entityLink`, so an FQN filter goes on matching
  it by the old name.
- The alert form searches every asset for the FQN filter of these sources.
