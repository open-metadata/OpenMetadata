# Metadata

Storage Service Metadata Pipeline Configuration.

## Configuration

$$section

### Container Filter Pattern $(id="containerFilterPattern")

Container filter patterns are used to control whether to include Containers as part of metadata ingestion.

**Include**: Explicitly include Containers by adding a list of regular expressions to the `Include` field. OpenMetadata will include all Containers with names matching one or more of the supplied regular expressions. All other Containers will be excluded.

For example, to include only those Containers whose name starts with the word `demo`, add the regex pattern in the include field as `^demo.*`.

**Exclude**: Explicitly exclude Containers by adding a list of regular expressions to the `Exclude` field. OpenMetadata will exclude all Containers with names matching one or more of the supplied regular expressions. All other Containers will be included.

For example, to exclude all Containers with the name containing the word `demo`, add regex pattern in the exclude field as `.*demo.*`.

Checkout <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">this</a> document for further examples on filter patterns.
$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Set the `Enable Debug Log` toggle to set the logging level of the process to debug. You can check these logs in the Ingestion tab of the service and dig deeper into any errors you might find.
$$

$$section
### Default Manifest $(id="defaultManifest")

Lowest-priority fallback manifest used only when neither the global `storageMetadataConfigSource` nor a bucket-specific `openmetadata.json` provides entries for a given bucket. Useful when an administrator wants to seed an initial manifest from the pipeline config while letting bucket owners self-serve by uploading their own manifest later.

**Precedence** (highest to lowest):

1. The global `storageMetadataConfigSource` (if configured).
2. The bucket's own `openmetadata.json` manifest file.
3. `defaultManifest` from this pipeline config.

The matching rules are the same as a bucket-level `openmetadata.json`, but the schema differs by location. In `defaultManifest`, each entry **must include `containerName`** because this pipeline-level fallback can target multiple buckets. In a bucket-level `openmetadata.json`, the file already belongs to a single bucket, so `containerName` is not required. Each entry accepts either a literal `dataPath` or a glob-style pattern — use `*` for a single path segment, `**` for any depth, and `?` for a single character.

**`defaultManifest` example** (note the required `containerName`):

```json
{
  "entries": [
    {
      "containerName": "analytics-prod",
      "dataPath": "data/*/events/*.parquet",
      "structureFormat": "parquet",
      "autoPartitionDetection": true
    },
    {
      "containerName": "analytics-prod",
      "dataPath": "logs/**/*.json",
      "structureFormat": "json"
    },
    {
      "containerName": "analytics-prod",
      "dataPath": "exports/**/*.json.gz",
      "structureFormat": "json",
      "partitionFolderPattern": "(19|20)\\d{2}"
    }
  ]
}
```

Glob entries group matched files into one container per folder, starting a new partition at Hive-style folders (`year=2024`) and date folders (`20240115`, `2024-01-15`). For other layouts, set `partitionFolderPattern` to a regular expression: a folder below the top level whose whole name matches it also starts a partition. With `(19|20)\d{2}` (escaped as `\\d` inside JSON), files under `exports/sales/2026/01/15/file.json.gz` become one `exports/sales` container instead of one container per day. Keep the pattern tight: a loose one such as `\d+` also groups numeric ID folders.
$$

$$section
### Override Metadata $(id="overrideMetadata")

Set the `Override Metadata` toggle to control whether to override the existing metadata in the OpenMetadata server with the metadata fetched from the source.

If the toggle is `enabled`, the metadata fetched from the source will override and replace the existing metadata in the OpenMetadata.

If the toggle is `disabled`, the metadata fetched from the source will not override the existing metadata in the OpenMetadata server. In this case the metadata will only get updated for fields that has no value added in OpenMetadata.

This is applicable for fields like description, tags, owner and displayName

$$

$$section
### Max Schema Inference Depth $(id="maxSchemaInferenceDepth")

Maximum nesting depth of the column children that ingestion infers from sampled JSON values in a container's sample file. The direct children of a column are depth 1.

Deeper children are not ingested. A column at the limit keeps its data type (`JSON`, or `ARRAY` of `STRUCT`) without children. `0` keeps no inferred children at all. Leave the field empty for no limit.

Applies to JSON files and to CSV or TSV cells that hold JSON objects, including files inside zip and tar archives. Declared schemas (JSON Schema files, Avro, Parquet, Iceberg or Delta metadata) are never limited.

When the limit removes children, the run reports one warning per sample file or archive that names the affected columns.
$$

$$section
### Max Children Per Column $(id="maxChildrenPerColumn")

Maximum number of direct children kept for any column inferred from sampled JSON values, applied at every nesting level.

When a column has more children, the ones whose names come first in code point order are kept, in their original order. The selection does not depend on the order of the sampled records or on which file was sampled, as long as the files share their keys, so repeated runs keep the same children and do not create new container versions. `0` keeps no inferred children at all. Leave the field empty for no limit.

Together with `Max Schema Inference Depth`, it caps every inferred tree at this many children per column and that many levels. It applies to the same files and reports its warnings the same way.
$$

$$section
### Number of Retries $(id="retries")

Times to retry the workflow in case it ends with a failure.
$$

$$section
### Raise on Error $(id="raiseOnError")

Mark the workflow as failed or avoid raising exceptions.
$$