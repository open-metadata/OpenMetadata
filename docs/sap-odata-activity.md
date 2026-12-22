# SAP S/4HANA activity and lineage import

Run the optional Python importer after the SAP S/4HANA Application metadata workflow. It requires a **customer-provided OData V2 service**. The example name `Z_ACTIVITY_SRV` is a placeholder. The metadata workflow runs independently and never activates tracing.

## Prepare the feed

Ask the SAP application owner to expose a read-only entity set at `/sap/opu/odata/sap/Z_ACTIVITY_SRV/ActivitySet`. Authorize the integration identity to read only the approved services and client. Return a complete closed UTC day of successful Gateway reads and verified dependencies. Omit business payloads, usernames, raw SQL, bind values and request URLs.

* For usage, send an opaque ID per successful read of an entity set. Reuse the ID across all rows for that read. Use separate IDs for separate operations in a batch.
* For lineage, confirm that a source feeds the target using a CDS projection, an ABAP field assignment or a validated source and destination from a trace. Only map a physical object to an OData entity set when their identities are known. A shared request ID, an association or two objects read together cannot establish a dependency.
* A trace can inform those mappings on the SAP side. The importer does not access ST05, SQLM, HANA, or raw query logs. See [SAP SQL Trace Analysis](https://help.sap.com/docs/SAP_NETWEAVER_AS_ABAP_752/ba879a6e2ea04d9bb94c7ccd7cdac446/d1801f89454211d189710000e8322d00.html) and [SAP Gateway traces](https://help.sap.com/docs/SUPPORT_CONTENT/abapconn/3354079890.html).

Use these Edm.String properties. Optional values may be null or empty.

| Property | Meaning |
| --- | --- |
| Day | UTC day in YYYY-MM-DD format |
| RequestId | Opaque read identifier. Leave empty for a dependency without a read. |
| Service, EntitySet | Target schema and table names exactly as cataloged |
| SourceService, SourceEntitySet | Both required for lineage. Leave both empty for usage alone. |
| SourceColumn, TargetColumn | Supply both for a field mapping. Leave both empty for a table dependency. |

Example response with one read and one verified mapping between two cataloged entity sets. The identifiers are illustrative.

```json
{
  "d": {
    "results": [
      {"Day":"2026-12-17","RequestId":"r1","Service":"API_ORDER","EntitySet":"Items"},
      {"Day":"2026-12-17","Service":"API_ORDER","EntitySet":"Items","SourceService":"API_ORDER","SourceEntitySet":"Orders","SourceColumn":"ID","TargetColumn":"OrderID"}
    ]
  }
}
```

Support `$format=json`, `$select` and `$filter=Day eq '2026-12-17'`. For pagination return `d.__next` on the same origin and path with a single `$skiptoken` or `$skip`. The importer reapplies the original filter, projection and SAP client on each page. A run rejects more than 1,000 pages, 1,000 distinct tables or 50,000 rows before writing.

## Validate and publish

Use the [metadata workflow YAML](../ingestion/src/metadata/examples/workflows/saps4hanaapplication.yaml) with an inline SAP connection and an explicit `services` list covering both ends of every mapping. Keep the activity service separate from that list. Configure the SAP and OpenMetadata environment variables referenced by the workflow. The integration identity needs read access to tables and usage, plus lineage and usage write access when applying.

```sh
python -m metadata.ingestion.source.database.saps4hanaapplication.activity \
  ./saps4hanaapplication.yaml --feed Z_ACTIVITY_SRV --day 2026-12-17
```

Replace the date with a recent completed day in the server's usage retention window. The default dry run reads the feed, resolves tables and columns against OpenMetadata and checks daily usage. Compare the reported totals and mappings with the SAP owner before adding `--apply` to the command.

Each table receives one count per distinct request ID per day. Existing equal totals are skipped. Conflicting totals stop the import before writes. Use a single writer per table and day. Lineage mappings are grouped per table pair and merged through the SDK. The importer does not remove stale edges. Writes across entities are separate requests, so a failed run may have published some records. Check the results before retrying.
