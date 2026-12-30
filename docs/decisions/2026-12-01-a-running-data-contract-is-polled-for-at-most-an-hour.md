# A Running data contract is polled for at most an hour

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** shrabantipaul-collate
- **Guard:** `useEntityDataContract.test.tsx` (the `getContractRunPollInterval` cases and "stops
  polling a result that has been Running past the limit")
- **Related:** #39406

## Context
Run now on a contract with quality expectations stores a `Running` result and keeps it until the
DQ pipeline reports back through `TestSuiteRepository` → `updateContractDQResults`. Nothing on the
server ends a Running result whose pipeline never reports: a missing test-suite link, a pipeline
with no statuses or a swallowed exception leave it Running for good (`DataContractRepository`,
the comment on the test-suite reverse link). The UI has no push channel for contract results, so
it reads the contract again to see the run finish; every open asset page's header does so.

## Decision
- One React Query per asset's contract (`useEntityDataContract`) is read by the asset header, the
  Contract tab, the data product header and the asset health widget.
- While its `latestResult.status` is `Running`, the contract is re-read by the age of
  `latestResult.timestamp` (when the run started): **every 5 s for the first 5 minutes, every
  30 s until 1 hour, then not at all**. A result without a timestamp, a finished result and no
  contract are not polled.
- The fast window covers a typical DQ run; the slow tail covers long runs on large tables; the cap
  bounds a run the server will never finish to about 170 reads per open page.

## Consequences
A run is seen to start and finish without a reload. Past an hour a still-Running result stays on
screen until a reload. A server-side timeout for Running results, or a change event the UI can
subscribe to, would make the cap unnecessary; build one of those before raising it.
