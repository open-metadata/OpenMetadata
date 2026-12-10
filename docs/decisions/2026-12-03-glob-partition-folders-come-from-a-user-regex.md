# Extra glob partition folders come from a user-supplied regex, not a built-in flag

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial: `yearFolderPartitions` boolean); v2 2026-12-04 (replaced by
  the `partitionFolderPattern` regex)
- **Deciders:** ulixius9, pmbrull
- **Guard:** `test_auto_partition_detection_alone_keeps_year_folder_containers` and
  `test_get_containers_groups_year_folders_with_partition_folder_pattern` in
  `ingestion/tests/unit/ingestion/source/storage/gcs/test_gcs_storage.py`;
  `TestExtractTableRoot.test_four_digit_year_alone_not_partition` and
  `TestExtractTableRoot.test_partition_folder_pattern_must_match_the_whole_folder_name` in
  `ingestion/tests/unit/utils/test_path_pattern.py`
- **Related:** #39718, #27408 (glob `dataPath`), #39505 (GCS glob expansion)

## Context
Glob `dataPath` expansion groups matched files into containers by `extract_table_root`: the table
root is the path before the first partition-like folder. Only Hive `key=value` folders and 8-digit
or dashed dates counted, so date-foldered exports (`dim_branch/2026/f.json.gz`,
`fact/2026/01/15/f.json.gz`) became one container per year or per day instead of one per dataset.
Widening the built-in patterns for every pipeline renames the containers it already ingested
(`data/2024` → `data`), and `markDeletedContainers` (default on) soft-deletes the old ones along
with their descriptions, tags and owners. That rules out a new default and folding it into
`autoPartitionDetection`, which has shipped since 2.0.0.

v1 added a `yearFolderPartitions` boolean that recognised `19xx`/`20xx` folders. Layouts vary
beyond years (`2025/ES`, `region=eu/2026`, `v3/`), each would need another flag, and a hard-coded
year check still guesses: `stores/1950/` is grouped while `stores/1001/` is not. Users know their
own layout better than a list of patterns we maintain.

## Decision
A manifest entry field, `partitionFolderPattern` (a regex string, unset by default), lets the user
say which folders start the partition path. A folder below the top level whose name fully matches
the regex starts it (a top-level folder has no dataset folder above it to name the container, so
it stays in the name), and a grouped container whose files sit in sub-folders is reported
`isPartitioned`. Hive and date folders keep starting a partition as before. Unset, `extract_table_root`
and `isPartitioned` behave exactly as before, whatever `autoPartitionDetection` says. An invalid
regex fails only its own entry, reported as a workflow warning, and skips container deletion for
the run.

## Consequences
No existing pipeline changes container FQNs or `isPartitioned` on upgrade. Any folder layout can be
grouped without a schema change. Correctness of the grouping is the user's regex: a loose pattern
(`\d+`) also groups numeric ID folders. Making any pattern a default is a breaking change that needs
a release note and upgrade guidance.
