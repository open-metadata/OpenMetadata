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
Test that we can properly parse source configs
"""

from metadata.generated.schema.entity.services.connections.dashboard.lookerConnection import (
    LookerConnection,
)
from metadata.generated.schema.entity.services.connections.dashboard.metabaseConnection import (
    MetabaseConnection,
)
from metadata.generated.schema.entity.services.connections.dashboard.powerBIConnection import (
    PowerBIConnection,
)
from metadata.generated.schema.entity.services.connections.dashboard.redashConnection import (
    RedashConnection,
)
from metadata.generated.schema.entity.services.connections.dashboard.supersetConnection import (
    SupersetConnection,
)
from metadata.generated.schema.entity.services.connections.dashboard.tableauConnection import (
    TableauConnection,
)
from metadata.generated.schema.entity.services.connections.database import (
    customDatabaseConnection,
)
from metadata.generated.schema.entity.services.connections.database.azureSQLConnection import (
    AzureSQLConnection,
)
from metadata.generated.schema.entity.services.connections.database.bigQueryConnection import (
    BigQueryConnection,
)
from metadata.generated.schema.entity.services.connections.database.clickhouseConnection import (
    ClickhouseConnection,
)
from metadata.generated.schema.entity.services.connections.database.databricksConnection import (
    DatabricksConnection,
)
from metadata.generated.schema.entity.services.connections.database.db2Connection import (
    Db2Connection,
)
from metadata.generated.schema.entity.services.connections.database.dynamoDBConnection import (
    DynamoDBConnection,
)
from metadata.generated.schema.entity.services.connections.database.glueConnection import (
    GlueConnection,
)
from metadata.generated.schema.entity.services.connections.database.hiveConnection import (
    HiveConnection,
)
from metadata.generated.schema.entity.services.connections.database.impalaConnection import (
    ImpalaConnection,
)
from metadata.generated.schema.entity.services.connections.database.mariaDBConnection import (
    MariaDBConnection,
)
from metadata.generated.schema.entity.services.connections.database.mssqlConnection import (
    MssqlConnection,
)
from metadata.generated.schema.entity.services.connections.database.mysqlConnection import (
    MysqlConnection,
)
from metadata.generated.schema.entity.services.connections.database.oracleConnection import (
    OracleConnection,
)
from metadata.generated.schema.entity.services.connections.database.postgresConnection import (
    PostgresConnection,
)
from metadata.generated.schema.entity.services.connections.database.prestoConnection import (
    PrestoConnection,
)
from metadata.generated.schema.entity.services.connections.database.redshiftConnection import (
    RedshiftConnection,
)
from metadata.generated.schema.entity.services.connections.database.salesforceConnection import (
    SalesforceConnection,
)
from metadata.generated.schema.entity.services.connections.database.singleStoreConnection import (
    SingleStoreConnection,
)
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import (
    SnowflakeConnection,
)
from metadata.generated.schema.entity.services.connections.database.sqliteConnection import (
    SQLiteConnection,
)
from metadata.generated.schema.entity.services.connections.database.trinoConnection import (
    TrinoConnection,
)
from metadata.generated.schema.entity.services.connections.database.verticaConnection import (
    VerticaConnection,
)
from metadata.generated.schema.entity.services.connections.metadata.amundsenConnection import (
    AmundsenConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)


def test_amundsen():
    source = {
        "type": "amundsen",
        "serviceName": "local_amundsen",
        "serviceConnection": {
            "config": {
                "type": "Amundsen",
                "username": "neo4j",
                "password": "test",
                "hostPort": "bolt://192.168.1.8:7687",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, AmundsenConnection)
    assert config.serviceConnection.root.config.username == "neo4j"


def test_atlas():
    """TODO"""


def test_athena():
    """TODO"""


def test_azure_sql():
    source = {
        "type": "azuresql",
        "serviceName": "azuresql",
        "serviceConnection": {
            "config": {
                "type": "AzureSQL",
                "hostPort": "hostPort",
                "database": "database_name",
                "username": "username",
                "password": " password",
                "driver": "ODBC Driver 17 for SQL Server",
            }
        },
        "sourceConfig": {
            "config": {
                "schemaFilterPattern": {
                    "excludes": [
                        "mysql.*",
                        "information_schema.*",
                        "performance_schema.*",
                        "sys.*",
                    ]
                }
            }
        },
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, AzureSQLConnection)
    assert config.serviceConnection.root.config.database == "database_name"


def test_bigquery():
    source = {
        "type": "bigquery",
        "serviceName": "local_bigquery",
        "serviceConnection": {
            "config": {
                "type": "BigQuery",
                "credentials": {
                    "gcpConfig": {
                        "type": "service_account",
                        "projectId": "projectID",
                        "privateKeyId": "privateKeyId",
                        "privateKey": "privateKey",
                        "clientEmail": "clientEmail",
                        "clientId": "1234",
                        "authUri": "https://accounts.google.com/o/oauth2/auth",
                        "tokenUri": "https://oauth2.googleapis.com/token",
                        "authProviderX509CertUrl": "https://www.googleapis.com/oauth2/v1/certs",
                        "clientX509CertUrl": "https://cert.url",
                    }
                },
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, BigQueryConnection)
    assert config.serviceConnection.root.config.credentials.gcpConfig.privateKeyId == "privateKeyId"


def test_clickhouse():
    source = {
        "type": "clickhouse",
        "serviceName": "local_clickhouse",
        "serviceConnection": {
            "config": {
                "type": "Clickhouse",
                "username": "default",
                "password": "",
                "hostPort": "localhost:8123",
                "databaseSchema": "default",
            }
        },
        "sourceConfig": {
            "config": {
                "type": "DatabaseMetadata",
                "schemaFilterPattern": {
                    "excludes": [
                        "system.*",
                        "information_schema.*",
                        "INFORMATION_SCHEMA.*",
                    ]
                },
            }
        },
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, ClickhouseConnection)
    assert config.serviceConnection.root.config.databaseSchema == "default"


def test_databricks():
    source = {
        "type": "databricks",
        "serviceName": "local_databricks",
        "serviceConnection": {
            "config": {
                "authType": {
                    "azureClientId": "3df43ed7-5f2f-46bb-9793-384c6374a81d",
                    "azureClientSecret": "secret-value",
                    "azureTenantId": "3df43ed7-5g1f-46bb-9793-384c6374a81d",
                },
                "hostPort": "localhost:443",
                "httpPath": "<http path of databricks cluster>",
                "connectionArguments": {"http_path": "<http path of databricks cluster>"},
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, DatabricksConnection)
    assert config.serviceConnection.root.config.hostPort == "localhost:443"


def test_db2():
    source = {
        "type": "db2",
        "serviceName": "local_db2",
        "serviceConnection": {
            "config": {
                "type": "Db2",
                "username": "openmetadata_user",
                "password": "openmetadata_password",
                "hostPort": "localhost:50000",
                "database": "db",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, Db2Connection)
    assert config.serviceConnection.root.config.database == "db"


def test_druid():
    """TODO"""


def test_dynamo_db():
    source = {
        "type": "dynamodb",
        "serviceName": "local_dynamodb",
        "serviceConnection": {
            "config": {
                "type": "DynamoDB",
                "awsConfig": {
                    "awsAccessKeyId": "aws_access_key_id",
                    "awsSecretAccessKey": "aws_secret_access_key",
                    "awsRegion": "us-east-2",
                    "endPointURL": "https://dynamodb.us-east-2.amazonaws.com",
                },
                "databaseName": "custom_database_name",
            }
        },
        "sourceConfig": {
            "config": {
                "type": "DatabaseMetadata",
                "tableFilterPattern": {"includes": [""]},
            }
        },
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, DynamoDBConnection)
    assert config.serviceConnection.root.config.awsConfig.awsRegion == "us-east-2"


def test_glue():
    source = {
        "type": "glue",
        "serviceName": "local_glue",
        "serviceConnection": {
            "config": {
                "type": "Glue",
                "awsConfig": {
                    "awsAccessKeyId": "aws accessKey id",
                    "awsSecretAccessKey": "aws secret access key",
                    "awsRegion": "us-east-1",
                    "endPointURL": "https://glue.region.amazonaws.com",
                },
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, GlueConnection)
    assert config.serviceConnection.root.config.awsConfig.awsRegion == "us-east-1"


def test_hive():
    source = {
        "type": "hive",
        "serviceName": "local_hive",
        "serviceConnection": {"config": {"type": "Hive", "hostPort": "localhost:10000"}},
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, HiveConnection)
    assert config.serviceConnection.root.config.hostPort == "localhost:10000"


def test_impala():
    source = {
        "type": "impala",
        "serviceName": "local_impala",
        "serviceConnection": {"config": {"type": "Impala", "hostPort": "localhost:21050"}},
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, ImpalaConnection)
    assert config.serviceConnection.root.config.hostPort == "localhost:21050"


def test_kafka():
    """TODO"""


def test_ldap():
    """TODO"""


def test_looker():
    source = {
        "type": "looker",
        "serviceName": "local_looker",
        "serviceConnection": {
            "config": {
                "type": "Looker",
                "clientId": "username",
                "clientSecret": "password",
                "hostPort": "http://hostPort",
            }
        },
        "sourceConfig": {"config": {}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, LookerConnection)
    assert config.serviceConnection.root.config.clientId == "username"


def test_mariadb():
    source = {
        "type": "mariadb",
        "serviceName": "local_mariadb",
        "serviceConnection": {
            "config": {
                "type": "MariaDB",
                "username": "openmetadata_user",
                "password": "openmetadata_password",
                "hostPort": "localhost:3306",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, MariaDBConnection)
    assert config.serviceConnection.root.config.username == "openmetadata_user"


def test_metabase():
    source = {
        "type": "metabase",
        "serviceName": "test",
        "serviceConnection": {
            "config": {
                "type": "Metabase",
                "username": "username",
                "password": "password",
                "hostPort": "http://hostPort",
            }
        },
        "sourceConfig": {"config": {"dashboardFilterPattern": {}, "chartFilterPattern": {}}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, MetabaseConnection)
    assert config.serviceConnection.root.config.username == "username"


def test_metadata():
    """TODO"""


def test_mlflow():
    """TODO"""


def test_mssql():
    source = {
        "type": "mssql",
        "serviceName": "local_mssql",
        "serviceConnection": {
            "config": {
                "type": "Mssql",
                "database": "catalog_test",
                "username": "sa",
                "password": "test!Password",
                "hostPort": "localhost:1433",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, MssqlConnection)
    assert config.serviceConnection.root.config.database == "catalog_test"


def test_mysql():
    source = {
        "type": "mysql",
        "serviceName": "local_mysql",
        "serviceConnection": {
            "config": {
                "type": "Mysql",
                "username": "openmetadata_user",
                "authType": {"password": "openmetadata_password"},
                "hostPort": "localhost:3306",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, MysqlConnection)
    assert config.serviceConnection.root.config.authType.password.get_secret_value() == "openmetadata_password"


def test_oracle():
    source = {
        "type": "oracle",
        "serviceName": "local_oracle",
        "serviceConnection": {
            "config": {
                "hostPort": "hostPort",
                "username": "username",
                "password": "password",
                "type": "Oracle",
                "oracleConnectionType": {"oracleServiceName": "TESTDB"},
            }
        },
        "sourceConfig": {"config": {}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, OracleConnection)
    assert config.serviceConnection.root.config.oracleConnectionType.oracleServiceName == "TESTDB"


def test_postgres():
    source = {
        "type": "postgres",
        "serviceName": "local_postgres",
        "serviceConnection": {
            "config": {
                "type": "Postgres",
                "username": "openmetadata_user",
                "authType": {
                    "password": "openmetadata_password",
                },
                "hostPort": "localhost:5432",
                "database": "pagila",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, PostgresConnection)
    assert config.serviceConnection.root.config.database == "pagila"


def test_powerbi():
    source = {
        "type": "powerbi",
        "serviceName": "local_powerbi",
        "serviceConnection": {
            "config": {
                "clientId": "client_id",
                "clientSecret": "client_secret",
                "tenantId": "tenant_id",
                "scope": ["https://analysis.windows.net/powerbi/api/.default"],
                "type": "PowerBI",
            }
        },
        "sourceConfig": {"config": {"dashboardFilterPattern": {"includes": ["Supplier Quality Analysis Sample"]}}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, PowerBIConnection)
    assert config.serviceConnection.root.config.tenantId == "tenant_id"


def test_presto():
    source = {
        "type": "presto",
        "serviceName": "local_presto",
        "serviceConnection": {
            "config": {
                "type": "Presto",
                "hostPort": "localhost:8080",
                "catalog": "tpcds",
                "username": "admin",
                "password": "password",
            }
        },
        "sourceConfig": {"config": {"generateSampleData": False}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, PrestoConnection)
    assert config.serviceConnection.root.config.catalog == "tpcds"


def test_redash():
    source = {
        "type": "redash",
        "serviceName": "local_redash",
        "serviceConnection": {
            "config": {
                "type": "Redash",
                "hostPort": "http://localhost:5000",
                "username": "random",
                "apiKey": "api_key",
            }
        },
        "sourceConfig": {"config": {"dashboardFilterPattern": {}, "chartFilterPattern": {}}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, RedashConnection)
    assert config.serviceConnection.root.config.apiKey.get_secret_value() == "api_key"


def test_redshift():
    source = {
        "type": "redshift",
        "serviceName": "aws_redshift",
        "serviceConnection": {
            "config": {
                "hostPort": "cluster.name.region.redshift.amazonaws.com:5439",
                "username": "username",
                "authType": {"password": "strong_password"},
                "database": "dev",
                "type": "Redshift",
            }
        },
        "sourceConfig": {"config": {"schemaFilterPattern": {"excludes": ["information_schema.*", "[\\w]*event_vw.*"]}}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, RedshiftConnection)
    assert config.serviceConnection.root.config.database == "dev"


def test_s3():
    """TODO"""


def test_salesforce():
    source = {
        "type": "salesforce",
        "serviceName": "local_salesforce",
        "serviceConnection": {
            "config": {
                "type": "Salesforce",
                "salesforceDomain": "localhost",
                "username": "username",
                "password": "password",
                "securityToken": "securityToken",
                "sobjectNames": ["sobjectName"],
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, SalesforceConnection)
    assert config.serviceConnection.root.config.sobjectNames == ["sobjectName"]


def test_sample_data():
    source = {
        "type": "sample-data",
        "serviceName": "sample_data",
        "serviceConnection": {
            "config": {
                "type": "CustomDatabase",
                "sourcePythonClass": "metadata.ingestion.source.database.sample_data.SampleDataSource",
                "connectionOptions": {"sampleDataFolder": "./examples/sample_data"},
            }
        },
        "sourceConfig": {},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(
        config.serviceConnection.root.config,
        customDatabaseConnection.CustomDatabaseConnection,
    )
    assert (
        config.serviceConnection.root.config.sourcePythonClass
        == "metadata.ingestion.source.database.sample_data.SampleDataSource"
    )


def test_singlestore():
    source = {
        "type": "singlestore",
        "serviceName": "local_singlestore",
        "serviceConnection": {
            "config": {
                "type": "SingleStore",
                "username": "openmetadata_user",
                "password": "openmetadata_password",
                "hostPort": "localhost:3306",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, SingleStoreConnection)
    assert config.serviceConnection.root.config.hostPort == "localhost:3306"


def test_snowflake():
    source = {
        "type": "snowflake",
        "serviceName": "snowflake",
        "serviceConnection": {
            "config": {
                "type": "Snowflake",
                "username": "username",
                "password": "password",
                "database": "database_name",
                "warehouse": "warehouse_name",
                "account": "account.region_name.cloud_service",
                "connectionArguments": {"private_key": "private_key"},
            }
        },
        "sourceConfig": {
            "config": {
                "schemaFilterPattern": {
                    "excludes": [
                        "mysql.*",
                        "information_schema.*",
                        "performance_schema.*",
                        "sys.*",
                    ]
                }
            }
        },
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, SnowflakeConnection)
    assert config.serviceConnection.root.config.warehouse == "warehouse_name"


def test_sqlite():
    source = {
        "type": "sqlite",
        "serviceName": "my_service",
        "serviceConnection": {"config": {"type": "SQLite"}},
        "sourceConfig": {"config": {}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, SQLiteConnection)
    assert config.serviceConnection.root.config.type.value == "SQLite"


def test_superset():
    source = {
        "type": "superset",
        "serviceName": "local_superset",
        "serviceConnection": {
            "config": {
                "hostPort": "http://localhost:8080",
                "connection": {
                    "provider": "db",
                    "username": "admin",
                    "password": "admin",
                },
                "type": "Superset",
            }
        },
        "sourceConfig": {"config": {"chartFilterPattern": {}, "dashboardFilterPattern": {}}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, SupersetConnection)
    assert config.serviceConnection.root.config.connection.username == "admin"


def test_tableau():
    source = {
        "type": "tableau",
        "serviceName": "local_tableau",
        "serviceConnection": {
            "config": {
                "type": "Tableau",
                "authType": {"username": "username", "password": "password"},
                "hostPort": "http://localhost",
                "siteName": "site_name",
            }
        },
        "sourceConfig": {"config": {"dashboardFilterPattern": {}, "chartFilterPattern": {}}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, TableauConnection)
    assert config.serviceConnection.root.config.siteName == "site_name"


def test_trino():
    source = {
        "type": "trino",
        "serviceName": "local_trino",
        "serviceConnection": {
            "config": {
                "type": "Trino",
                "hostPort": "localhost:8080",
                "username": "user",
                "catalog": "tpcds",
            }
        },
        "sourceConfig": {"config": {}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, TrinoConnection)
    assert config.serviceConnection.root.config.catalog == "tpcds"


def test_vertica():
    source = {
        "type": "vertica",
        "serviceName": "local_vertica",
        "serviceConnection": {
            "config": {
                "type": "Vertica",
                "username": "openmetadata_user",
                "password": "",
                "hostPort": "localhost:5433",
                "database": "custom_database_name",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    }

    config: WorkflowSource = WorkflowSource.model_validate(source)
    assert isinstance(config.serviceConnection.root.config, VerticaConnection)
    assert config.serviceConnection.root.config.database == "custom_database_name"
