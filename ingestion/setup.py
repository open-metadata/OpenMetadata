#  Copyright 2025 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

"""
Python Dependencies
"""

from setuptools import setup

# Add here versions required for multiple plugins
VERSIONS = {
    # CVE-2026-42252 BashOperator Jinja2 injection; CVE-2026-48891 /ui/dependencies leaks
    # Dag IDs the caller cannot read (residual gap in the CVE-2026-28563 fix, needs 3.3.0);
    # CVE-2026-67587 Dag-author RCE on the Scheduler via a Serde Callback deserialization
    # gadget and CVE-2026-54183 Variables unmasked in the UI (both need 3.3.1);
    # CVE-2026-86473 logout ignores a presented Authorization bearer token, leaving it
    # revocable only by expiry, and CVE-2026-75158 the asset events API returns events for
    # every Dag with no per-Dag authorization filter (both need 3.3.2);
    # CVE-2026-101031 and CVE-2026-68982 (both need 3.4.0, which requires Python 3.11)
    "airflow": 'apache-airflow==3.4.0; python_version >= "3.11"',
    "airflow-py310": 'apache-airflow==3.3.2; python_version < "3.11"',
    "adlfs": "adlfs>=2023.1.0",
    "aiobotocore": "aiobotocore~=3.9.2",
    # authlib >=1.6.9 required for: CVE-2026-27962 (critical, JWS JWK header injection),
    # CVE-2026-28490 (RSA1_5 Bleichenbacher), CVE-2026-28498 (OIDC hash fail-open),
    # CVE-2026-28802 (alg:none bypass); >=1.9.1 for CVE-2026-114615 and CVE-2026-114616.
    "authlib": "authlib>=1.9.1",
    "avro": "avro>=1.11.4,<1.12",
    "boto3": "boto3>=1.43.101,<2",
    "cloud-sql-python-connector-pymysql": "cloud-sql-python-connector[pymysql]>=1.0.0,<2.0.0",
    "geoalchemy2": "GeoAlchemy2~=0.12",
    "google-cloud-monitoring": "google-cloud-monitoring>=2.0.0",
    "google-cloud-storage": "google-cloud-storage>=1.43.0",
    "gcsfs": "gcsfs~=2026.3",
    # 1.3 is the floor: GX only gained the validation-action registry there, so on
    # 1.0-1.2 `Checkpoint.actions` is a closed union that rejects our action outright.
    "great-expectations": "great-expectations~=1.3",
    "grpc-tools": "grpcio-tools>=1.47.2",
    "ijson": "ijson~=3.4",
    "msal": "msal~=1.2",
    "neo4j": "neo4j~=5.7",
    "pandas": "pandas>=2.2.2,<3",
    # pyarrow 26 needs Python >=3.11, so 3.10 stays on the 23.0.1+ range. Every consumer lists
    # both entries: their markers are mutually exclusive.
    "pyarrow": "pyarrow>=26.0.0,<27; python_version >= '3.11'",
    "pyarrow-py310": "pyarrow>=23.0.1,<26; python_version < '3.11'",
    "pydantic": "pydantic>=2.14.2,<3",  # GHSA-qpmf-fgh3-ff25, GHSA-3r8g-cqwr-jr29 extra-data validation bypasses
    "pydantic-settings": "pydantic-settings~=2.0,>=2.14.2",  # GHSA-4xgf-cpjx-pc3j secrets_dir symlink escape
    "pydomo": "pydomo~=0.3",
    # 2.6.0 annotates with typing.Self (3.11+) but declares no requires-python floor, so
    # pip/uv installs it on 3.10 and `import pygtrie` raises AttributeError. Airflow pulls
    # it in unpinned (apache-airflow-core/task-sdk require pygtrie>=2.5.0) and imports it
    # from airflow._shared.logging.structlog, which breaks `import airflow` on our main CI
    # interpreter. Drop the cap once pygtrie declares its floor or 3.10 support is dropped.
    "pygtrie": "pygtrie<2.6",
    "pymysql": "pymysql~=1.0",
    "pyodbc": "pyodbc~=5.3.0",
    "numpy": "numpy>=2,<3",
    "opentelemetry-exporter-otlp": "opentelemetry-exporter-otlp==1.45.2",  # CVE-2026-126360 (opentelemetry-api 1.45.2)
    "scikit-learn": "scikit-learn>=1.4.2,<2",
    "packaging": "packaging",
    "azure-storage-blob": "azure-storage-blob~=12.14",
    "azure-identity": "azure-identity~=1.12",
    "databricks-sdk": "databricks-sdk~=0.20.0",
    "databricks-sql-connector": "databricks-sql-connector>=4.7.0",
    "databricks-sqlalchemy": "databricks-sqlalchemy~=2.0.9",
    "trino": "trino[sqlalchemy]",
    "spacy": "spacy>=3.8.2,<3.9",
    "preshed": "preshed<3.0.14",  # 3.0.14 rejects unsigned 64-bit spaCy tokenizer hashes.
    "looker-sdk": "looker-sdk>=22.20.0,!=24.18.0",
    "lkml": "lkml~=1.3",
    "tableau": "tableauserverclient==0.40",  # pre-0.37 pins urllib3<2, which conflicts with collate-data-diff's urllib3>=2.7
    "pyhive": "pyhive[hive_pure_sasl]~=0.7",
    "thrift": "thrift>=0.25.0,<1",  # CVE-2026-66858 / CVE-2026-85494: protocol recursion and size limits
    "mongo": "pymongo>=4.18.2,<5",  # CVE-2026-96747/96748/96749: endpoint redirection and BSON buffer overflow
    "simple-salesforce": "simple_salesforce~=1.11",
    "snowflake": "snowflake-sqlalchemy>=1.11.0",  # CVE-2026-15736 SQL/DDL injection; <1.8 also caps the connector below pyOpenSSL 26 support (CVE-2026-27459)
    "elasticsearch": "elasticsearch>=8.19.3,<9",
    "giturlparse": "giturlparse",
    "validators": "validators~=0.22.0",
    "teradata": "teradatasqlalchemy==20.0.0.9",
    "cockroach": "sqlalchemy-cockroachdb~=2.0",
    "cassandra": "cassandra-driver>=3.28.0",
    "opensearch": "opensearch-py~=2.4.0",
    "pydoris": "pydoris==1.2.0",
    "starrocks": "pymysql~=1.0",
    "google-cloud-bigtable": "google-cloud-bigtable>=2.0.0",
    "google-cloud-pubsub": "google-cloud-pubsub>=2.0.0",
    "pyathena": "pyathena~=3.35.4",  # <3.35.4 routes DELETE/CTAS to the Hive escaper -> SQL injection (CVE-2026-65321)
    "s3fs": "s3fs~=2026.3",
    "sqlalchemy-bigquery": "sqlalchemy-bigquery>=1.15.0",
    # <1.0: 1.0.0 is a SQLAlchemy-2.0 rewrite (first release since 0.0.5 in 2020) that drops
    # get_all_table_comments and retypes the dialect methods vertica/metadata.py patches onto it
    "sqlalchemy-vertica": "sqlalchemy-vertica[vertica-python]>=0.0.5,<1.0",
    "presidio-analyzer": "presidio-analyzer==2.2.358",
    "asammdf": "asammdf>=8.2,<8.8",  # 8.8+ requires chardet>=7, conflicting with the chardet==4.0.0 profiler pin
    "canmatrix": "canmatrix<1.3",  # 1.3 breaks importing asammdf: https://github.com/ebroecker/canmatrix/issues/926
    "kafka-connect": "kafka-connect-py==0.10.11",
    "griffe2md": "griffe2md~=1.2",
    "factory-boy": "factory-boy~=3.3.3",
    "testcontainers": "testcontainers~=4.15.0",
    "rarfile": "rarfile~=4.2",
    "py7zr": "py7zr~=1.1.3",
    "brotli": "Brotli>=1.2.1",  # CVE-2026-111497; py7zr only requires >=1.2.0
}

