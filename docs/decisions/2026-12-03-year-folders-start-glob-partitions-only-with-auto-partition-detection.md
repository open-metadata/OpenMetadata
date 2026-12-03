# A bare year folder starts a glob table's partition path only when autoPartitionDetection is on

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** ulixius9
- **Guard:** `TestExtractTableRoot.test_four_digit_year_alone_not_partition` and
  `test_year_folder_starts_partition_when_detecting_year_folders` in
  `ingestion/tests/unit/test_path_pattern.py`;
  `test_get_containers_groups_year_folders_with_auto_partition_detection` in
  `ingestion/tests/unit/topology/storage/test_gcs_storage.py`
- **Related:** #27408 (glob `dataPath`), #39505 (GCS glob expansion)

## Context
Glob `dataPath` expansion groups matched files into containers by `extract_table_root`: the table
root is the path before the first partition-like folder. Only Hive `key=value` folders and 8-digit
or dashed dates counted, so date-foldered exports (`dim_branch/2026/f.json.gz`,
`fact/2026/01/15/f.json.gz`) became one container per year or per day instead of one per dataset.
Recognising a bare year folder everywhere would rename the containers existing glob pipelines
already ingested (`data/2024` → `data`), and `markDeletedContainers` (default on) would soft-delete
the old ones along with their descriptions, tags and owners.

## Decision
A folder matching `19xx`/`20xx` starts the partition path only when the manifest entry sets
`autoPartitionDetection: true`. Without the flag, `extract_table_root` keeps the year folder in
the container name, as before. Other numbers (`1001`) never start a partition path.

## Consequences
Existing glob pipelines keep their container FQNs across the upgrade. Date-foldered layouts group
by dataset once the entry opts in. Containers grouped this way are reported `isPartitioned`,
since their files sit in sub-folders. Making year folders the default is a breaking change that
needs a release note and upgrade guidance.
