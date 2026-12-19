# Data Contract Validation Application

The Data Contract Validation application is designed to validate data contracts and ensure compliance with your standards. It ensures schemas, semantics, and data quality are maintained across your data assets.

## Inherited contracts

Assets with no contract of their own inherit an approved contract: from their Data Product, or, for tables, from their database schema. Each run validates these assets too. The first run gives each one a contract of its own that holds its results; later runs validate that contract with the inherited rules again only when the asset, its schema or the inherited contract changed since its latest result, when the inherited contract has an SLA, or when the latest result is older than 7 days. When an asset stops inheriting a contract, the contract that only holds its results is removed; one you gave rules, a status, a description, owners or reviewers of your own is kept. Run now on an approved schema contract also checks the tables of its schema in the background, with the same rule: tables that did not change since their latest result are skipped. While that check runs, clicking Run now again does not start another.

## SLA validation

Choose **Minute** under **SLA → Refresh Frequency** for sub-hour freshness requirements. Native JSON and YAML use an integer interval and the singular unit, for example `"refreshFrequency": {"interval": 15, "unit": "minute"}` inside `sla`. The check passes when the most recent recorded refresh is at most 15 minutes old at evaluation time. The application schedule still controls when validation runs.

ODCS uses the `freshness` SLA property with numeric `value: 15` and `unit: minute`. Imports also accept `minutes`, `mins`, and `m`. Upgrade clients that deserialize the native refresh unit before saving minute SLAs, since older clients may reject the new enum value.

For tables, SLA validation uses refresh information already stored in OpenMetadata: the latest profile of the SLA column, collected system metrics, or the table's life cycle metadata, in that order. It does not query the source data during validation or create a freshness data quality test. Requirements without enough recorded information are shown as not evaluated.

Profiler results reflect the data seen when the profiler ran. If an ETL updates a table hourly but the profiler runs daily or before the hourly load, validation can report a missed SLA even when the source data is current. Latency also reflects the age of the newest data when it was profiled. These results depend on the profiler's timing as well as the ETL's timing.

When an SLA check based on profiler results fails, the SLA card includes a note to check the profiler runtime configuration and its schedule. Schedule profiling after the relevant ETL completes and frequently enough for the SLA interval, especially for hourly SLAs. Review the recorded refresh time and source alongside the failure details before treating a missed SLA as an ETL issue.