COMMONS = {
    "nats": {"nats-py[nkeys]>=2.7.0,<3.0.0"},
    "storage-archive": {
        VERSIONS["pandas"],
        VERSIONS["pyarrow"],
        VERSIONS["pyarrow-py310"],
        VERSIONS["rarfile"],
        VERSIONS["py7zr"],
        VERSIONS["brotli"],
    },
    "datalake": {
        VERSIONS["asammdf"],
        VERSIONS["canmatrix"],
        VERSIONS["avro"],
        VERSIONS["boto3"],
        VERSIONS["ijson"],
        VERSIONS["pandas"],
        VERSIONS["pyarrow"],
        VERSIONS["pyarrow-py310"],
        VERSIONS["numpy"],
        # python-snappy does not work well on 3.11 https://github.com/aio-libs/aiokafka/discussions/931
        # Using this as an alternative
        "cramjam~=2.7",
        "fastavro>=1.2.0",
    },
    "hive": {
        "pure-transport==0.2.0",
        "presto-types-parser>=0.0.2",
        VERSIONS["pyhive"],
        VERSIONS["thrift"],
    },
    "kafka": {
        VERSIONS["avro"],
        # CVE-2026-15911 (improper TLS certificate validation in the HashiCorp Vault KMS
        # integration) is fixed in 2.15.0. The <=2.6.1 ceiling this replaces dated from
        # Jan 2025 and pinned the client nine minor versions behind.
        # The [schemaregistry] extra is required, not cosmetic: from 2.9 the schema registry
        # client's dependencies (certifi, httpx, attrs, cachetools, authlib) moved behind it,
        # and a bare install raises ModuleNotFoundError on `confluent_kafka.schema_registry`
        # -- which messaging/common_broker_source.py, messaging/kafka/connection.py and
        # sampler/messaging/kafka/sampler.py all import at module level.
        "confluent_kafka[schemaregistry]>=2.15.0,<3",
        "fastavro>=1.2.0",
        # Due to https://github.com/grpc/grpc/issues/30843#issuecomment-1303816925
        # use >= v1.47.2 https://github.com/grpc/grpc/blob/v1.47.2/tools/distrib/python/grpcio_tools/grpc_version.py#L17
        VERSIONS["grpc-tools"],  # grpcio-tools already depends on grpcio. No need to add separately
        "protobuf>=5.29.6",  # CVE-2026-0994 JSON recursion depth bypass
    },
    "postgres": {
        VERSIONS["pymysql"],
        "psycopg2-binary",
        VERSIONS["geoalchemy2"],
        VERSIONS["packaging"],
    },  # Adding as Postgres SQL & GreenPlum are using common packages.
    # Shared by the Salesforce CRM connector and both Data 360 connectors, which all
    # talk to Salesforce through simple_salesforce's OAuth (authlib) flow.
    "salesforce": {
        VERSIONS["simple-salesforce"],
        VERSIONS["authlib"],
    },
}

