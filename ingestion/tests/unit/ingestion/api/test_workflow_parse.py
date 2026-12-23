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
Test Workflow pydantic parsing
"""

from copy import deepcopy
from unittest import TestCase

import pytest
from pydantic import ValidationError

from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.generated.schema.entity.services.connections.api.restConnection import (
    RestConnection,
)
from metadata.generated.schema.entity.services.connections.dashboard.tableauConnection import (
    TableauConnection,
)
from metadata.generated.schema.entity.services.connections.database.glueConnection import (
    GlueConnection,
)
from metadata.generated.schema.entity.services.connections.messaging.kafkaConnection import (
    KafkaConnection,
)
from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
    OpenMetadataConnection,
)
from metadata.generated.schema.entity.services.dashboardService import (
    DashboardConnection,
)
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import (
    IngestionPipeline,
)
from metadata.generated.schema.entity.services.messagingService import (
    MessagingConnection,
)
from metadata.generated.schema.entity.services.metadataService import MetadataConnection
from metadata.generated.schema.metadataIngestion.apiServiceMetadataPipeline import (
    ApiServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.databaseServiceProfilerPipeline import (
    DatabaseServiceProfilerPipeline,
)
from metadata.generated.schema.metadataIngestion.pipelineServiceMetadataPipeline import (
    PipelineServiceMetadataPipeline,
)
from metadata.ingestion.api.parser import (
    InvalidWorkflowException,
    ParsingConfigurationError,
    get_connection_class,
    get_service_type,
    get_source_config_class,
    parse_automation_workflow_gracefully,
    parse_ingestion_pipeline_config_gracefully,
    parse_workflow_config_gracefully,
)


class TestWorkflowParse(TestCase):
    """
    Test parsing scenarios of JSON Schemas
    """

    def test_get_service_type(self):
        """
        Test that we can get the service type of source
        """

        database_service = get_service_type("Mysql")
        self.assertEqual(database_service, DatabaseConnection)

        dashboard_service = get_service_type("Looker")
        self.assertEqual(dashboard_service, DashboardConnection)

        messaging_service = get_service_type("Kafka")
        self.assertEqual(messaging_service, MessagingConnection)

        metadata_service = get_service_type("Amundsen")
        self.assertEqual(metadata_service, MetadataConnection)

        with self.assertRaises(ValueError) as err:
            get_service_type("random")

        self.assertEqual("Cannot find the service type of random", str(err.exception))

    def test_get_connection_class(self):
        """
        Check that we can correctly build the connection module ingredients
        """
        source_type = "Glue"
        connection = get_connection_class(source_type, get_service_type(source_type))
        self.assertEqual(connection, GlueConnection)

        source_type = "Tableau"
        connection = get_connection_class(source_type, get_service_type(source_type))
        self.assertEqual(connection, TableauConnection)

        source_type = "OpenMetadata"
        connection = get_connection_class(source_type, get_service_type(source_type))
        self.assertEqual(connection, OpenMetadataConnection)

        source_type = "Kafka"
        connection = get_connection_class(source_type, get_service_type(source_type))
        self.assertEqual(connection, KafkaConnection)

        source_type = "Rest"
        connection = get_connection_class(source_type, get_service_type(source_type))
        self.assertEqual(connection, RestConnection)

        # Test all-uppercase source types (SAS, SSAS)
        from metadata.generated.schema.entity.services.connections.database.sasConnection import (
            SASConnection,
        )
        from metadata.generated.schema.entity.services.connections.database.ssasConnection import (
            SSASConnection,
        )

        source_type = "SAS"
        connection = get_connection_class(source_type, get_service_type(source_type))
        self.assertEqual(connection, SASConnection)

        source_type = "SSAS"
        connection = get_connection_class(source_type, get_service_type(source_type))
        self.assertEqual(connection, SSASConnection)

    def test_get_source_config_class(self):
        """
        Check that we can correctly build the connection module ingredients
        """
        source_config_type = "Profiler"
        connection = get_source_config_class(source_config_type)
        self.assertEqual(connection, DatabaseServiceProfilerPipeline)

        source_config_type = "DatabaseMetadata"
        connection = get_source_config_class(source_config_type)
        self.assertEqual(connection, DatabaseServiceMetadataPipeline)

        source_config_type = "PipelineMetadata"
        connection = get_source_config_class(source_config_type)
        self.assertEqual(connection, PipelineServiceMetadataPipeline)

        source_config_type = "DashboardMetadata"
        connection = get_source_config_class(source_config_type)
        self.assertEqual(connection, DashboardServiceMetadataPipeline)

        source_config_type = "ApiMetadata"
        connection = get_source_config_class(source_config_type)
        self.assertEqual(connection, ApiServiceMetadataPipeline)

    def test_parsing_ok(self):
        """
        Test MSSQL JSON Config parsing OK
        """

        config_dict = {
            "source": {
                "type": "mssql",
                "serviceName": "test_mssql",
                "serviceConnection": {
                    "config": {
                        "type": "Mssql",
                        "database": "master",
                        "username": "sa",
                        "password": "MY%password",
                        "hostPort": "random:1433",
                    }
                },
                "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "loggerLevel": "WARN",
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {"jwtToken": "token"},
                },
            },
        }

        parsed = parse_workflow_config_gracefully(config_dict)
        self.assertEqual(parsed.source.serviceName, "test_mssql")
        connection = parsed.source.serviceConnection.root.config
        self.assertEqual(connection.hostPort, "random:1433")
        self.assertEqual(connection.password.get_secret_value(), "MY%password")
        self.assertEqual(parsed.workflowConfig.loggerLevel.value, "WARN")

    def test_parsing_ko_mssql(self):
        """
        Test MSSQL JSON Config parsing KO
        """

        config_dict = {
            "source": {
                "type": "mssql",
                "serviceName": "test_mssql",
                "serviceConnection": {
                    "config": {
                        "type": "Mssql",
                        "database": "master",
                        "username": "sa",
                        "password": "MY%password",
                        "hostPort": "localhost:1433",
                        "random": "extra",
                    }
                },
                "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "loggerLevel": "WARN",
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "no-auth",
                },
            },
        }

        with self.assertRaises(ParsingConfigurationError) as err:
            parse_workflow_config_gracefully(config_dict)

        self.assertIn(
            "We encountered an error parsing the configuration of your MssqlConnection.\nYou might need to review your config based on the original cause of this failure:\n\t - Extra parameter 'random'",
            str(err.exception),
        )
        # An extra field is reported once, not again as an invalid value
        self.assertNotIn("Invalid parameter value for 'random'", str(err.exception))

    def test_parsing_ko_mssql_source_config(self):
        """
        Test MSSQL JSON Config parsing KO
        """

        config_dict = {
            "source": {
                "type": "mssql",
                "serviceName": "test_mssql",
                "serviceConnection": {
                    "config": {
                        "type": "Mssql",
                        "database": "master",
                        "username": "sa",
                        "password": "MY%password",
                        "hostPort": "localhost:1433",
                    }
                },
                "sourceConfig": {"config": {"type": "DatabaseMetadata", "random": "extra"}},
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "loggerLevel": "WARN",
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "no-auth",
                },
            },
        }

        with self.assertRaises(ParsingConfigurationError) as err:
            parse_workflow_config_gracefully(config_dict)

        self.assertIn(
            "We encountered an error parsing the configuration of your DatabaseServiceMetadataPipeline.\nYou might need to review your config based on the original cause of this failure:\n\t - Extra parameter 'random'",
            str(err.exception),
        )

    def test_parsing_ko_glue(self):
        """
        Test Glue JSON Config parsing OK
        """

        config_dict = {
            "source": {
                "type": "glue",
                "serviceName": "local_glue",
                "serviceConnection": {
                    "config": {
                        "type": "Glue",
                        "awsConfig": {
                            "awsSecretAccessKey": "aws secret access key",
                            "awsRegion": "us-east-1",
                            "endPointURL": "https://glue.<region_name>.amazonaws.com/",
                        },
                        "random": "extra",
                    }
                },
                "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "no-auth",
                }
            },
        }

        with self.assertRaises(ParsingConfigurationError) as err:
            parse_workflow_config_gracefully(config_dict)

        self.assertIn(
            "We encountered an error parsing the configuration of your GlueConnection.\nYou might need to review your config based on the original cause of this failure:\n\t - Extra parameter 'random'",
            str(err.exception),
        )

    def test_parsing_ko_airbyte(self):
        """
        Test Glue JSON Config parsing OK
        """

        config_dict = {
            "source": {
                "type": "airbyte",
                "serviceName": "local_airbyte",
                "serviceConnection": {"config": {"type": "Airbyte", "hostPort": "http://localhost:8000"}},
                "sourceConfig": {"config": {"type": "PipelineMetadata", "random": "extra"}},
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "no-auth",
                }
            },
        }

        with self.assertRaises(ParsingConfigurationError) as err:
            parse_workflow_config_gracefully(config_dict)

        self.assertIn(
            "We encountered an error parsing the configuration of your PipelineServiceMetadataPipeline.\nYou might need to review your config based on the original cause of this failure:\n\t - Extra parameter 'random'",
            str(err.exception),
        )

    def test_parsing_matillion_pipeline(self):
        """
        Test Matillion JSON Config parsing OK
        """

        config_dict = {
            "source": {
                "type": "Matillion",
                "serviceName": "local_Matillion_123",
                "serviceConnection": {
                    "config": {
                        "type": "Matillion",
                        "connection": {
                            "type": "MatillionETL",
                            "hostPort": "hostport",
                            "username": "username",
                            "password": "password",
                            "sslConfig": {
                                "caCertificate": "-----BEGIN CERTIFICATE-----\nsample certificate\n-----END CERTIFICATE-----\n"
                            },
                        },
                    }
                },
                "sourceConfig": {"config": {"type": "PipelineMetadata", "includeLineage": True}},
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "loggerLevel": "DEBUG",
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {
                        "jwtToken": "eyJraWQiOiJHYjM4OWEtOWY3Ni1nZGpzLWE5MmotMDI0MmJrOTQzNTYiLCJ0eXAiOiJKV1QiLCJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJhZG1pbiIsImlzQm90IjpmYWxzZSwiaXNzIjoib3Blbi1tZXRhZGF0YS5vcmciLCJpYXQiOjE2NjM5Mzg0NjIsImVtYWlsIjoiYWRtaW5Ab3Blbm1ldGFkYXRhLm9yZyJ9.tS8um_5DKu7HgzGBzS1VTA5uUjKWOCU0B_j08WXBiEC0mr0zNREkqVfwFDD-d24HlNEbrqioLsBuFRiwIWKc1m_ZlVQbG7P36RUxhuv2vbSp80FKyNM-Tj93FDzq91jsyNmsQhyNv_fNr3TXfzzSPjHt8Go0FMMP66weoKMgW2PbXlhVKwEuXUHyakLLzewm9UMeQaEiRzhiTMU3UkLXcKbYEJJvfNFcLwSl9W8JCO_l0Yj3ud-qt_nQYEZwqW6u5nfdQllN133iikV4fM5QZsMCnm8Rq1mvLR0y9bmJiD7fwM1tmJ791TUWqmKaTnP49U493VanKpUAfzIiOiIbhg"
                    },
                },
            },
        }
        self.assertTrue(parse_workflow_config_gracefully(config_dict))

        del config_dict["source"]["serviceConnection"]["config"]["connection"]["sslConfig"]
        self.assertTrue(parse_workflow_config_gracefully(config_dict))
        del config_dict["source"]["serviceConnection"]["config"]["connection"]["username"]
        del config_dict["source"]["serviceConnection"]["config"]["connection"]["hostPort"]
        del config_dict["source"]["serviceConnection"]["config"]["connection"]["password"]
        with self.assertRaises(ParsingConfigurationError) as err:
            parse_workflow_config_gracefully(config_dict)

        self.assertIn(
            "We encountered an error parsing the configuration of your MatillionConnection.\n"
            "You might need to review your config based on the original cause of this failure:\n"
            "\t - Missing parameter in ('connection', 'function-after[parse_name(), MatillionEtlAuthConfig]', 'hostPort')\n"
            "\t - Missing parameter in ('connection', 'function-after[parse_name(), MatillionEtlAuthConfig]', 'username')\n"
            "\t - Missing parameter in ('connection', 'function-after[parse_name(), MatillionEtlAuthConfig]', 'password')\n"
            "\t - Invalid parameter value for ('connection', 'function-after[parse_name(), MatillionDpcAuthConfig]', 'type')",
            str(err.exception),
        )

    def test_parsing_ingestion_pipeline_mysql(self):
        """
        Test parsing of ingestion_pipeline for MYSQL
        """
        config_dict = {
            "id": "08868b3e-cd02-4257-a545-9080856371a0",
            "name": "qwfef_metadata_SPWHTqVO",
            "pipelineType": "metadata",
            "sourceConfig": {
                "config": {
                    "type": "DatabaseMetadata",
                    "includeTags": True,
                    "includeViews": True,
                    "includeTables": True,
                    "queryLogDuration": 1,
                    "markDeletedTables": True,
                    "tableFilterPattern": {"excludes": [], "includes": []},
                    "useFqnForFiltering": True,
                    "schemaFilterPattern": {"excludes": [], "includes": []},
                    "databaseFilterPattern": {"excludes": [], "includes": []},
                    "includeStoredProcedures": True,
                    "queryParsingTimeoutLimit": 300,
                    "markDeletedStoredProcedures": True,
                }
            },
            "airflowConfig": {
                "retries": 0,
                "startDate": "2023-12-19T00:00:00.000000Z",
                "retryDelay": 300,
                "concurrency": 1,
                "maxActiveRuns": 1,
                "pausePipeline": False,
                "pipelineCatchup": False,
                "pipelineTimezone": "UTC",
                "scheduleInterval": "0 * * * *",
                "workflowDefaultView": "tree",
                "workflowDefaultViewOrientation": "LR",
            },
        }

        self.assertIsInstance(
            parse_ingestion_pipeline_config_gracefully(config_dict),
            IngestionPipeline,
        )

        config_dict_ko = {
            "id": "08868b3e-cd02-4257-a545-9080856371a0",
            "name": "qwfef_metadata_SPWHTqVO",
            "pipelineType": "metadata",
            "sourceConfig": {
                "config": {
                    "type": "DatabaseMetadata",
                    "includeTags": True,
                    "includeViews": True,
                    "includeTables": True,
                    "viewLogDuration": 1,
                    "markDeletedTables": True,
                    "tFilterPattern": {"excludes": [], "includes": []},
                    "useFqnForFiltering": True,
                    "schemaFilterPattern": {"excludes": [], "includes": []},
                    "databaseFilterPattern": {"excludes": [], "includes": []},
                    "includeStoredProcedures": True,
                    "queryParsingTimeoutLimit": 300,
                    "markDeletedStoredProcedures": True,
                }
            },
            "airflowConfig": {
                "retries": 0,
                "startDate": "2023-12-19T00:00:00.000000Z",
                "retryDelay": 300,
                "concurrency": 1,
                "maxActiveRuns": 1,
                "pausePipeline": False,
                "pipelineCatchup": False,
                "pipelineTimezone": "UTC",
                "scheduleInterval": "0 * * * *",
                "workflowDefaultView": "tree",
                "workflowDefaultViewOrientation": "LR",
            },
        }

        with self.assertRaises(ValidationError) as err:
            parse_ingestion_pipeline_config_gracefully(config_dict_ko)
        self.assertIn(
            "2 validation errors for DatabaseServiceMetadataPipeline\nviewLogDuration\n  Extra inputs are not permitted",
            str(err.exception),
        )

    def test_parsing_ingestion_pipeline_dagster(self):
        """
        Test parsing of ingestion_pipeline for Dagster
        """
        config_dict = {
            "id": "da50179a-02c8-42d1-a8bd-3002a49649a6",
            "name": "dagster_dev_metadata_G6pRkj7X",
            "pipelineType": "metadata",
            "sourceConfig": {
                "config": {
                    "type": "PipelineMetadata",
                    "includeTags": True,
                    "includeOwners": True,
                    "lineageInformation": {"dbServiceNames": ["dev"]},
                    "includeLineage": True,
                    "markDeletedPipelines": True,
                    "pipelineFilterPattern": {
                        "excludes": [],
                        "includes": ["test_pipeline"],
                    },
                }
            },
            "airflowConfig": {
                "retries": 0,
                "startDate": "2023-12-19T00:00:00.000000Z",
                "retryDelay": 300,
                "concurrency": 1,
                "maxActiveRuns": 1,
                "pausePipeline": False,
                "pipelineCatchup": False,
                "pipelineTimezone": "UTC",
                "scheduleInterval": "0 * * * *",
                "workflowDefaultView": "tree",
                "workflowDefaultViewOrientation": "LR",
            },
        }
        self.assertIsInstance(
            parse_ingestion_pipeline_config_gracefully(config_dict),
            IngestionPipeline,
        )

        config_dict_ko = {
            "id": "da50179a-02c8-42d1-a8bd-3002a49649a6",
            "name": "dagster_dev_metadata_G6pRkj7X",
            "pipelineType": "metadata",
            "sourceConfig": {
                "config": {
                    "type": "PipelineMetadata",
                    "includeTags": True,
                    "includeOwners": True,
                    "lineageInformation": {"dbServiceNames": ["dev"]},
                    "includeViewLineage": True,
                    "markDeletedDbs": True,
                    "pipelineFilterPatterns": {
                        "excludes": [],
                        "includes": ["test_pipeline"],
                    },
                }
            },
            "airflowConfig": {
                "retries": 0,
                "startDate": "2023-12-19T00:00:00.000000Z",
                "retryDelay": 300,
                "concurrency": 1,
                "maxActiveRuns": 1,
                "pausePipeline": False,
                "pipelineCatchup": False,
                "pipelineTimezone": "UTC",
                "scheduleInterval": "0 * * * *",
                "workflowDefaultView": "tree",
                "workflowDefaultViewOrientation": "LR",
            },
        }

        with self.assertRaises(ValidationError) as err:
            parse_ingestion_pipeline_config_gracefully(config_dict_ko)
        self.assertIn(
            "3 validation errors for PipelineServiceMetadataPipeline\nincludeViewLineage\n  Extra inputs are not permitted",
            str(err.exception),
        )

    def test_parsing_automation_workflow_airflow(self):
        """
        Test parsing of automation workflow for airflow
        """
        config_dict = {
            "id": "8b735b2c-194e-41a4-b383-96253f936293",
            "name": "test-connection-Airflow-WhCTUSXJ",
            "deleted": False,
            "request": {
                "connection": {
                    "config": {
                        "type": "Airflow",
                        "hostPort": "https://localhost:8080",
                        "connection": {
                            "type": "Mysql",
                            "scheme": "mysql+pymysql",
                            "authType": {"password": "fernet:demo_password"},
                            "hostPort": "mysql:3306",
                            "username": "admin@openmetadata.org",
                            "databaseName": "airflow_db",
                            "supportsProfiler": True,
                            "supportsQueryComment": True,
                            "supportsDBTExtraction": True,
                            "supportsMetadataExtraction": True,
                        },
                        "numberOfStatus": 10,
                        "supportsMetadataExtraction": True,
                    }
                },
                "serviceName": "airflow_test_two",
                "serviceType": "Pipeline",
                "connectionType": "Airflow",
                "secretsManagerProvider": "db",
            },
            "version": 0.1,
            "updatedAt": 1703157653864,
            "updatedBy": "admin",
            "workflowType": "TEST_CONNECTION",
            "fullyQualifiedName": "test-connection-Airflow-WhCTUSXJ",
        }
        self.assertIsInstance(
            parse_automation_workflow_gracefully(config_dict),
            AutomationWorkflow,
        )

        config_dict_ko = {
            "id": "8b735b2c-194e-41a4-b383-96253f936293",
            "name": "test-connection-Airflow-WhCTUSXJ",
            "deleted": False,
            "request": {
                "connection": {
                    "config": {
                        "type": "Airflow",
                        "hostPort": "http:://localhost:8080",
                        "connection": {
                            "type": "Mysql",
                            "scheme": "mysql+pymysql",
                            "authType": {"password": "fernet:demo_password"},
                            "hostPort": "mysql:3306",
                            "username": "admin@openmetadata.org",
                            "databaseName": "airflow_db",
                            "supportsProfiler": True,
                            "supportsQueryComment": True,
                            "supportsDBTExtraction": True,
                            "supportsMetadataExtraction": True,
                        },
                        "numberOfStatus": 10,
                        "supportsMetadataExtraction": True,
                    }
                },
                "serviceName": "airflow_test_two",
                "serviceType": "Pipeline",
                "connectionType": "Airflow",
                "secretsManagerProvider": "db",
            },
            "version": 0.1,
            "updatedAt": 1703157653864,
            "updatedBy": "admin",
            "workflowType": "TEST_CONNECTION",
            "fullyQualifiedName": "test-connection-Airflow-WhCTUSXJ",
        }

        with self.assertRaises(ValidationError) as err:
            parse_automation_workflow_gracefully(config_dict_ko)
        self.assertIn(
            "1 validation error for AirflowConnection\nhostPort\n  Input should be a valid URL",
            str(err.exception),
        )

        config_dict_ko_2 = {
            "id": "8b735b2c-194e-41a4-b383-96253f936293",
            "name": "test-connection-Airflow-WhCTUSXJ",
            "deleted": False,
            "request": {
                "connection": {
                    "config": {
                        "type": "Airflow",
                        "hostPort": "https://localhost:8080",
                        "connection": {
                            "type": "Mysql",
                            "scheme": "mysql+pymysql",
                            "authType": {"password": "fernet:demo_password"},
                            "hostPort": "mysql:3306",
                            "usernam": "admin@openmetadata.org",
                            "databaseName": "airflow_db",
                            "supportsProfile": True,
                            "supportsQueryComment": True,
                            "supportsDBTExtraction": True,
                            "supportsMetadataExtraction": True,
                        },
                        "numberOfStatus": 10,
                        "supportsMetadataExtraction": True,
                    }
                },
                "serviceName": "airflow_test_two",
                "serviceType": "Pipeline",
                "connectionType": "Airflow",
                "secretsManagerProvider": "db",
            },
            "version": 0.1,
            "updatedAt": 1703157653864,
            "updatedBy": "admin",
            "workflowType": "TEST_CONNECTION",
            "fullyQualifiedName": "test-connection-Airflow-WhCTUSXJ",
        }

        with self.assertRaises(ValidationError) as err:
            parse_automation_workflow_gracefully(config_dict_ko_2)
        self.assertIn(
            "3 validation errors for MysqlConnection\nusername\n  Field required",
            str(err.exception),
        )

    def test_parsing_automation_workflow_athena(self):
        """
        Test parsing of automation workflow for airflow
        """
        config_dict = {
            "id": "850b194c-3d1b-4f6f-95df-83e3df5ccb24",
            "name": "test-connection-Athena-EHnc3Ral",
            "deleted": False,
            "request": {
                "connection": {
                    "config": {
                        "type": "Athena",
                        "scheme": "awsathena+rest",
                        "awsConfig": {
                            "awsRegion": "us-east-2",
                            "assumeRoleSessionName": "OpenMetadataSession",
                        },
                        "workgroup": "primary",
                        "s3StagingDir": "s3://athena-postgres/output/",
                        "supportsProfiler": True,
                        "supportsQueryComment": True,
                        "supportsDBTExtraction": True,
                        "supportsUsageExtraction": True,
                        "supportsLineageExtraction": True,
                        "supportsMetadataExtraction": True,
                    }
                },
                "serviceType": "Database",
                "connectionType": "Athena",
                "secretsManagerProvider": "db",
            },
            "version": 0.1,
            "updatedAt": 1703173676044,
            "updatedBy": "admin",
            "workflowType": "TEST_CONNECTION",
            "fullyQualifiedName": "test-connection-Athena-EHnc3Ral",
        }
        self.assertIsInstance(
            parse_automation_workflow_gracefully(config_dict),
            AutomationWorkflow,
        )

        config_dict_ko = {
            "id": "850b194c-3d1b-4f6f-95df-83e3df5ccb24",
            "name": "test-connection-Athena-EHnc3Ral",
            "deleted": False,
            "request": {
                "connection": {
                    "config": {
                        "type": "Athena",
                        "scheme": "awsathena+rest",
                        "awsConfig": {
                            "awsRegion": "us-east-2",
                            "assumeRoleSessionName": "OpenMetadataSession",
                        },
                        "workgroup": "primary",
                        "s3StagingDir": "athena-postgres/output/",
                        "supportsProfiler": True,
                        "supportsQueryComment": True,
                        "supportsDBTExtraction": True,
                        "supportsUsageExtraction": True,
                        "supportsLineageExtraction": True,
                        "supportsMetadataExtraction": True,
                    }
                },
                "serviceType": "Database",
                "connectionType": "Athena",
                "secretsManagerProvider": "db",
            },
            "version": 0.1,
            "updatedAt": 1703173676044,
            "updatedBy": "admin",
            "workflowType": "TEST_CONNECTION",
            "fullyQualifiedName": "test-connection-Athena-EHnc3Ral",
        }

        with self.assertRaises(ValidationError) as err:
            parse_automation_workflow_gracefully(config_dict_ko)
        self.assertIn(
            "1 validation error for AthenaConnection\ns3StagingDir\n  Input should be a valid URL",
            str(err.exception),
        )

    def test_parsing_dbt_workflow_ok(self):
        """
        Test dbt workflow Config parsing OK
        """

        config_dict = {
            "source": {
                "type": "dbt",
                "serviceName": "dbt_prod",
                "sourceConfig": {
                    "config": {
                        "type": "DBT",
                        "dbtConfigSource": {
                            "dbtConfigType": "local",
                            "dbtCatalogFilePath": "/path/to/catalog.json",
                            "dbtManifestFilePath": "/path/to/manifest.json",
                            "dbtRunResultsFilePath": "/path/to/run_results.json",
                        },
                        "dbtUpdateDescriptions": True,
                        "includeTags": True,
                        "dbtClassificationName": "dbtTags",
                        "databaseFilterPattern": {"includes": ["test"]},
                        "schemaFilterPattern": {
                            "includes": ["test1"],
                            "excludes": [".*schema.*"],
                        },
                        "tableFilterPattern": {
                            "includes": ["test3"],
                            "excludes": [".*table_name.*"],
                        },
                    }
                },
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "loggerLevel": "DEBUG",
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {"jwtToken": "jwt_token"},
                },
            },
        }

        parsed = parse_workflow_config_gracefully(config_dict)
        dbt_config = parsed.source.sourceConfig.config
        self.assertEqual(dbt_config.dbtConfigSource.dbtManifestFilePath, "/path/to/manifest.json")
        self.assertEqual(dbt_config.dbtClassificationName, "dbtTags")
        self.assertEqual(dbt_config.schemaFilterPattern.excludes, [".*schema.*"])

    def test_parsing_dbt_workflow_ko(self):
        """
        Test dbt workflow Config parsing OK
        """

        config_dict_type_error_ko = {
            "source": {
                "type": "dbt",
                "serviceName": "dbt_prod",
                "sourceConfig": {
                    "config": {
                        "type": "DBT",
                        "dbtConfigSource": {
                            "dbtConfigType": "cloud",
                            "dbtCloudAuthToken": "token",
                            "dbtCloudAccountId": "ID",
                            "dbtCloudJobId": "JOB ID",
                        },
                        "dbtUpdateDescriptions": True,
                        "includeTags": True,
                        "dbtClassificationName": "dbtTags",
                        "databaseFilterPattern": {"includes": ["test"]},
                        "schemaFilterPattern": {
                            "includes": ["test1"],
                            "excludes": [".*schema.*"],
                        },
                        "tableFilterPattern": {
                            "includes": ["test3"],
                            "excludes": [".*table_name.*"],
                        },
                    }
                },
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "loggerLevel": "DEBUG",
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {"jwtToken": "jwt_token"},
                },
            },
        }
        with self.assertRaises(ParsingConfigurationError) as err:
            parse_workflow_config_gracefully(config_dict_type_error_ko)
        self.assertIn(
            "We encountered an error parsing the configuration of your DbtCloudConfig.\nYou might need to review your config based on the original cause of this failure:\n\t - Missing parameter 'dbtCloudUrl'",
            str(err.exception),
        )

    def test_parsing_dbt_pipeline_ko(self):
        """
        Test dbt workflow Config parsing OK
        """

        config_dict_dbt_pipeline_ko = {
            "source": {
                "type": "dbt",
                "serviceName": "dbt_prod",
                "sourceConfig": {
                    "config": {
                        "type": "DBT",
                        "dbtConfigSource": {
                            "dbtConfigType": "cloud",
                            "dbtCloudAuthToken": "token",
                            "dbtCloudAccountId": "ID",
                            "dbtCloudJobId": "JOB ID",
                            "dbtCloudUrl": "https://clouddbt.com",
                        },
                        "extraParameter": True,
                        "includeTags": True,
                        "dbtClassificationName": "dbtTags",
                        "databaseFilterPattern": {"includes": ["test"]},
                        "schemaFilterPattern": {
                            "includes": ["test1"],
                            "excludes": [".*schema.*"],
                        },
                        "tableFilterPattern": {
                            "includes": ["test3"],
                            "excludes": [".*table_name.*"],
                        },
                    }
                },
            },
            "sink": {"type": "metadata-rest", "config": {}},
            "workflowConfig": {
                "loggerLevel": "DEBUG",
                "openMetadataServerConfig": {
                    "hostPort": "http://localhost:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {"jwtToken": "jwt_token"},
                },
            },
        }
        with self.assertRaises(ParsingConfigurationError) as err:
            parse_workflow_config_gracefully(config_dict_dbt_pipeline_ko)
        self.assertIn(
            "We encountered an error parsing the configuration of your DbtPipeline.\nYou might need to review your config based on the original cause of this failure:\n\t - Extra parameter 'extraParameter'",
            str(err.exception),
        )


def test_auto_classification_rejects_spacy_model_when_language_is_any():
    """
    Test AutoClassification YAML/dict configs reject spacyModel with classificationLanguage='any'
    """
    from metadata.generated.schema.metadataIngestion.databaseServiceAutoClassificationPipeline import (
        DatabaseServiceAutoClassificationPipeline,
    )
    from metadata.generated.schema.metadataIngestion.messagingServiceAutoClassificationPipeline import (
        MessagingServiceAutoClassificationPipeline,
    )
    from metadata.generated.schema.metadataIngestion.storageServiceAutoClassificationPipeline import (
        StorageServiceAutoClassificationPipeline,
    )

    base_workflow = {
        "source": {
            "type": "mysql",
            "serviceName": "svc",
            "sourceConfig": {
                "config": {
                    "type": "AutoClassification",
                    "classificationLanguage": "any",
                }
            },
        },
        "sink": {"type": "metadata-rest", "config": {}},
        "workflowConfig": {
            "openMetadataServerConfig": {
                "hostPort": "http://localhost:8585/api",
                "authProvider": "openmetadata",
                "securityConfig": {"jwtToken": "jwt_token"},
            }
        },
    }

    expected_classes = {
        "mysql": DatabaseServiceAutoClassificationPipeline,
        "S3": StorageServiceAutoClassificationPipeline,
        "Kafka": MessagingServiceAutoClassificationPipeline,
    }
    for source_type, expected_cls in expected_classes.items():
        for bad_language in ("any", "ANY", " any "):
            for bad_model in ("en_core_web_trf", "", "   "):
                invalid_workflow = deepcopy(base_workflow)
                invalid_workflow["source"]["type"] = source_type
                invalid_workflow["source"]["sourceConfig"]["config"]["classificationLanguage"] = bad_language
                invalid_workflow["source"]["sourceConfig"]["config"]["spacyModel"] = bad_model
                with pytest.raises(ParsingConfigurationError) as err:
                    parse_workflow_config_gracefully(invalid_workflow)
                assert "spacyModel" in str(err.value)

        for valid_model in (None, ...):
            valid_workflow = deepcopy(base_workflow)
            valid_workflow["source"]["type"] = source_type
            if valid_model is None:
                valid_workflow["source"]["sourceConfig"]["config"]["spacyModel"] = None
            parsed = parse_workflow_config_gracefully(valid_workflow)
            assert isinstance(parsed.source.sourceConfig.config, expected_cls)

    base_pipeline = {
        "id": "08868b3e-cd02-4257-a545-9080856371a0",
        "name": "auto_classify_pipeline",
        "pipelineType": "autoClassification",
        "sourceConfig": {
            "config": {
                "type": "AutoClassification",
                "classificationLanguage": "any",
                "spacyModel": "en_core_web_trf",
            }
        },
        "airflowConfig": {},
    }
    for bad_model in ("en_core_web_trf", ""):
        invalid_pipeline = deepcopy(base_pipeline)
        invalid_pipeline["sourceConfig"]["config"]["spacyModel"] = bad_model
        with pytest.raises(ParsingConfigurationError) as err:
            parse_ingestion_pipeline_config_gracefully(invalid_pipeline)
        assert "spacyModel" in str(err.value)

    for valid_model in (None, ...):
        valid_pipeline = deepcopy(base_pipeline)
        if valid_model is None:
            valid_pipeline["sourceConfig"]["config"]["spacyModel"] = None
        else:
            del valid_pipeline["sourceConfig"]["config"]["spacyModel"]
        assert isinstance(
            parse_ingestion_pipeline_config_gracefully(valid_pipeline),
            IngestionPipeline,
        )


# Configs that fail the full model while every narrower check passes used to end in a bare
# "Uncaught error when parsing ..." with no cause; configs missing the section those checks
# read crashed with a KeyError or AttributeError. Both must now name the field that failed.

_WORKFLOW = {
    "source": {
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
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "token"},
        }
    },
}

_INGESTION_PIPELINE = {
    "id": "08868b3e-cd02-4257-a545-9080856371a0",
    "name": "mysql_metadata",
    "pipelineType": "metadata",
    "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    "airflowConfig": {"scheduleInterval": "0 * * * *"},
}

_AUTOMATION_WORKFLOW = {
    "id": "8b735b2c-194e-41a4-b383-96253f936293",
    "name": "test-connection-Mysql",
    "workflowType": "TEST_CONNECTION",
    "request": {
        "connection": {
            "config": {
                "type": "Mysql",
                "username": "openmetadata_user",
                "authType": {"password": "openmetadata_password"},
                "hostPort": "localhost:3306",
            }
        },
        "serviceType": "Database",
        "connectionType": "Mysql",
    },
}


def _mutated(base: dict, mutate) -> dict:
    config = deepcopy(base)
    mutate(config)
    return config


@pytest.mark.parametrize(
    ("mutate", "expected"),
    [
        (lambda c: c["sink"].update(typo=1), "Extra parameter in ('sink', 'typo')"),
        (
            lambda c: c.update(processor={"type": "orm-profiler", "config": {}, "typo": 1}),
            "Extra parameter in ('processor', 'typo')",
        ),
        (lambda c: c.update(sinkk={}), "Extra parameter 'sinkk'"),
    ],
    ids=["sink", "processor", "top_level_key"],
)
def test_workflow_error_outside_scoped_checks_names_the_field(mutate, expected):
    with pytest.raises(ParsingConfigurationError) as err:
        parse_workflow_config_gracefully(_mutated(_WORKFLOW, mutate))

    assert "configuration of your workflow" in str(err.value)
    assert expected in str(err.value)
    assert isinstance(err.value.__cause__, ValidationError)


@pytest.mark.parametrize(
    ("mutate", "expected"),
    [
        (lambda c: c.update(bogus=1), "Extra parameter 'bogus'"),
        (lambda c: c.pop("name"), "Missing parameter 'name'"),
        (lambda c: c.update(pipelineType="unknown"), "Invalid parameter value for 'pipelineType'"),
        (lambda c: c.pop("sourceConfig"), "Missing parameter 'sourceConfig'"),
        (lambda c: c["sourceConfig"].update(config="not-a-dict"), "('sourceConfig', 'config'"),
    ],
    ids=["extra_key", "missing_name", "invalid_pipeline_type", "missing_source_config", "source_config_not_a_dict"],
)
def test_ingestion_pipeline_error_outside_source_config_names_the_field(mutate, expected):
    with pytest.raises(ParsingConfigurationError) as err:
        parse_ingestion_pipeline_config_gracefully(_mutated(_INGESTION_PIPELINE, mutate))

    assert "configuration of your Ingestion Pipeline" in str(err.value)
    assert expected in str(err.value)
    assert isinstance(err.value.__cause__, ValidationError)


@pytest.mark.parametrize(
    ("mutate", "expected"),
    [
        (lambda c: c.pop("name"), "Missing parameter 'name'"),
        (lambda c: c.update(workflowType="unknown"), "Invalid parameter value for 'workflowType'"),
        (lambda c: c.pop("request"), "Missing parameter 'request'"),
        (lambda c: c["request"]["connection"].update(config="not-a-dict"), "'connection'"),
    ],
    ids=["missing_name", "invalid_workflow_type", "missing_request", "connection_config_not_a_dict"],
)
def test_automation_workflow_error_outside_connection_names_the_field(mutate, expected):
    with pytest.raises(ParsingConfigurationError) as err:
        parse_automation_workflow_gracefully(_mutated(_AUTOMATION_WORKFLOW, mutate))

    assert "configuration of your Automation Workflow" in str(err.value)
    assert expected in str(err.value)
    assert isinstance(err.value.__cause__, ValidationError)


def test_valid_configs_still_parse():
    assert parse_workflow_config_gracefully(deepcopy(_WORKFLOW)).source.serviceName == "local_mysql"
    assert parse_ingestion_pipeline_config_gracefully(deepcopy(_INGESTION_PIPELINE)).name.root == "mysql_metadata"
    assert parse_automation_workflow_gracefully(deepcopy(_AUTOMATION_WORKFLOW)).name.root == "test-connection-Mysql"


def test_scoped_errors_keep_their_shape():
    """The narrower checks still raise what they raised before the fall-through was fixed"""
    bad_source_config = _mutated(_INGESTION_PIPELINE, lambda c: c["sourceConfig"]["config"].update(bogus=1))
    with pytest.raises(ValidationError, match="DatabaseServiceMetadataPipeline"):
        parse_ingestion_pipeline_config_gracefully(bad_source_config)

    # A missing name fails the full model, so the untyped sourceConfig is checked on its own
    untyped_source_config = deepcopy(_INGESTION_PIPELINE)
    del untyped_source_config["name"]
    del untyped_source_config["sourceConfig"]["config"]["type"]
    with pytest.raises(InvalidWorkflowException, match="Missing type in the sourceConfig config"):
        parse_ingestion_pipeline_config_gracefully(untyped_source_config)

    bad_connection = _mutated(_AUTOMATION_WORKFLOW, lambda c: c["request"]["connection"]["config"].update(bogus=1))
    with pytest.raises(ValidationError, match="MysqlConnection"):
        parse_automation_workflow_gracefully(bad_connection)

    untyped_connection = deepcopy(_AUTOMATION_WORKFLOW)
    del untyped_connection["name"]
    del untyped_connection["request"]["connection"]["config"]["type"]
    with pytest.raises(InvalidWorkflowException, match="Missing type in the connection config"):
        parse_automation_workflow_gracefully(untyped_connection)


def test_automation_workflow_missing_inner_connection_names_the_field():
    """A connector with an inner connection used to crash with a KeyError when that connection was missing"""
    config = deepcopy(_AUTOMATION_WORKFLOW)
    del config["name"]
    config["request"]["connection"]["config"] = {"type": "Airflow", "hostPort": "https://localhost:8080"}
    config["request"]["connectionType"] = "Airflow"
    config["request"]["serviceType"] = "Pipeline"

    with pytest.raises(ValidationError, match="AirflowConnection") as err:
        parse_automation_workflow_gracefully(config)

    assert [(error["loc"], error["type"]) for error in err.value.errors()] == [(("connection",), "missing")]
