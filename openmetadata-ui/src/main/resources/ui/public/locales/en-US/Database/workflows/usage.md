# Usage

Extracting usage information from Database Services happens by extracting the queries ran against the service and parsing them.

Depending on the service, these queries are picked up from query history tables such as `query_history` in Snowflake, or via API calls for Databricks or Athena.

$$note

Note that in order to find the usage information, you will first need to have the tables in OpenMetadata by running the Metadata Workflow. We use the table names identified in the queries to match the information present in OpenMetadata.

$$

We will use this information to compute asset relevancy, show in the UI the queries ran against each table, and process frequently joined tables.

## Configuration

Depending on the number of queries ran in the service, this can become an expensive operation. We offer two ways of limiting the number of parsed queries:

$$section
### Query Log Duration $(id="queryLogDuration")

This is the value in **days** to filter out past queries. For example, being today `2023/04/19`, if we set this value as 2, we would be listing queries from `2023/04/17` until `2023/04/19` (included).
$$

$$section
### Query History Table $(id="queryHistoryTable")

Table or view to read query history from, instead of the connector's built-in query history source (system tables, DMVs, Query Store, ...). Use it when the built-in read is too slow or too broad for your instance: create a view or table that holds only the queries you want and point the workflow at it, e.g. `dba.dbo.om_query_history`.

It is read through the service connection, so the service user needs `SELECT` on it. It must expose these columns:

- `query_text`: the SQL statement.
- `start_time`: when the query ran. Only rows inside the `Query Log Duration` window are read.

and may expose `database_name`, `schema_name`, `user_name`, `end_time`, `duration`, `query_type`, `aborted` and `cost`. `Result Limit` and `Filter Condition` apply to it.

It takes precedence over a `Query History Table` set on the service connection (MySQL, Trino, Databricks, ...), which expects that database's native log columns instead. Sources that do not read a query log, such as Unity Catalog lineage (built from system lineage tables) or Dremio, ignore it.
$$

$$section
### Result Limit $(id="resultLimit")

Another way to limit data is by adding a maximum number of records to process. This value works as:

```sql
SELECT xyz FROM query_history limit <resultLimit>
```

This value will take precedence over the `Query Log Duration`.
$$


$$section
### Filtering Condition $(id="filterCondition")

We execute a query on query history table of the respective data source to perform the query analysis and extract the lineage and usage information. This field will be useful when you want to restrict some queries from being part of this analysis. In this field you can specify a sql condition that will be applied on the query history result set.

For example: `query_text not ilike '--- metabase query %'`


Checkout <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage/filter-query-set" target="_blank">this</a> document for further examples on filter conditions.
$$

$$section
### Number of Retries $(id="retries")

Times to retry the workflow in case it ends with a failure.
$$

$$section
### Raise on Error $(id="raiseOnError")

Mark the workflow as failed or avoid raising exceptions.
$$