DATA_DIFF = {
    driver: f"collate-data-diff[{driver}]"
    # data-diff uses different drivers out-of-the-box than OpenMetadata
    # the extras are described here:
    # https://github.com/open-metadata/collate-data-diff/blob/main/pyproject.toml#L68
    # install all data diffs with "pip install collate-data-diff[all-dbs]"
    for driver in [
        "clickhouse",
        # "duckdb", # Not supported by OpenMetadata
        "mssql",
        "mysql",
        "oracle",
        # "postgresql", we dont use this as it installs psycopg2 which interferes with psycopg2-binary
        "presto",
        "redshift",
        "snowflake",
        "trino",
        "vertica",
    ]
}

base_requirements = {
    "antlr4-python3-runtime==4.9.2",
    VERSIONS["azure-identity"],
    "azure-keyvault-secrets",  # Azure Key Vault SM
    VERSIONS["boto3"],  # Required in base for the secrets manager
    "cached-property==1.5.2",  # LineageParser
    "cachetools",  # Used to cache masked queries in ingestion/src/metadata/ingestion/lineage/masker.py
    "chardet==4.0.0",  # Used in the profiler
    "certifi>=2026.10.19",
    "cryptography>=48.0.1",  # GHSA-537c-gmf6-5ccf bundled OpenSSL vuln in wheels <48.0.1
    "google-cloud-secret-manager==2.24.0",
    "google-crc32c",
    "email-validator>=2.0",  # For the pydantic generated models for Email
    "importlib-metadata>=4.13.0",  # From airflow constraints
    "Jinja2>=3.1.6",  # 3.1.5/3.1.6 close sandbox escapes; the Rule Library relies on the sandbox
    "idna>=3.15",  # CVE-2026-45409 idna.encode() bypass of CVE-2024-3651 fix
    "jsonpatch<2.0, >=1.24",
    "kubernetes>=36.0.3,<37",  # 35.0.0 ignores NO_PROXY; 36.0.0 broke in-cluster auth (fixed 36.0.1); 37 rewrites the client
    "lxml>=6.1.0",  # CVE-2026-41066 iterparse/ETCompatXMLParser XXE
    "Mako>=1.3.12",  # CVE-2026-44307 TemplateLookup path traversal
    "memory-profiler",
    "mistune>=3.3.3",  # CVE-2026-49851 link parsing ReDoS; CVE-2026-76098 emphasis recursion DoS
    "mypy_extensions>=0.4.3",
    "PyJWT>=2.15.0",  # CVE-2026-48522/48523/48525/48526; CVE-2026-101918/102275 payload recursion and JWK key confusion
    VERSIONS["pydantic"],
    VERSIONS["pydantic-settings"],
    VERSIONS["pymysql"],
    "python-dateutil>=2.8.1",
    "python-dotenv>=0.19.0",  # For environment variable support in dbt ingestion
    "PyYAML~=6.0",
    "requests>=2.33.0",
    "requests-aws4auth~=1.1",  # Only depends on requests as external package. Leaving as base.
    # snowflake-sqlalchemy subclasses sqlalchemy.orm.context.ORMSelectCompileState, which is
    # private in SQLAlchemy 2.1 — importing the Snowflake dialect raises AttributeError there.
    # Raise the ceiling once a snowflake-sqlalchemy release supports 2.1.
    "sqlalchemy>=2.0.0,<2.1",
    "collate-sqllineage==2.1.11",  # imports collate_sqlfluff, which coexists with upstream sqlfluff
    "tabulate==0.9.0",
    "tenacity>=8.0,<10",
    "typing-inspect",
    "packaging",  # For version parsing
    "setuptools>=83",  # CVE-2026-59890: MANIFEST.in exclusion bypass through Unicode normalization
    "shapely",
    # 0.11.19 moves dbt-core to an extra so dbt 2 (`dbt`/`dbt-oss`) can share the environment
    "collate-data-diff>=0.11.19",
    "jaraco.functools<4.2.0",  # above 4.2 breaks the build
    "jaraco.context>=6.1.0",
    "httpx~=0.28.0",
    "urllib3>=2.8.0",  # CVE-2026-97687/97688/97689: proxy TLS configuration and streaming DoS
    "oauthlib>=4.0.1",  # GHSA-3jp2-3mrg-2vxc: device-code grant issues a token for any device_code
    # The fixes below need Python 3.11, so the Python 3.10 fork keeps the vulnerable releases.
    'dnspython>=2.9.2; python_version >= "3.11"',  # GHSA-45c3-73f7-pv4m: name decompression CPU DoS; CVE-2026-128089
    'filelock>=4.3.0; python_version >= "3.11"',  # GHSA-v4x8-3wr5-3wq8 (symlinks); GHSA-jcf5-mpj4-xfg8 (ReadWriteLock removes unrelated empty dirs)
}

