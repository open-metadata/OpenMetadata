# On GCS, containerFilterPattern selects buckets only and never filters manifest dataPaths

- **Status:** Accepted
- **Revisions:** v1 2026-12-02 (initial)
- **Deciders:** ulixius9
- **Guard:** `StorageUnitTest._ingest_bucket` tests in
  `ingestion/tests/unit/ingestion/source/storage/gcs/test_gcs_storage.py` (they run with the fixture's
  `includes: ["^test_*"]` set and expect the manifest's child containers)
- **Related:** #24823 (S3 applies the pattern to dataPaths)

## Context
GCS moved onto the shared manifest path S3 uses (`_resolve_manifest_entries` → `expand_entries`),
so it now honors `defaultManifest` and glob `dataPath`s. S3 then runs `filter_manifest_entries`,
which matches `containerFilterPattern` against every manifest `dataPath`. On GCS the pattern has
only ever filtered bucket names. Pipelines that pick buckets with `includes` (`^prod_.*`) have
manifest paths that never match it, so S3's semantics would drop every child container on upgrade,
and `markDeletedContainers` (default on) would soft-delete what earlier runs ingested.

## Decision
GCS manifest entries, after glob expansion, are filtered only by the Spark/Delta artifact skip list
(`is_excluded_artifact`). `containerFilterPattern` is not applied to them; it keeps selecting
buckets in `fetch_buckets`. Do not route GCS through `filter_manifest_entries` for parity.

## Consequences
Existing GCS pipelines keep every child container across the upgrade. GCS users cannot exclude a
manifest path through `containerFilterPattern`; they remove it from the manifest or narrow the glob.
Revisit only as an announced breaking change (release note, upgrade guidance), ideally with a
separate dataPath filter so bucket and path selection stop sharing one pattern.
