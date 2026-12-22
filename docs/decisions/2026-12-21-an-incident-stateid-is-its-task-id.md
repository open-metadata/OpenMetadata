# An incident's stateId is its task's id, migrated incidents included

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Shailesh Parmar
- **Guard:** `MigratedIncidentStateIdMigrationIT`
- **Related:** [PR #41236](https://github.com/open-metadata/OpenMetadata/pull/41236)

## Context

The v200 migration turns each legacy incident thread into a task that keeps the thread's id, and
leaves the incident's earlier history under another stateId, which the task carries as
`payload.testCaseResolutionStatusId`. After the upgrade, `IncidentTcrsSyncHandler` writes every
status under the task id. One incident's history was split across two stateIds, and a reader of
the payload id saw the pre-upgrade status after an Ack, Assign or Resolve.

The server could have written under the payload id instead. But the incident manager takes a
history record's `stateId` as the task id: it loads the task (`getIncidentTaskByStateId`) and
runs transitions (`transitionIncident`) with it, and `TestCase.incidentId` comes from the latest
record's stateId. Under the payload id those calls fail for every migrated incident.

## Decision

An incident's stateId is its task's id, and its task's `payload.testCaseResolutionStatusId`
names that same id. The sync handler keeps writing under `task.id`.

The 2.2.0 data migration `mergeMigratedIncidentHistoryIntoTaskId` brings migrated incidents in
line: it moves the earlier records onto the task id, rebuilds that incident's
`test_case_incident` row and open periods, and points the payload, live and in the task's version
snapshots, at the task id. It acts only when the earlier history belongs to the task's test case.

1.x opened a new thread on every `Ack`, so two tasks can name one earlier history. The task still
open takes it, or else the newest; the other keeps only its own records.

The step also folds in what the v200 migration copied. Starting a workflow for an open incident wrote
a second `New` under the task id, then repeated the last earlier `Ack` or `Assigned`. Under one id
they would read as the incident being opened and assigned twice. A record is a copy only when it
opens the task id's history and repeats the last earlier status, with the same assignee.

The last copy keeps its record id and takes the content of the record it repeats, time included;
that record and any other copy are deleted. The copy's id must be the one that stays. The incident
list takes each test case's newest record from search and skips one that no longer has a link to
its test case, so deleting the copy would hide an untouched incident until a forced reindex.

Two cases look like a copy or like real activity, and are settled this way:

- **Folded in:** a user's own repeat of the earlier `Ack` or `Assigned`, made because the replay had
  failed. The status it set stays right, but its time and author are lost.
- **Kept:** everything after an earlier `Resolved`, since 2.0 let a user reopen an incident. A
  duplicate thread the upgrade resolved again shows an extra `New` and `Resolved`.

A `New` with no such repeat after an earlier `Ack` or `Assigned` also stays: the upgrade left the
task at `New`.

A severity a user set or cleared on a copy is kept. One nobody edited gives way to the earlier
severity, because the server's classifier guessed it without seeing the earlier severity.

## Consequences

Every reader may treat a stateId and an incident task id as the same value, and
`getIncidentStateId` (payload, else task id) and the task id agree. Earlier test results whose
`incidentId` held the legacy stateId keep it, as they did before. Search documents show the merged
stateId and the restored time, and lose the deleted records, after a reindex.

An incident the v200 migration built from its status records alone, with no thread, already has one
id, so this step does not read it.