plugins: dict[str, set[str]] = {
    "airflow": {
        VERSIONS["opentelemetry-exporter-otlp"],
        "attrs",
        VERSIONS["airflow"],
        VERSIONS["airflow-py310"],
        VERSIONS["pygtrie"],
        # Transitive floor pins for Airflow 3.x stack — Dependabot CVEs.
        "apache-airflow-providers-http>=6.0.0",  # CVE-2025-69219 unsafe pickle RCE
        "apache-airflow-providers-opensearch>=1.9.1",  # CVE-2026-43826 credential leak
        "apache-airflow-providers-elasticsearch>=6.5.3",  # CVE-2026-41018 credential leak
        "tornado>=6.5.9",  # CVE-2026-49853/49854/49855, GHSA-pw6j-qg29-8w7f; CVE-2026-103261/103262/103263 query/curl DoS and symlink traversal
        # GHSA-pcg2-g6cj-q92c / GHSA-r4j5-9xpp-3985 / GHSA-pw9p-v7r6-gx4p: 6.6 needs Python 3.11, no 6.5.x backport
        'tornado>=6.6.1; python_version >= "3.11"',  # CVE-2026-126347
        "Werkzeug>=3.0.6",  # CVE-2024-34069 debugger RCE
        "starlette>=0.49.1",  # CVE-2025-62727 O(n^2) DoS; Airflow 3.2.1 lifts the fastapi<0.118 cap
        "python-multipart>=0.0.31",  # CVE-2026-53537/53538/53539 param smuggling + querystring DoS + CVE-2026-53540 negative Content-Length OOM
    },  # Same as ingestion container. For development.
    "amundsen": {VERSIONS["neo4j"]},
    "athena": {VERSIONS["pyathena"]},
    "atlas": {},
    "azuresql": {VERSIONS["pyodbc"]},
    "azure-sso": {VERSIONS["msal"]},
    "backup": {VERSIONS["boto3"], VERSIONS["azure-identity"], "azure-storage-blob"},
    "googledrive": {
        "google-api-python-client>=2.0.0",
    },
    "bigquery": {
        "google-cloud-datacatalog>=3.6.2",
        "google-cloud-logging",
        VERSIONS["pyarrow"],
        VERSIONS["pyarrow-py310"],
        VERSIONS["numpy"],
        VERSIONS["sqlalchemy-bigquery"],
    },
    "bigtable": {
        VERSIONS["google-cloud-bigtable"],
        VERSIONS["pandas"],
        VERSIONS["numpy"],
    },
    "clickhouse": {
        "clickhouse-driver~=0.2",
        "clickhouse-sqlalchemy>=0.3",
        DATA_DIFF["clickhouse"],
    },
    "clickzetta": {
        "clickzetta-sqlalchemy==0.8.65.4",
        "clickzetta-connector==1.0.30",
    },
    "dagster": {
        # No croniter ceiling here: dagster 1.13 declares no croniter dependency at all,
        # nothing under ingestion/ imports it, and apache-airflow-core 3.3.1 raised its
        # floor to croniter>=6.2.2 -- a stale "croniter<3" makes the two uninstallable
        # together. The airflow images already run croniter 6.2.x via the constraints file.
        VERSIONS["pymysql"],
        "psycopg2-binary",
        VERSIONS["geoalchemy2"],
        "dagster_graphql>=1.8.0",
    },
    "dbt": {
        "google-cloud",
        VERSIONS["boto3"],
        VERSIONS["google-cloud-storage"],
        "collate-dbt-artifacts-parser>=0.1.5",
        VERSIONS["azure-storage-blob"],
        VERSIONS["azure-identity"],
    },
    "db2": {"ibm-db-sa~=0.4.1", "ibm-db>=3.2.6"},
    "db2-ibmi": {
        # sqlalchemy-ibmi is pre-installed with --no-deps (SA<2 metadata conflict).
        # Its SA-1.x call sites are adapted at runtime by
        # metadata.ingestion.source.database.db2.utils.patch_ibmi_dialect
    },
    "databend": {
        "databend-driver==0.33.7",
        "databend-sqlalchemy==0.5.5",
    },
    "databricks": {
        VERSIONS["databricks-sqlalchemy"],
        VERSIONS["databricks-sdk"],
        VERSIONS["databricks-sql-connector"],
        VERSIONS["thrift"],
        "ndg-httpsclient~=0.5.1",
        "pyOpenSSL>=26.0.0",  # CVE-2026-27459 DTLS cookie callback BoF
        "pyasn1>=0.6.5",  # CVE-2026-30922, GHSA-2qm8-x737-gmw5 / -9m75-vc3g-4x39 / -fm9c-5rcf-2q5p / -mm57-4v3p-rchx
    },
    "datalake-azure": {
        VERSIONS["azure-storage-blob"],
        VERSIONS["azure-identity"],
        VERSIONS["adlfs"],
        VERSIONS["aiobotocore"],
        *COMMONS["datalake"],
    },
    "datalake-gcs": {
        VERSIONS["google-cloud-monitoring"],
        VERSIONS["google-cloud-storage"],
        VERSIONS["gcsfs"],
        VERSIONS["aiobotocore"],
        *COMMONS["datalake"],
    },
    "datalake-s3": {
        VERSIONS["s3fs"],
        VERSIONS["aiobotocore"],
        *COMMONS["datalake"],
    },
    "s3": {*COMMONS["storage-archive"]},
    "gcs": {VERSIONS["google-cloud-storage"], *COMMONS["storage-archive"]},
    "domo": {VERSIONS["pydomo"]},
    "doris": {VERSIONS["pydoris"]},
    "starrocks": {VERSIONS["pymysql"]},
    "druid": {"pydruid>=0.6.5"},
    "duckdb": {"duckdb>=1.1.0,<3", "duckdb-engine~=0.17"},
    "dynamodb": {VERSIONS["boto3"]},
    "elasticsearch": {
        VERSIONS["elasticsearch"],
    },  # also requires requests-aws4auth which is in base
    "opensearch": {VERSIONS["opensearch"]},
    "solr": {},  # uses requests, which is in base
    "exasol": {
        "sqlalchemy_exasol>=7.1.1,<8",
    },
    "glue": {VERSIONS["boto3"]},
    "great-expectations": {VERSIONS["great-expectations"]},
    "greenplum": {*COMMONS["postgres"]},
    "cockroach": {
        VERSIONS["cockroach"],
        "psycopg2-binary",
    },
    "hive": {
        *COMMONS["hive"],
        # impyla >=0.24.0 accepts the security-fixed Thrift releases.
        # Replacing sasl with pure-sasl based on https://github.com/cloudera/python-sasl/issues/30 for py 3.11
        "pure-sasl",
        "thrift-sasl~=0.4",
        "impyla~=0.24.0",
    },
    "informix": {
        # JDBC-only: the driver generation must match the server, and the
        # bson jar is fetched alongside it. See informix/dialect.py.
        "sqlalchemy-jdbcapi>=2.2.1,<3",
    },
    "iomete": {
        "iomete-sqlalchemy>=1.0.22",
        # ADBC 1.13 requires Python >=3.11; retain 1.12 for Python 3.10 compatibility.
        "adbc-driver-flightsql==1.12.0; python_version < '3.11'",
        "adbc-driver-flightsql>=1.13.0; python_version >= '3.11'",
        "adbc-driver-manager==1.12.0; python_version < '3.11'",
        "adbc-driver-manager>=1.13.0; python_version >= '3.11'",
    },
    "impala": {
        "presto-types-parser>=0.0.2",
        "impyla[kerberos]~=0.24.0",
        VERSIONS["thrift"],
        "pure-sasl",
        "thrift-sasl~=0.4",
    },
    # ADR:2026-12-17-the-iris-driver-is-an-optional-extra-also-in-the-aggregate-extras
    "iris": {
        "intersystems-irispython==5.4.1",
        "sqlalchemy-intersystems-iris==1.0.2",
    },
    "kafka": {*COMMONS["kafka"]},
    "kafkaconnect": {VERSIONS["kafka-connect"]},
    "kinesis": {VERSIONS["boto3"]},
    "nats": {*COMMONS["nats"]},
    "pubsub": {VERSIONS["google-cloud-pubsub"]},
    "looker": {
        VERSIONS["looker-sdk"],
        VERSIONS["lkml"],
        "gitpython>=3.2.1",  # CVE-2026-114145: submodule clone path validation before filesystem writes
        VERSIONS["giturlparse"],
        "python-liquid~=2.3",  # 3.x removed Template(source); Looker renders sql_table_name with it
    },
    "mcp": {"mcp~=2.3"},
    # >=3.13.0 closes CVE-2026-2635 (default creds) + CVE-2026-8147 (missing authz);
    # retains the CVE-2026-4137 (insecure tmp dir) fix from the prior >=3.11.1 floor.
    "mlflow": {"mlflow-skinny>=3.18.0,<3.19"},  # 3.18 fixes CVE-2026-150441 and supports Python 3.10.
    "mongo": {VERSIONS["mongo"], VERSIONS["pandas"], VERSIONS["numpy"]},
    "cassandra": {VERSIONS["cassandra"]},
    "couchbase": {"couchbase~=4.1"},
    "mssql": {
        # 1.0+ moved internal `tds.skipall` calls to `tds_base.skipall`, matching
        # the python-tds 1.x layout. 0.3.x raises AttributeError on every
        # server-side cursor fetch (TABNAME / COLINFO tokens) when paired with
        # python-tds 1.x.
        "sqlalchemy-pytds~=1.0",
        DATA_DIFF["mssql"],
    },
    "mssql-odbc": {
        VERSIONS["pyodbc"],
        DATA_DIFF["mssql"],
    },
    "mysql": {
        VERSIONS["pymysql"],
        VERSIONS["cloud-sql-python-connector-pymysql"],
        DATA_DIFF["mysql"],
    },
    "neo4j": {VERSIONS["neo4j"]},
    "nifi": {},  # uses requests
    "openlineage": {*COMMONS["kafka"], *COMMONS["nats"]},
    "oracle": {"oracledb>=3.4.2,<4", DATA_DIFF["oracle"]},
    "pgspider": {"psycopg2-binary", "sqlalchemy-pgspider"},
    "pinotdb": {"pinotdb~=5.0"},
    "postgres": {*COMMONS["postgres"]},
    "powerbi": {
        VERSIONS["msal"],
        VERSIONS["boto3"],
        VERSIONS["google-cloud-storage"],
        VERSIONS["azure-storage-blob"],
        VERSIONS["azure-identity"],
    },
    "prefect": {},  # uses requests
    "qliksense": {"websocket-client~=1.6.1"},
    "purview": {VERSIONS["msal"]},
    "presto": {*COMMONS["hive"], DATA_DIFF["presto"]},
    "pymssql": {"pymssql~=2.3.9"},
    "questdb": {"psycopg2-binary"},
    "quicksight": {VERSIONS["boto3"]},
    "redash": {VERSIONS["packaging"]},
    "redpanda": {*COMMONS["kafka"]},
    "redshift": {
        "sqlalchemy-redshift~=1.0.0",
        "psycopg2-binary",
        VERSIONS["geoalchemy2"],
    },
    "sagemaker": {VERSIONS["boto3"]},
    "salesforce": {*COMMONS["salesforce"]},
    "data360": {*COMMONS["salesforce"]},
    "data360pipeline": {*COMMONS["salesforce"]},
    "sample-data": {
        VERSIONS["avro"],
        VERSIONS["grpc-tools"],
        VERSIONS["sqlalchemy-bigquery"],
        VERSIONS["spacy"],
        VERSIONS["preshed"],
        VERSIONS["presidio-analyzer"],
    },
    "sap-hana": {"hdbcli", "sqlalchemy-hana"},
    "sas": {},
    "sftp": {"paramiko>=3.5,<6"},
    "singlestore": {VERSIONS["pymysql"]},
    "sklearn": {VERSIONS["scikit-learn"]},
    "snowflake": {
        VERSIONS["snowflake"],
        "snowflake-connector-python>=4.7.3,<5",  # CVE-2026-86597 sensitive data in logs
        DATA_DIFF["snowflake"],
    },
    "ssrs": {"requests-ntlm"},
    "superset": {},  # uses requests
    "tableau": {VERSIONS["tableau"], VERSIONS["validators"], VERSIONS["packaging"]},
    "tableaupipeline": {
        VERSIONS["tableau"],
        VERSIONS["validators"],
        VERSIONS["packaging"],
    },
    "teradata": {VERSIONS["teradata"], "teradatasql>=20.0.0.72"},
    "trino": {VERSIONS["trino"], DATA_DIFF["trino"]},
    "vertica": {VERSIONS["sqlalchemy-vertica"], DATA_DIFF["vertica"]},
    # SDK Data Quality: Required for DataFrame validation (DataFrameValidator)
    # Install with: pip install 'openmetadata-ingestion[pandas]'
    "pandas": {VERSIONS["pandas"], VERSIONS["numpy"]},
    "pyarrow": {VERSIONS["pyarrow"], VERSIONS["pyarrow-py310"]},
    "pii-processor": {
        VERSIONS["spacy"],
        VERSIONS["preshed"],
        VERSIONS["pandas"],
        VERSIONS["numpy"],
        VERSIONS["presidio-analyzer"],
    },
    "presidio-analyzer": {VERSIONS["presidio-analyzer"], VERSIONS["preshed"]},
}

