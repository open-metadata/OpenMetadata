## OpenMetadata ORM Profiler

This Profiler is based on SQLAlchemy ORM module. As we have the source tables' metadata already ingested,
we can dynamically convert OpenMetadata Tables to SQLAlchemy Tables.

### 1. Profiler workflow
The whole process is structured as follows:
1. A Profiling workflows runs specifying which `Entities` to analyze. The main arguments here are the
    entities to get from the API + the SQL Config.
2. Each OpenMetadata table gets mapped to its equivalent SQLAlchemy Table.
3. We pick up the required SQLAlchemy `Engine` based on the SQL Config from the JSON.
4. We define a set of queries to run based on the SQLAlchemy Table.
5. If some expressions are not universal, we can `compile` specific expressions for the required `DatabaseServiceType`.
    This allows us to not have any logic branching, as all the expressions will be safely built beforehand. The
    `Engine` will then know what to use in each case.
6. Profiling results are available in `profiler.results` property. This property returns a `dict` with
    the data of all the metrics sent as input.
7. We can validate the `Profile` result with a `ProfileValidator`.

### 2. Using profiler sampling feature
If you want to limit the size of the data the profiler runs against, you can use the sampling feature. You have 2 options:
1. Define your sampling at the workflow level in `source -> sourceConfig -> config -> sampleProfile`
2. Define you sampling at the table level `processor -> config -> tableConfig -> profileSample`

### 3. Specifying number of threads
OpenMetadata profiler leverage multithreading to speed up computation of metrics. You can specify the number of threads to use in `source -> sourceConfig -> config -> threadCount`. Setting this number to 1 will result in the profiler running on a single thread.

### 4. Profiler `yaml` config file example
```yaml
source:
  type: redshift
  serviceName: local_redshift
  serviceConnection:
    config:
      hostPort: host:1234
      username: <username>
      password: <password>
      database: <database>
      type: Redshift
  sourceConfig:
    config:
      type: Profiler
      generateSampleData: true
      sampleProfile: 70
      databaseFilterPattern: 
        includes: 
          - <database>
      schemaFilterPattern:
        includes: 
          - <schema>
      tableFilterPattern:
        includes: 
          - orders
          - customers

processor:
   type: "orm-profiler"
   config:
    tableConfig:
      - fullyQualifiedName: local_redshift.<database>.<schema>.orders
        profileSample: 85
        columnConfig:
          includeColumns:
            - columnName: order_id
            - columnName: order_date
            - columnName: status
      - fullyQualifiedName: local_redshift.<database>.<schema>.orders_new
        profileSample: 55       

sink:
  type: metadata-rest
  config: {}
workflowConfig:
  openMetadataServerConfig:
    hostPort: http://localhost:8585/api
    authProvider: no-auth
```

To run this file from the CLI you can simply run

```zsh
metadata profile -c path/to/config.yaml
```

## Development

All classes should use `logger = logging.getLogger("Profiler")`. This way we can easily find logs specific
to the Profiler.

### System profile writes

Collectors can return a list or an iterator of `SystemProfile` events. With the `metadata-rest` sink,
the profiler stages up to 500 events per request and waits for acknowledgment before reading the
next batch. SQLAlchemy collectors can use the worker session throughout iteration. Empty scans leave
system history untouched.

Readers see the previous system history until all numbered batches for a table are published in one
transaction. The sink writes table and column metrics separately when available. A System-only
scan can publish without an ordinary profile. A failed ordinary write leaves the scan visible.

A timed-out query or upload may keep running. Its scan is reported as failed and cannot publish.
The worker keeps its database session until it exits. The workflow allows up to `threadCount`
outstanding system workers (at most 20, or one with automatic thread selection). While all are
busy, the workflow writes ordinary metrics and stores table metadata for pending scans in a
temporary file per database source. It runs those scans as workers finish and closes each file
when drained or on shutdown. Temporary storage grows with the metadata of queued tables.
At 50 pending database sources, when temporary storage is unavailable, or at the end of input,
the workflow waits for a worker and logs the pending count periodically. A worker that never
returns can delay completion indefinitely. An interrupted run needs a fresh scan.

After an interruption or a lost response, replay the whole window with a new scan ID. Each event
replaces the value for its table, operation timestamp and operation. Collectors must supply the
complete count for that key. Retrying publication with the original ID and batch count is safe.
The retention job removes staging data after a day without scan activity and receipts after seven
days. After receipt expiry, replay with a fresh scan ID. Collection and staging errors are reported
as metric failures and leave table and column results available for the ordinary profile write.

### Class Structure
The profiler is built in a way that makes it flexible enough to suite different engine and asset types. The workflow creates a profiler source which is responsible to 1) instantiate an interface (handles the logic to compute the different metrics) and 2) instantiate a `Profiler` class (responsible to configure the profiler).

We currently have 2 main categories of interfaces:
1. `SQLAlchemyInterface`: handles the logic to compute metrics for SQL based assets (e.g. Redshift, Snowflake, MySQL, etc.)
2. `PanadasInterface`: handles the logic to compute metrics for Pandas based assets (e.g. Datalake connectors)

These interfaces can easily be extended to support connector specificity (e.g. BigQuery Struct computation, etc.).

<img src="https://raw.githubusercontent.com/open-metadata/docs-v1/refs/heads/main/public/images/connectors/profiler/profilerUMLDiagram.png" width="100%">
