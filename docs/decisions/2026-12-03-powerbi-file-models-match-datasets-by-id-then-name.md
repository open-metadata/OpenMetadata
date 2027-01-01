# Power BI file-sourced models match datasets by DatasetId, logicalId, then unambiguous modelName; local TMDL directories are never deleted on cleanup

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Sruthi (@codewithsruthi)
- **Guard:** `test_powerbi_tmdl_lineage.py` (`test_precedence_dataset_id_over_logical_id_over_display_name`, `test_ambiguous_model_name_match_returns_empty_and_emits_no_lineage`), `test_file_client_tmdl.py` (`test_delete_tmp_files_never_deletes_local_tmdl_directory_on_overlap`, `test_delete_tmp_files_still_removes_cloud_extract_dir_with_downloaded_tmdl`)
- **Related:** open-metadata/OpenMetadata#35746, open-metadata/OpenMetadata#39108, `metadata.py` (`_match_datamodel_schemas`), `file_client.py` (`PowerBiFileClient.delete_tmp_files`)

## Context
Legacy `.pbit` archives always embed a `Connections` JSON file containing `RemoteArtifacts[].DatasetId`, so the Power BI connector matched file-sourced schemas strictly by `DatasetId`. PBIP/TMDL semantic model directories have no `Connections` file unless a sibling `*.Report/definition.pbir` uses a `byConnection` reference, leaving only `.platform` (`config.logicalId` and `metadata.displayName`), the `*.SemanticModel` folder stem, or `database.tmdl`. At the same time, `LocalConfig` points directly at user-managed local folders: previously `PowerBiFileClient.delete_tmp_files()` unconditionally removed `pbitFilesExtractDir`, which would destroy plain-text TMDL source directories if `pbitFilesExtractDir` overlapped `LocalConfig.path`.

## Decision
- **File-to-dataset matching precedence (`PowerbiSource._match_datamodel_schemas`):**
  1. `RemoteArtifacts[].DatasetId` matching `datamodel_entity.name` (case-insensitive) from `.pbit` `Connections` or sibling `*.Report/definition.pbir` `byConnection` (`pbiModelDatabaseName`, `semanticModelId`, `datasetId`, or `connectionString` `semanticmodelid=...`). A schema that declares `RemoteArtifacts` never falls back to `logicalId` or `modelName` when its `DatasetId` does not match.
  2. `.platform` `config.logicalId` matching `datamodel_entity.name` (case-insensitive).
  3. Case-insensitive `modelName` (`.platform` `displayName`, `*.SemanticModel` folder stem, or `database.tmdl` name) matching `datamodel_entity.displayName` or `datamodel_entity.name`.
- **Ambiguity and multi-workspace scoping:**
  - If two or more local/bucket schemas match by `modelName` (with no `DatasetId` or `logicalId` match), `_match_datamodel_schemas` logs a warning and returns `[]` rather than merging unrelated models' lineage.
  - A single TMDL schema matching solely by `modelName` applies to every Power BI workspace dataset with that `displayName` in the configured scope (accepted trade-off for Phase 1).
- **Non-destructive local TMDL cleanup (`PowerBiFileClient.delete_tmp_files`):**
  - For `LocalConfig`, never delete `pbitFilesExtractDir` if it equals, contains, or is inside `LocalConfig.path`, with one narrow exception: the dedicated `LocalConfig.path / "extracted"` directory used for `.pbit` unzipping is still cleaned when it contains no discovered TMDL roots.
  - Never delete a `LocalConfig` `pbitFilesExtractDir` that itself contains discovered TMDL roots.
  - Cloud configurations (`S3Config`, `AzureConfig`, `GCSConfig`) continue deleting their temporary `pbitFilesExtractDir` after ingestion.

## Consequences
- Existing `.pbit` matching and cloud temporary directory cleanup are unchanged, and local PBIP/TMDL directories cannot be deleted by ingestion cleanup.
- Multi-workspace tenants with same-named datasets (for example, Dev and Prod both containing `"Sales"`) that rely on `modelName` fallback without `definition.pbir` `byConnection` IDs should scope `projectFilterPattern` or cloud prefixes per workspace.
- Changing the matching precedence, making `modelName` matching workspace-scoped (for example via a future Git/Fabric source that carries workspace IDs), or relaxing the `delete_tmp_files()` safety guard requires a new or amended decision record.