dev = {
    "ruff~=0.15.12",
    "uvloop==0.21.0",
    "datamodel-code-generator==0.83.0",
    "boto3-stubs",
    "mypy-boto3-glue",
    "google-api-python-client-stubs",
    "google-auth-stubs",
    "types-requests",
    "pandas-stubs~=2.2",
    "scipy-stubs",
    "nox",
    "pre-commit",
    "basedpyright==1.39.3",
    "import-linter~=2.13",
    # For publishing
    "twine",
    "build",
    *plugins["sample-data"],
}

# Dependencies for unit testing in addition to dev dependencies and plugins
test_unit = {
    "pytest==9.0.3",
    "pytest-cov",
    "pytest-order",
    "pytest-rerunfailures",
    "pytest-timeout~=2.4",
    "dirty-equals",
    "faker==37.1.0",  # The version needs to be fixed to prevent flaky tests!
    # TODO: Remove once no unit test requires testcontainers
    VERSIONS["testcontainers"],
    VERSIONS["factory-boy"],
    *plugins["exasol"],
    *plugins["mcp"],
    *plugins["teradata"],
}

exasol_test = {
    "exasol-integration-test-docker-environment>=6.0.0,<7",
    "luigi>=2.8.4,<=3.6.0",
}

test = {
    # Install Airflow as it's not part of `all` plugin
    VERSIONS["opentelemetry-exporter-otlp"],
    VERSIONS["airflow"],
    VERSIONS["airflow-py310"],
    VERSIONS["pygtrie"],
    "boto3-stubs",
    "mypy-boto3-glue",
    "coverage",
    # Install GE because it's not in the `all` plugin
    VERSIONS["great-expectations"],
    "pytest==9.0.3",
    "pytest-cov",
    "pytest-xdist~=3.5",
    "pytest-order",
    "pytest-timeout~=2.4",
    "dirty-equals",
    # install dbt dependency
    "collate-dbt-artifacts-parser>=0.1.5",
    "freezegun",
    VERSIONS["databricks-sdk"],
    VERSIONS["databricks-sql-connector"],
    VERSIONS["scikit-learn"],
    VERSIONS["pyarrow"],
    VERSIONS["pyarrow-py310"],
    VERSIONS["trino"],
    VERSIONS["spacy"],
    VERSIONS["pydomo"],
    VERSIONS["looker-sdk"],
    VERSIONS["lkml"],
    VERSIONS["tableau"],
    VERSIONS["pyhive"],
    VERSIONS["mongo"],
    VERSIONS["cassandra"],
    VERSIONS["snowflake"],
    VERSIONS["elasticsearch"],
    VERSIONS["giturlparse"],
    VERSIONS["avro"],  # Sample Data
    VERSIONS["grpc-tools"],
    VERSIONS["neo4j"],
    VERSIONS["cockroach"],
    VERSIONS["pydoris"],
    VERSIONS["starrocks"],
    *plugins["vertica"],
    VERSIONS["testcontainers"],
    # S3 client for the S3Proxy-backed object-storage test containers
    "minio==7.2.5",
    *plugins["mlflow"],
    "skops",  # mlflow 3.14 switched the mlflow.sklearn serialization default to skops, which mlflow-skinny does not pull in
    *plugins["datalake-s3"],
    *plugins["kafka"],
    "kafka-python==2.3.2",
    *plugins["pii-processor"],
    "requests>=2.33.0,<3",
    f"{DATA_DIFF['mysql']}",
    *plugins["datalake-gcs"],
    *plugins["pgspider"],
    *plugins["clickhouse"],
    *plugins["databend"],
    *plugins["duckdb"],
    *plugins["dagster"],
    *plugins["oracle"],
    *plugins["mssql"],
    *plugins["sftp"],
    VERSIONS["validators"],
    VERSIONS["pyathena"],
    "python-liquid~=2.3",  # 3.x removed Template(source); Looker renders sql_table_name with it
    VERSIONS["google-cloud-bigtable"],
    *plugins["bigquery"],
    "faker==37.1.0",  # The version needs to be fixed to prevent flaky tests!
    VERSIONS["opensearch"],
    VERSIONS["kafka-connect"],
    VERSIONS["factory-boy"],
    "locust~=2.32.0",
    *plugins["exasol"],
    *exasol_test,
    *plugins["teradata"],
}

