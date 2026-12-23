---
This guide will help you setup the Ingestion framework and connectors
---

![Python version 3.10+](https://img.shields.io/badge/python-3.10%2B-blue)

OpenMetadata Ingestion is a simple framework to build connectors and ingest metadata of various systems through OpenMetadata APIs. It could be used in an orchestration framework(e.g. Apache Airflow) to ingest metadata.
**Prerequisites**

- Python &gt;= 3.10

### Developing from this checkout

Use the [locked local Python environment guide](https://github.com/open-metadata/OpenMetadata/blob/main/DEVELOPER.md#locked-local-python-environments)
for setup, profile selection and test commands. The local profiles are validated on Python
3.10, 3.11 and 3.12. From the repository root, `make install_dev_env` prepares the full test
environment in `env/`; `make py_format_check` and `make generate ARGS=--python-only` prepare
their own tool environments. Native build prerequisites and ANTLR are still required;
`scripts/dev_setup.sh` prepares the development toolchain.

### Docs

Please refer to the documentation here: [docs.open-metadata.org/connectors](https://docs.open-metadata.org/connectors)

<img referrerpolicy="no-referrer-when-downgrade" src="https://static.scarf.sh/a.png?x-pxid=c1a30c7c-6dc7-4928-95bf-6ee08ca6aa6a" />

### Upgrade notice for pandas regex data quality tests

`columnValuesToMatchRegex` and `columnValuesToNotMatchRegex` now use RE2 for pandas
validation, including failed-row samples. Review existing patterns when upgrading from
Python's `re` engine. RE2 shorthand character classes such as `\d`, `\w` and `\s`
match ASCII characters only. For example, a forbidden pattern of `\d` no longer
flags the Arabic-Indic digit `١`. Use `\p{Nd}` to match Unicode decimal digits.
Patterns using backreferences or lookaround must be rewritten, and expressions longer
than 4096 characters abort validation. Database-side regex evaluation is unaffected.
See the [RE2 syntax reference](https://github.com/google/re2/wiki/Syntax).

### TopologyRunner

All the Ingestion Workflows run through the TopologyRunner.

The flow is depicted in the images below.

**TopologyRunner Standard Flow**

![image](https://raw.githubusercontent.com/open-metadata/docs-v1/e0db5bf1224977bc0cea968fbb8fda53ce81fb46/public/images/v1.12/features/ingestion/workflows/metadata/multithreading/single-thread-flow.png)

**TopologyRunner Multithread Flow**

![image](https://raw.githubusercontent.com/open-metadata/docs-v1/e0db5bf1224977bc0cea968fbb8fda53ce81fb46/public/images/v1.12/features/ingestion/workflows/metadata/multithreading/multi-thread-flow.png)
