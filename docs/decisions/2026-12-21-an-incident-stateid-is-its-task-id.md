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

## Consequences

Every reader may treat a stateId and an incident task id as the same value, and
`getIncidentStateId` (payload, else task id) and the task id agree. Earlier test results whose
`incidentId` held the legacy stateId keep it, as they did before. A migrated incident's history
keeps the `New` its workflow start mirrored and the status the v200 replay mirrored. Search
documents show the merged stateId after a reindex.