docs = {
    VERSIONS["griffe2md"],
}

e2e_test = {
    # playwright dependencies
    "pytest-playwright",
    "pytest-base-url",
    *plugins["exasol"],
    *exasol_test,
}

# Define playwright_dependencies as a set of packages required for Playwright tests
# These packages correspond to the ingestion connectors used in Playwright tests
playwright_dependencies = {
    *plugins["mysql"],
    *plugins["bigquery"],
    *plugins["kafka"],
    *plugins["mlflow"],
    *plugins["snowflake"],
    *plugins["superset"],
    *plugins["postgres"],
    *plugins["redshift"],
    *plugins["airflow"],
    *plugins["datalake-s3"],
    *plugins["dbt"],
    *plugins["presidio-analyzer"],
    *e2e_test,
    # Add other plugins as needed for Playwright tests
}


def filter_requirements(filtered: set[str]) -> list[str]:
    """Filter out requirements from base_requirements"""
    return list(
        base_requirements.union(*[requirements for plugin, requirements in plugins.items() if plugin not in filtered])
    )


setup(
    install_requires=list(base_requirements),
    extras_require={
        "dev": list(dev),
        "test": list(test),
        "test-unit": list(test_unit),
        "e2e_test": list(e2e_test),
        "exasol-test": list(exasol_test),
        "data-insight": list(plugins["elasticsearch"]),
        **{plugin: list(dependencies) for (plugin, dependencies) in plugins.items()},
        # FIXME: all-dev-env is a temporary solution to install all dependencies except
        #   those that might conflict with each other or cause issues in the dev environment
        #   This covers all development cases where none of the plugins are used
        "all-dev-env": filter_requirements({"airflow", "db2", "great-expectations", "pymssql"}),
        # enf-of-fixme
        "all": filter_requirements({"airflow", "db2", "great-expectations"}),
        "playwright": list(playwright_dependencies),
        "slim": filter_requirements(
            {
                "airflow",
                "db2",
                "great-expectations",
                "sklearn",
            }
        ),
        "docs": docs,
    },
)
