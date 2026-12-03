# A bare year folder starts a glob table's partition path only when yearFolderPartitions is on

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** ulixius9
- **Guard:** `test_auto_partition_detection_alone_keeps_year_folder_containers` and
  `test_get_containers_groups_year_folders_with_year_folder_partitions` in
  `ingestion/tests/unit/topology/storage/test_gcs_storage.py`;
  `TestExtractTableRoot.test_four_digit_year_alone_not_partition` in
  `ingestion/tests/unit/test_path_pattern.py`
- **Related:** #39718, #27408 (glob `dataPath`), #39505 (GCS glob expansion)

## Context
Glob `dataPath` expansion groups matched files into containers by `extract_table_root`: the table
root is the path before the first partition-like folder. Only Hive `key=value` folders and 8-digit
or dashed dates counted, so date-foldered exports (`dim_branch/2026/f.json.gz`,
`fact/2026/01/15/f.json.gz`) became one container per year or per day instead of one per dataset.
Recognising a bare year folder for any existing pipeline renames the containers it already
ingested (`data/2024` → `data`), and `markDeletedContainers` (default on) soft-deletes the old
ones along with their descriptions, tags and owners. That rules out both a new default and reusing
`autoPartitionDetection`, which has shipped since 2.0.0.

## Decision
A new manifest entry field, `yearFolderPartitions` (default `false`), gates it. When set, a folder
matching `19xx`/`20xx` below the top level starts the partition path (a top-level year folder
has no dataset folder above it to name the container, so it stays in the name), and a grouped container whose files sit in
sub-folders is reported `isPartitioned`. Without it, `extract_table_root` and `isPartitioned`
behave exactly as before, whatever `autoPartitionDetection` says.

## Consequences
No existing pipeline changes container FQNs or `isPartitioned` on upgrade. Date-foldered layouts
group by dataset once the entry opts in. The rule matches on the folder name alone: with the flag
on, numeric ID folders in 1900–2099 (`stores/1950/`) are grouped while their neighbours outside
that range (`stores/1001/`) are not, so the flag is for date-foldered data only. Turning this into
a default is a breaking change that needs a release note and upgrade guidance.
