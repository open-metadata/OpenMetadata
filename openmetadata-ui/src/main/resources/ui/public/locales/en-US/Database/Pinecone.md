# Pinecone
In this section, we provide guides and references to use the Pinecone connector.

The connector reads one Pinecone project and maps it onto the OpenMetadata database hierarchy:
```
Database Service > Database > Schema > Table
```
- **Database**: the Pinecone project the API key belongs to.
- **Schema**: one per index, described with its deployment, dimension and metric.
- **Table**: one per namespace. Its columns are the record `id`, the vector, and the metadata fields found in a sample of the namespace's records. The default namespace appears as `__default__`.

Vector values are never ingested. The profiler reports each namespace's record count and profiles every metadata field over the records it reads (up to 10,000 by default, set by the profile sample). Data quality tests run over the same records, and auto-classification scans the sample data (50 records by default), such as chunk text, for sensitive data.

## Requirements
An API key for the project, with permission to read its indexes and their data. On plans with role-based keys, the `ControlPlaneViewer` and `DataPlaneViewer` roles are enough. Sampling records consumes Pinecone read units.

Serverless indexes are sampled by listing record IDs and fetching their metadata. Pod-based indexes cannot list records, so they are sampled with a similarity query, which returns at most 1,000 records and favours those closest to the query vector.

## Connection Details

$$section
### API Key $(id="apiKey")
Pinecone API key. Keys belong to a single project: create one in the Pinecone console under **API Keys**.
$$

$$section
### API URL $(id="hostPort")
Pinecone control plane URL. Leave it as `https://api.pinecone.io` unless you go through a proxy.
$$

$$section
### Use Private Endpoints $(id="usePrivateEndpoints")
Read index data through the project's private endpoints (AWS PrivateLink, Google Private Service Connect or Azure Private Link) instead of the public internet. Turn it on when the project only accepts traffic through private endpoints (**Settings > Network** in the Pinecone console).

The ingestion must run inside the network where the private endpoint hosts resolve. Private endpoints carry index data only, so the ingestion still reaches the API URL to list the indexes. Every index needs a private endpoint in its region.
$$

$$section
### Project Name $(id="databaseName")
Name of the Pinecone project, shown as the database in OpenMetadata. The API does not return it, so set it to match the console. Defaults to `default`.
$$

$$section
### Sample Size $(id="sampleSize")
Number of records read per namespace to infer its metadata fields as columns. Defaults to `100`, up to `1000`. Larger samples find more fields but consume more read units.
$$

$$section
### Source URI Field $(id="sourceUriField")
Metadata field holding the URI of the file each record was embedded from, for example `source_uri` holding `s3://bucket/docs/policy.pdf`. When set, lineage is drawn from the storage containers holding those files to each namespace.

Each URI resolves to the most specific container that has been ingested: the file itself when the storage service catalogs files individually, otherwise its nearest folder, otherwise the bucket. Ingest the storage service before this one so the containers exist.
$$

$$section
### Lineage Record Limit $(id="lineageRecordLimit")
Records read per namespace to collect source URIs for lineage. Defaults to `1000`. A namespace with more records gets partial lineage; reading records consumes Pinecone read units.
$$

$$section
### Index Filter Pattern $(id="schemaFilterPattern")
Regex to only include or exclude indexes, which are ingested as schemas.
$$

$$section
### Namespace Filter Pattern $(id="tableFilterPattern")
Regex to only include or exclude namespaces, which are ingested as tables. The default namespace is named `__default__`.
$$

$$section
### Verify SSL $(id="verifySSL")
Client SSL verification. Set it with your proxy's CA certificate when going through a TLS-intercepting proxy.
$$

$$section
### SSL Config $(id="sslConfig")
Client SSL configuration, used when Verify SSL validates against a custom CA.
$$
