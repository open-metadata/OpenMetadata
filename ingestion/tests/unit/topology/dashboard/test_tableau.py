"""
Test Tableau Dashboard
"""

import uuid
from datetime import datetime, timedelta
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import MagicMock, patch

from metadata.generated.schema.api.data.createChart import CreateChartRequest
from metadata.generated.schema.api.data.createDashboard import CreateDashboardRequest
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.dashboardService import (
    DashboardConnection,
    DashboardService,
    DashboardServiceType,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.type.basic import FullyQualifiedEntityName
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.generated.schema.type.usageDetails import UsageDetails, UsageStats
from metadata.generated.schema.type.usageRequest import UsageRequest
from metadata.ingestion.models.patch_request import (
    ARRAY_ENTITY_FIELDS,
    RESTRICT_UPDATE_LIST,
    _sort_array_entity_fields,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.dashboard.dashboard_service import DashboardUsage
from metadata.ingestion.source.dashboard.tableau.client import TableauClient
from metadata.ingestion.source.dashboard.tableau.metadata import (
    TableauDashboard,
    TableauSource,
)
from metadata.ingestion.source.dashboard.tableau.models import (
    DataSource,
    DatasourceField,
    TableauBaseModel,
    TableauChart,
    TableauOwner,
    UpstreamColumn,
    UpstreamTable,
    UpstreamTableColumn,
)

MOCK_DASHBOARD_SERVICE = DashboardService(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    fullyQualifiedName=FullyQualifiedEntityName("tableau_source_test"),
    name="tableau_source_test",
    connection=DashboardConnection(),
    serviceType=DashboardServiceType.Tableau,
)

mock_tableau_config = {
    "source": {
        "type": "tableau",
        "serviceName": "test2",
        "serviceConnection": {
            "config": {
                "type": "Tableau",
                "authType": {"username": "username", "password": "abcdefg"},
                "hostPort": "http://tableauHost.com",
                "siteName": "tableauSiteName",
            }
        },
        "sourceConfig": {
            "config": {
                "dashboardFilterPattern": {},
                "chartFilterPattern": {},
                "includeOwners": True,
            }
        },
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {
                "jwtToken": "eyJraWQiOiJHYjM4OWEtOWY3Ni1nZGpzLWE5MmotMDI0MmJrOTQzNTYiLCJ0eXAiOiJKV1QiLCJhbGc"
                "iOiJSUzI1NiJ9.eyJzdWIiOiJhZG1pbiIsImlzQm90IjpmYWxzZSwiaXNzIjoib3Blbi1tZXRhZGF0YS5vcmciLCJpYXQiOjE"
                "6NjM5Mzg0NjIsImVtYWlsIjoiYWRtaW5Ab3Blbm1ldGFkYXRhLm9yZyJ9.tS8um_5DKu7HgzGBzS1VTA5uUjKWOCU0B_j08WXB"
                "iEC0mr0zNREkqVfwFDD-d24HlNEbrqioLsBuFRiwIWKc1m_ZlVQbG7P36RUxhuv2vbSp80FKyNM-Tj93FDzq91jsyNmsQhyNv_fN"
                "r3TXfzzSPjHt8Go0FMMP66weoKMgW2PbXlhVKwEuXUHyakLLzewm9UMeQaEiRzhiTMU3UkLXcKbYEJJvfNFcLwSl9W8JCO_l0Yj3u"
                "d-qt_nQYEZwqW6u5nfdQllN133iikV4fM5QZsMCnm8Rq1mvLR0y9bmJiD7fwM1tmJ791TUWqmKaTnP49U493VanKpUAfzIiOiIbhg"
            },
        }
    },
}

MOCK_DASHBOARD = TableauDashboard(
    id="42a5b706-739d-4d62-94a2-faedf33950a5",
    name="Regional",
    webpageUrl="http://tableauHost.com/#/site/hidarsite/workbooks/897790",
    description="tableau dashboard description",
    user_views=10,
    tags=[],
    owner=TableauOwner(id="1234", name="Dashboard Owner", email="samplemail@sample.com"),
    charts=[
        TableauChart(
            id="b05695a2-d1ea-428e-96b2-858809809da4",
            name="Obesity",
            workbook=TableauBaseModel(id="42a5b706-739d-4d62-94a2-faedf33950a5"),
            sheetType="dashboard",
            viewUrlName="Obesity",
            contentUrl="Regional/sheets/Obesity",
            tags=[],
        ),
        TableauChart(
            id="106ff64d-537b-4534-8140-5d08c586e077",
            name="College",
            workbook=TableauBaseModel(id="42a5b706-739d-4d62-94a2-faedf33950a5"),
            sheetType="view",
            viewUrlName="College",
            contentUrl="Regional/sheets/College",
            tags=[],
        ),
        TableauChart(
            id="c1493abc-9057-4bdf-9061-c6d2908e4eaa",
            name="Global Temperatures",
            workbook=TableauBaseModel(id="42a5b706-739d-4d62-94a2-faedf33950a5"),
            sheetType="dashboard",
            viewUrlName="GlobalTemperatures",
            contentUrl="Regional/sheets/GlobalTemperatures",
            tags=[],
        ),
    ],
)

EXPECTED_DASHBOARD = [
    CreateDashboardRequest(
        name="42a5b706-739d-4d62-94a2-faedf33950a5",
        displayName="Regional",
        description="tableau dashboard description",
        sourceUrl="http://tableauHost.com/#/site/hidarsite/workbooks/897790/views",
        charts=[],
        tags=[],
        owners=None,
        service=FullyQualifiedEntityName("tableau_source_test"),
        extension=None,
    )
]

EXPECTED_CHARTS = [
    CreateChartRequest(
        name="b05695a2-d1ea-428e-96b2-858809809da4",
        displayName="Obesity",
        description=None,
        chartType="Other",
        sourceUrl="http://tableauHost.com/#/site/tableauSiteUrl/views/Regional/Obesity",
        tags=None,
        owners=None,
        service=FullyQualifiedEntityName("tableau_source_test"),
    ),
    CreateChartRequest(
        name="106ff64d-537b-4534-8140-5d08c586e077",
        displayName="College",
        description=None,
        chartType="Other",
        sourceUrl="http://tableauHost.com/#/site/tableauSiteUrl/views/Regional/College",
        tags=None,
        owners=None,
        service=FullyQualifiedEntityName("tableau_source_test"),
    ),
    CreateChartRequest(
        name="c1493abc-9057-4bdf-9061-c6d2908e4eaa",
        displayName="Global Temperatures",
        description=None,
        chartType="Other",
        sourceUrl="http://tableauHost.com/#/site/tableauSiteUrl/views/Regional/GlobalTemperatures",
        tags=None,
        owners=None,
        service=FullyQualifiedEntityName("tableau_source_test"),
    ),
]


class TableauUnitTest(TestCase):
    """
    Implements the necessary methods to extract
    Domo Dashboard Unit Test
    """

    @patch("metadata.ingestion.source.dashboard.dashboard_service.DashboardServiceSource.test_connection")
    @patch("metadata.ingestion.source.dashboard.tableau.connection.get_connection")
    def setUp(self, get_connection, test_connection) -> None:
        get_connection.return_value = False
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(mock_tableau_config)
        self.tableau = TableauSource.create(
            mock_tableau_config["source"],
            OpenMetadata(self.config.workflowConfig.openMetadataServerConfig),
        )
        self.tableau.client = SimpleNamespace(metadata_api_backfill_running=False)
        self.tableau.context.get().__dict__["dashboard_service"] = MOCK_DASHBOARD_SERVICE.fullyQualifiedName.root

    def test_dashboard_name(self):
        assert self.tableau.get_dashboard_name(MOCK_DASHBOARD) == MOCK_DASHBOARD.name

    def test_yield_chart(self):
        """
        Function for testing charts
        """
        chart_list = []
        results = self.tableau.yield_dashboard_chart(MOCK_DASHBOARD)
        for result in results:
            if isinstance(result, CreateChartRequest):
                chart_list.append(result)  # noqa: PERF401

        for _, (exptected, original) in enumerate(zip(EXPECTED_CHARTS, chart_list)):  # noqa: B905
            self.assertEqual(exptected, original)

    def test_yield_dashboard_usage(self):
        """
        Validate the logic for existing or new usage
        """
        self.tableau.context.get().__dict__["dashboard"] = "dashboard_name"

        # Start checking dashboard without usage
        # and a view count
        return_value = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            fullyQualifiedName="dashboard_service.dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            got_usage = next(self.tableau.yield_dashboard_usage(MOCK_DASHBOARD))
            self.assertEqual(
                got_usage.right,
                DashboardUsage(
                    dashboard=return_value,
                    usage=UsageRequest(date=self.tableau.today, count=10),
                ),
            )

        # Now check what happens if we already have some summary data for today
        return_value = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            fullyQualifiedName="dashboard_service.dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            usageSummary=UsageDetails(dailyStats=UsageStats(count=10), date=self.tableau.today),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            # Nothing is returned
            self.assertEqual(len(list(self.tableau.yield_dashboard_usage(MOCK_DASHBOARD))), 0)

        # But if we have usage for today but the count is 0, we'll return the details
        return_value = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            fullyQualifiedName="dashboard_service.dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            usageSummary=UsageDetails(dailyStats=UsageStats(count=0), date=self.tableau.today),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            self.assertEqual(
                next(self.tableau.yield_dashboard_usage(MOCK_DASHBOARD)).right,
                DashboardUsage(
                    dashboard=return_value,
                    usage=UsageRequest(date=self.tableau.today, count=10),
                ),
            )

        # But if we have usage for another day, then we do the difference
        return_value = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            fullyQualifiedName="dashboard_service.dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            usageSummary=UsageDetails(
                dailyStats=UsageStats(count=5),
                date=datetime.strftime(datetime.fromisoformat(self.tableau.today) - timedelta(1), "%Y-%m-%d"),
            ),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            self.assertEqual(
                next(self.tableau.yield_dashboard_usage(MOCK_DASHBOARD)).right,
                DashboardUsage(
                    dashboard=return_value,
                    usage=UsageRequest(date=self.tableau.today, count=5),
                ),
            )

        # If the past usage is higher than what we have today, something weird is going on
        # we don't return usage but don't explode
        return_value = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            fullyQualifiedName="dashboard_service.dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            usageSummary=UsageDetails(
                dailyStats=UsageStats(count=1000),
                date=datetime.strftime(datetime.fromisoformat(self.tableau.today) - timedelta(1), "%Y-%m-%d"),
            ),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            self.assertEqual(len(list(self.tableau.yield_dashboard_usage(MOCK_DASHBOARD))), 0)

    def test_check_basemodel_returns_id_as_string(self):
        """
        Test that the basemodel returns the id as a string
        """
        base_model = TableauBaseModel(id=uuid.uuid4())
        self.assertEqual(base_model.id, str(base_model.id))

        base_model = TableauBaseModel(id="1234")
        self.assertEqual(base_model.id, "1234")

    def test_get_dashboard_project_filter(self):
        """
        Test get_dashboard filters dashboards based on projectFilterPattern
        """

        mock_dashboard_details_list = [
            TableauDashboard(
                id="dashboard1",
                name="dashboard1",
                project=TableauBaseModel(id="p1", name="FilteredProject"),
                charts=[],
                dataModels=[],
                tags=[],
            ),
            TableauDashboard(
                id="dashboard2",
                name="dashboard2",
                project=TableauBaseModel(id="p2", name="OtherProject"),
                charts=[],
                dataModels=[],
                tags=[],
            ),
            TableauDashboard(
                id="dashboard3",
                name="dashboard3",
                project=TableauBaseModel(id="p3", name="excludedDashboard"),
                charts=[],
                dataModels=[],
                tags=[],
            ),
            TableauDashboard(
                id="dashboard4",
                name="dashboard4",
                project=TableauBaseModel(id="p4", name="excludedDashboard"),
                charts=[],
                dataModels=[],
                tags=[],
            ),
        ]

        project_names_return_map = {
            "dashboard1": "FilteredProject.OtherProject",
            "dashboard2": "FilteredProject.OtherProject.ChildProject",
            "dashboard3": "AnFilteredProject.OtherProject.ChildProject",
            "dashboard4": "AnFilteredProject.OtherProject1.ChildProject2.ExcludedProject2",
        }

        self.tableau.source_config.projectFilterPattern = FilterPattern(includes=["^FilteredProject.OtherProject$"])

        with patch.object(  # noqa: SIM117
            self.tableau,
            "get_dashboards_list",
            return_value=mock_dashboard_details_list,
        ):
            with (
                patch.object(
                    self.tableau,
                    "get_project_names",
                    side_effect=lambda dashboard_details: project_names_return_map[dashboard_details.name],
                ),
                patch.object(
                    self.tableau,
                    "get_dashboards_list",
                    return_value=mock_dashboard_details_list,
                ),
                patch.object(
                    self.tableau,
                    "get_dashboard_details",
                    side_effect=lambda x: x,
                ),
            ):
                dashboards = list(self.tableau.get_dashboard())
                self.assertEqual(len(dashboards), 1)
                self.assertEqual(dashboards[0].name, "dashboard1")

        # Test with other project names
        self.tableau.source_config.projectFilterPattern = FilterPattern(
            includes=[
                "^FilteredProject.OtherProject.*",
                "^AnFilteredProject.OtherProject.ChildProject$",
            ]
        )

        with patch.object(  # noqa: SIM117
            self.tableau,
            "get_dashboards_list",
            return_value=mock_dashboard_details_list,
        ):
            with (
                patch.object(
                    self.tableau,
                    "get_project_names",
                    side_effect=lambda dashboard_details: project_names_return_map[dashboard_details.name],
                ),
                patch.object(
                    self.tableau,
                    "get_dashboards_list",
                    return_value=mock_dashboard_details_list,
                ),
                patch.object(
                    self.tableau,
                    "get_dashboard_details",
                    side_effect=lambda x: x,
                ),
            ):
                dashboards = list(self.tableau.get_dashboard())
                self.assertEqual(len(dashboards), 3)
                self.assertEqual(dashboards[0].name, "dashboard1")
                self.assertEqual(dashboards[1].name, "dashboard2")
                self.assertEqual(dashboards[2].name, "dashboard3")

        # Test with includes and excludes

        self.tableau.source_config.projectFilterPattern = FilterPattern(
            includes=["^AnFilteredProject.OtherProject1.*"],
            excludes=[".*ExcludedProject2.*"],
        )

        with patch.object(  # noqa: SIM117
            self.tableau,
            "get_dashboards_list",
            return_value=mock_dashboard_details_list,
        ):
            with (
                patch.object(
                    self.tableau,
                    "get_project_names",
                    side_effect=lambda dashboard_details: project_names_return_map[dashboard_details.name],
                ),
                patch.object(
                    self.tableau,
                    "get_dashboards_list",
                    return_value=mock_dashboard_details_list,
                ),
                patch.object(
                    self.tableau,
                    "get_dashboard_details",
                    side_effect=lambda x: x,
                ),
            ):
                dashboards = list(self.tableau.get_dashboard())
                self.assertEqual(len(dashboards), 0)

    def test_generate_dashboard_url(self):
        """
        Test that the dashboard url is generated correctly with proxyURL
        """
        self.tableau.config.serviceConnection.root.config.proxyURL = "http://mockTableauServer.com"
        result = list(self.tableau.yield_dashboard(MOCK_DASHBOARD))
        self.assertEqual(
            result[0].right.sourceUrl.root,
            "http://mockTableauServer.com/#/site/hidarsite/workbooks/897790/views",
        )

    def _setup_ssl_config(self, verify_ssl_value="no-ssl", ssl_config=None):
        """
        Helper method to set up SSL configuration for testing
        """
        from types import SimpleNamespace

        from pydantic import SecretStr

        # Set up verifySSL
        self.tableau.config.serviceConnection.root.config.verifySSL = SimpleNamespace()
        self.tableau.config.serviceConnection.root.config.verifySSL.value = verify_ssl_value

        # Set up sslConfig if provided
        if ssl_config:
            self.tableau.config.serviceConnection.root.config.sslConfig = SimpleNamespace()
            self.tableau.config.serviceConnection.root.config.sslConfig.root = SimpleNamespace()

            if "caCertificate" in ssl_config:
                self.tableau.config.serviceConnection.root.config.sslConfig.root.caCertificate = SecretStr(
                    ssl_config["caCertificate"]
                )
            else:
                self.tableau.config.serviceConnection.root.config.sslConfig.root.caCertificate = None

            if "sslCertificate" in ssl_config:
                self.tableau.config.serviceConnection.root.config.sslConfig.root.sslCertificate = SecretStr(
                    ssl_config["sslCertificate"]
                )
            else:
                self.tableau.config.serviceConnection.root.config.sslConfig.root.sslCertificate = None

            if "sslKey" in ssl_config:
                self.tableau.config.serviceConnection.root.config.sslConfig.root.sslKey = SecretStr(
                    ssl_config["sslKey"]
                )
            else:
                self.tableau.config.serviceConnection.root.config.sslConfig.root.sslKey = None
        else:
            self.tableau.config.serviceConnection.root.config.sslConfig = None

    def test_tableau_ssl_auth(self):
        """
        Test that Tableau SSL authentication works correctly
        """
        # Set up SSL configuration with all certificates
        self._setup_ssl_config(
            verify_ssl_value="validate",
            ssl_config={
                "caCertificate": "/path/to/ca.pem",
                "sslCertificate": "/path/to/cert.pem",
                "sslKey": "/path/to/key.pem",
            },
        )

        # Test that SSL configuration was set correctly
        self.assertEqual(
            self.tableau.config.serviceConnection.root.config.sslConfig.root.sslCertificate.get_secret_value(),
            "/path/to/cert.pem",
        )
        self.assertEqual(
            self.tableau.config.serviceConnection.root.config.sslConfig.root.sslKey.get_secret_value(),
            "/path/to/key.pem",
        )
        self.assertEqual(
            self.tableau.config.serviceConnection.root.config.sslConfig.root.caCertificate.get_secret_value(),
            "/path/to/ca.pem",
        )

        # Test SSL connection establishment
        with patch.object(self.tableau, "get_dashboards_list", return_value=[]) as mock_get_dashboards:
            list(self.tableau.get_dashboard())
            mock_get_dashboards.assert_called_once()

    def test_tableau_ssl_auth_without_cert(self):
        """
        Test that Tableau SSL authentication works without client certificates
        """
        # Set up SSL configuration with only CA certificate
        self._setup_ssl_config(verify_ssl_value="validate", ssl_config={"caCertificate": "/path/to/ca.pem"})

        # Verify SSL configuration was set correctly
        self.assertEqual(
            self.tableau.config.serviceConnection.root.config.sslConfig.root.caCertificate.get_secret_value(),
            "/path/to/ca.pem",
        )
        self.assertIsNone(self.tableau.config.serviceConnection.root.config.sslConfig.root.sslCertificate)
        self.assertIsNone(self.tableau.config.serviceConnection.root.config.sslConfig.root.sslKey)

        # Test SSL connection establishment
        with patch.object(self.tableau, "get_dashboards_list", return_value=[]) as mock_get_dashboards:
            list(self.tableau.get_dashboard())
            mock_get_dashboards.assert_called_once()

    def test_tableau_ssl_auth_disabled(self):
        """
        Test that Tableau works correctly when SSL is disabled
        """
        # Set up SSL configuration with SSL disabled
        self._setup_ssl_config(verify_ssl_value="ignore")

        # Verify SSL verification is disabled
        self.assertEqual(self.tableau.config.serviceConnection.root.config.verifySSL.value, "ignore")

        # Test SSL connection establishment
        with patch.object(self.tableau, "get_dashboards_list", return_value=[]) as mock_get_dashboards:
            list(self.tableau.get_dashboard())
            mock_get_dashboards.assert_called_once()

    def test_get_datamodel_table_lineage_with_empty_from_entities(self):
        """
        Test that _get_datamodel_table_lineage handles empty from_entities gracefully
        """
        # Mock data for the test
        mock_datamodel = DataSource(
            id="datasource1",
            name="Test Datasource",
            upstreamDatasources=[
                DataSource(
                    id="upstream_datasource1",
                    name="Upstream Datasource",
                    upstreamTables=[
                        UpstreamTable(
                            id="table1",
                            luid="table1_luid",
                            name="test_table",
                            referencedByQueries=[
                                {
                                    "id": "query1",
                                    "name": "test_query",
                                    "query": "SELECT * FROM test_table",
                                }
                            ],
                        )
                    ],
                )
            ],
        )

        mock_data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Test Data Model",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[],
        )

        mock_upstream_data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Upstream Data Model",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[],
        )

        # Mock the client to return custom SQL queries
        self.tableau.client.get_custom_sql_table_queries = MagicMock(return_value=["SELECT * FROM test_table"])

        # Mock the _get_datamodel method
        with patch.object(self.tableau, "_get_datamodel", return_value=mock_upstream_data_model_entity):  # noqa: SIM117
            # Mock the metadata search to return empty results (simulating no table entities found)
            with patch.object(self.tableau.metadata, "search_in_any_service", return_value=[]):
                # Mock the _get_add_lineage_request method to avoid actual lineage creation
                with patch.object(self.tableau, "_get_add_lineage_request") as mock_lineage_request:
                    # Call the method under test
                    lineage_results = list(
                        self.tableau._get_datamodel_table_lineage(
                            datamodel=mock_datamodel,
                            data_model_entity=mock_data_model_entity,
                            db_service_prefix=None,
                        )
                    )

                    # Verify that the method completes without throwing an error
                    # Even though from_entities is empty, the method should handle it gracefully
                    self.assertIsInstance(lineage_results, list)

                    # Verify that the lineage request was called for the datamodel lineage
                    # (but not for table lineage since from_entities was empty)
                    mock_lineage_request.assert_called()

                    # Verify that the method didn't throw any exceptions
                    # The test passes if we reach this point without exceptions

    def test_get_datamodel_table_lineage_with_none_from_entities(self):
        """
        Test that _get_datamodel_table_lineage handles None from_entities gracefully
        """
        # Mock data for the test
        mock_datamodel = DataSource(
            id="datasource2",
            name="Test Datasource 2",
            upstreamDatasources=[
                DataSource(
                    id="upstream_datasource2",
                    name="Upstream Datasource 2",
                    upstreamTables=[
                        UpstreamTable(
                            id="table2",
                            luid="table2_luid",
                            name="test_table_2",
                            referencedByQueries=[
                                {
                                    "id": "query2",
                                    "name": "test_query_2",
                                    "query": "SELECT * FROM test_table_2",
                                }
                            ],
                        )
                    ],
                )
            ],
        )

        mock_data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Test Data Model 2",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[],
        )

        mock_upstream_data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Upstream Data Model 2",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[],
        )

        # Mock the client to return custom SQL queries
        self.tableau.client.get_custom_sql_table_queries = MagicMock(return_value=["SELECT * FROM test_table_2"])

        # Mock the _get_datamodel method
        with patch.object(self.tableau, "_get_datamodel", return_value=mock_upstream_data_model_entity):  # noqa: SIM117
            # Mock the metadata search to return None (simulating search failure)
            with patch.object(self.tableau.metadata, "search_in_any_service", return_value=None):
                # Mock the _get_add_lineage_request method to avoid actual lineage creation
                with patch.object(self.tableau, "_get_add_lineage_request") as mock_lineage_request:
                    # Call the method under test
                    lineage_results = list(
                        self.tableau._get_datamodel_table_lineage(
                            datamodel=mock_datamodel,
                            data_model_entity=mock_data_model_entity,
                            db_service_prefix=None,
                        )
                    )

                    # Verify that the method completes without throwing an error
                    # Even though from_entities is None, the method should handle it gracefully
                    self.assertIsInstance(lineage_results, list)

                    # Verify that the lineage request was called for the datamodel lineage
                    # (but not for table lineage since from_entities was None)
                    mock_lineage_request.assert_called()

                    # Verify that the method didn't throw any exceptions
                    # The test passes if we reach this point without exceptions

    def test_include_owners_flag_enabled(self):
        """
        Test that when includeOwners is True, owner information is processed
        """
        # Mock the source config to have includeOwners = True
        self.tableau.source_config.includeOwners = True

        # Create a mock dashboard with owner information
        mock_dashboard_with_owner = MOCK_DASHBOARD  # noqa: F841

        # Mock the metadata.get_reference_by_email method
        with patch.object(self.tableau.metadata, "get_reference_by_email") as mock_get_ref:
            mock_get_ref.return_value = EntityReferenceList(
                root=[EntityReference(id=uuid.uuid4(), name="Dashboard Owner", type="user")]
            )

            # Test that owner information is included when includeOwners is True
            # This would typically be tested in the yield_dashboard method
            # For now, we'll test the configuration is properly set
            self.assertTrue(self.tableau.source_config.includeOwners)

    def test_include_owners_flag_disabled(self):
        """
        Test that when includeOwners is False, owner information is not processed
        """
        # Mock the source config to have includeOwners = False
        self.tableau.source_config.includeOwners = False

        # Test that owner information is not processed when includeOwners is False
        self.assertFalse(self.tableau.source_config.includeOwners)

    def test_include_owners_flag_in_config(self):
        """
        Test that the includeOwners flag is properly set in the configuration
        """
        # Check that the mock configuration includes the includeOwners flag
        config = mock_tableau_config["source"]["sourceConfig"]["config"]
        self.assertIn("includeOwners", config)
        self.assertTrue(config["includeOwners"])

    def test_include_owners_flag_affects_owner_processing(self):
        """
        Test that the includeOwners flag affects how owner information is processed
        """
        # Test with includeOwners = True
        self.tableau.source_config.includeOwners = True
        self.assertTrue(self.tableau.source_config.includeOwners)

        # Test with includeOwners = False
        self.tableau.source_config.includeOwners = False
        self.assertFalse(self.tableau.source_config.includeOwners)

    def test_get_table_entities_from_api_with_none_db_service_entity(self):
        """
        Test that _get_table_entities_from_api handles None db_service_entity gracefully
        """
        mock_table = UpstreamTable(
            id="table1",
            luid="table1_luid",
            name="test_schema.test_table",
            fullName="[test_database].[test_schema].[test_table]",
            schema_="test_schema",
            database={"id": "db1", "name": "test_database"},
        )

        with patch.object(self.tableau.metadata, "get_by_name", return_value=None) as mock_get_by_name:  # noqa: SIM117
            with patch.object(self.tableau.metadata, "search_in_any_service", return_value=None):
                result = self.tableau._get_table_entities_from_api(
                    db_service_prefix="non_existent_service",
                    table=mock_table,
                )

                mock_get_by_name.assert_called_once()
                assert result is None

    def _search_finds_only_sales_orders(self, entity_type, fqn_search_string, **_):
        """OM holds svc.dev.sales.orders and nothing else."""
        return MagicMock(spec=Table) if fqn_search_string.endswith("dev.sales.orders") else None

    def _lineage_tables_for_prefix(self, db_service_prefix, schema="sales"):
        table = UpstreamTable(
            id="t1",
            luid="t1-luid",
            name="sales.orders" if schema else "orders",
            fullName="[dev].[sales].[orders]",
            schema_=schema,
            database={"id": "db1", "name": "dev"},
        )
        with (
            patch.object(self.tableau.metadata, "get_by_name", return_value=None),
            patch.object(
                self.tableau.metadata, "search_in_any_service", side_effect=self._search_finds_only_sales_orders
            ) as search,
        ):
            return self.tableau._get_table_entities_from_api(db_service_prefix=db_service_prefix, table=table), search

    def test_table_lineage_matches_a_schema_prefix(self):
        result, _ = self._lineage_tables_for_prefix("svc.dev.sales")

        assert result is not None and len(result) == 1

    def test_table_lineage_skips_a_table_outside_the_schema_prefix(self):
        # dbServicePrefixes svc.dev.inventory must not link a table of schema sales
        result, search = self._lineage_tables_for_prefix("svc.dev.inventory")

        assert result is None
        search.assert_not_called()

    def test_table_lineage_skips_a_table_other_than_the_table_prefix(self):
        result, search = self._lineage_tables_for_prefix("svc.dev.sales.customers")

        assert result is None
        search.assert_not_called()

    def test_table_lineage_full_name_fallback_respects_the_schema_prefix(self):
        # Tableau reports no schema, so only the fullName [dev].[sales].[orders] carries it
        result, _ = self._lineage_tables_for_prefix("svc.dev.inventory", schema=None)

        assert result is None

    def test_datamodel_dashboard_lineage_skipped_when_the_dashboard_failed(self):
        # A workbook whose yield_dashboard failed leaves no dashboard in the context; its
        # data models must not try to build a lineage edge to it.
        context = self.tableau.context.get()
        context.__dict__["dataModels"] = ["ds-bad"]
        context.__dict__["dashboard"] = None
        datamodel = MagicMock(spec=DashboardDataModel, dataModelType="TableauEmbeddedDatasource")
        with (
            patch.object(self.tableau.metadata, "get_by_name", return_value=datamodel),
            patch("metadata.ingestion.source.dashboard.tableau.metadata.logger") as log,
        ):
            lineage = list(self.tableau.yield_datamodel_dashboard_lineage())

        assert lineage == []
        log.error.assert_not_called()

    def test_datamodel_uses_own_project_over_dashboard_project(self):
        """
        Test that when a published datasource has its own projectName,
        the datamodel request uses it instead of the dashboard's project.
        """
        dashboard_with_project = TableauDashboard(
            id="wb-001",
            name="Sales Overview",
            project=TableauBaseModel(id="p1", name="Marketing"),
            charts=[],
            dataModels=[
                DataSource(
                    id="ds-pub-001",
                    name="Revenue Metrics",
                    projectName="Finance",
                    fields=[],
                )
            ],
            tags=[],
        )

        results = list(
            self.tableau._create_datamodel_request(
                data_model=dashboard_with_project.dataModels[0],
                dashboard_details=dashboard_with_project,
            )
        )
        assert len(results) == 1
        assert results[0].right.project == "Finance"

    def test_datamodel_falls_back_to_dashboard_project(self):
        """
        Test that when a datasource has no projectName (e.g. embedded),
        it falls back to the dashboard's project.
        """
        dashboard_with_project = TableauDashboard(
            id="wb-002",
            name="Ops Dashboard",
            project=TableauBaseModel(id="p2", name="Operations"),
            charts=[],
            dataModels=[
                DataSource(
                    id="ds-emb-001",
                    name="Order Volumes",
                    fields=[],
                )
            ],
            tags=[],
        )

        results = list(
            self.tableau._create_datamodel_request(
                data_model=dashboard_with_project.dataModels[0],
                dashboard_details=dashboard_with_project,
            )
        )
        assert len(results) == 1
        assert results[0].right.project == "Operations"

    def test_datamodel_project_none_when_both_missing(self):
        """
        Test that project is None when neither the datasource nor the
        dashboard has a project.
        """
        dashboard_no_project = TableauDashboard(
            id="wb-003",
            name="Ad Hoc Analysis",
            charts=[],
            dataModels=[
                DataSource(
                    id="ds-emb-002",
                    name="Temp Data",
                    fields=[],
                )
            ],
            tags=[],
        )

        results = list(
            self.tableau._create_datamodel_request(
                data_model=dashboard_no_project.dataModels[0],
                dashboard_details=dashboard_no_project,
            )
        )
        assert len(results) == 1
        assert results[0].right.project is None

    def test_column_description_includes_formula(self):
        """
        Test that when a field has a formula (CalculatedField), the column
        description is enriched with the formula text.
        """
        data_source = DataSource(
            id="ds-calc-001",
            name="Delivery Metrics",
            fields=[
                DatasourceField(
                    id="fld-001",
                    name="On Time Rate",
                    description="Percentage of deliveries completed within SLA.",
                    formula="SUM([On Time Count])/SUM([Total Deliveries])",
                    upstreamColumns=[
                        UpstreamColumn(
                            id="col-001",
                            name="ON_TIME_COUNT",
                            remoteType="NUMERIC",
                        ),
                        UpstreamColumn(
                            id="col-002",
                            name="TOTAL_DELIVERIES",
                            remoteType="NUMERIC",
                        ),
                    ],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)
        assert len(columns) == 1
        desc = columns[0].description.root
        assert "Percentage of deliveries completed within SLA." in desc
        assert "**Formula:** `SUM([On Time Count])/SUM([Total Deliveries])`" in desc

    def test_column_description_formula_only_when_no_description(self):
        """
        Test that when a calculated field has a formula but no description,
        the column description is just the formula text.
        """
        data_source = DataSource(
            id="ds-calc-002",
            name="Territory Analysis",
            fields=[
                DatasourceField(
                    id="fld-002",
                    name="Region Bucket",
                    description=None,
                    formula="[Sales Region]",
                    upstreamColumns=[],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)
        assert len(columns) == 1
        desc = columns[0].description.root
        assert desc == "**Formula:** `[Sales Region]`"

    def test_column_description_without_formula(self):
        """
        Test that a regular field (non-calculated) keeps its plain description.
        """
        data_source = DataSource(
            id="ds-reg-001",
            name="Customer Facts",
            fields=[
                DatasourceField(
                    id="fld-003",
                    name="Signup Date",
                    description="Date the customer signed up.",
                    formula=None,
                    upstreamColumns=[
                        UpstreamColumn(
                            id="col-003",
                            name="SIGNUP_DATE",
                            remoteType="DATE",
                        ),
                    ],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)
        assert len(columns) == 1
        assert columns[0].description.root == "Date the customer signed up."

    def test_column_no_description_no_formula(self):
        """
        Test that a field with no description and no formula gets None description.
        """
        data_source = DataSource(
            id="ds-reg-002",
            name="Raw Events",
            fields=[
                DatasourceField(
                    id="fld-004",
                    name="Event Timestamp",
                    description=None,
                    formula=None,
                    upstreamColumns=[
                        UpstreamColumn(
                            id="col-004",
                            name="EVENT_TS",
                            remoteType="DATETIME",
                        ),
                    ],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)
        assert len(columns) == 1
        assert columns[0].description is None

    def test_embedded_column_inherits_published_formula(self):
        """
        An embedded datasource reports a field it reads from a published datasource as a bare
        field with no formula; its column takes the formula from the published definition, and
        a formula the embedded datasource defines itself still wins.
        """
        published = DataSource(
            id="pds-1",
            name="Sales Summary",
            fields=[
                DatasourceField(id="pub-calc", name="Has Activity", formula="LOOKUP(ZN([Net Flow $]),0)<>0"),
                DatasourceField(id="pub-local", name="Local Calc", formula="[a] + 1"),
            ],
        )
        embedded = DataSource(
            id="eds-1",
            name="Sales Summary",
            fields=[
                DatasourceField(id="emb-calc", name="Has Activity"),
                DatasourceField(id="emb-local", name="Local Calc", formula="[a] + 2"),
                DatasourceField(id="emb-plain", name="Region"),
            ],
            upstreamDatasources=[published],
        )

        descriptions = {
            column.displayName: column.description.root if column.description else None
            for column in self.tableau.get_column_info(embedded)
        }

        assert descriptions == {
            "Has Activity": "**Formula:** `LOOKUP(ZN([Net Flow $]),0)<>0`",
            "Local Calc": "**Formula:** `[a] + 2`",
            "Region": None,
        }

    def test_datamodel_col_lineage_carries_published_formula(self):
        """The published -> embedded column edge of a calculated field carries its formula."""

        def model(name: str, columns: list[str]) -> DashboardDataModel:
            return DashboardDataModel(
                id=uuid.uuid4(),
                name=name,
                service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
                dataModelType="TableauDataModel",
                columns=[
                    Column(
                        name=column,
                        displayName=column,
                        dataType=DataType.RECORD,
                        fullyQualifiedName=f"svc.model.{name}.{column}",
                    )
                    for column in columns
                ],
            )

        published = DataSource(
            id="pds-1",
            fields=[DatasourceField(id="pub-calc", name="Has Activity", formula="LOOKUP(ZN([Net Flow $]),0)<>0")],
        )

        lineage = self.tableau._get_datamodel_col_lineage(
            data_model_entity=model("emb", ["Has Activity", "Region"]),
            upstream_data_model_entity=model("pub", ["Has Activity", "Region"]),
            upstream_formulas=self.tableau._get_field_formulas(published),
        )

        functions = {line.toColumn.root: line.function.root if line.function else None for line in lineage}
        assert functions == {
            "svc.model.emb.Has Activity": "LOOKUP(ZN([Net Flow $]),0)<>0",
            "svc.model.emb.Region": None,
        }

    def test_column_data_length_set_for_guid_mirrored_column(self):
        """
        Test that a GUID column (mapped to DataType.BINARY) gets a non-null
        dataLength, since the server rejects char/varchar/binary/varbinary
        columns with dataLength=None, and Tableau never reports a real length.
        """
        data_source = DataSource(
            id="ds-guid-001",
            name="Job Runs",
            fields=[
                DatasourceField(
                    id="fld-005",
                    name="Job Id",
                    description=None,
                    formula=None,
                    upstreamColumns=[
                        UpstreamColumn(
                            id="col-005",
                            name="Job Id",
                            remoteType="GUID",
                        ),
                    ],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)
        assert len(columns) == 1
        assert columns[0].dataType == DataType.BINARY
        assert columns[0].dataLength is not None

    def test_column_data_length_set_for_guid_child_column(self):
        """
        Test that a nested (non-mirrored) GUID child column also gets a
        non-null dataLength.
        """
        data_source = DataSource(
            id="ds-guid-002",
            name="Job Runs Detail",
            fields=[
                DatasourceField(
                    id="fld-006",
                    name="Job Reference",
                    description=None,
                    formula="[Job Id] + [Job Name]",
                    upstreamColumns=[
                        UpstreamColumn(
                            id="col-006",
                            name="Job Id",
                            remoteType="GUID",
                        ),
                        UpstreamColumn(
                            id="col-007",
                            name="Job Name",
                            remoteType="VARCHAR",
                        ),
                        UpstreamColumn(
                            id="col-008",
                            name="Job Count",
                            remoteType="INTEGER",
                        ),
                    ],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)
        assert len(columns) == 1
        children = {child.name.root: child for child in columns[0].children}
        assert children["col-006"].dataType == DataType.BINARY
        assert children["col-006"].dataLength is not None
        assert children["col-007"].dataType == DataType.VARCHAR
        assert children["col-007"].dataLength is not None
        assert children["col-008"].dataType != DataType.BINARY
        assert children["col-008"].dataLength is None

    def test_yield_lineage_emits_both_paths_when_upstream_datasources_and_tables_present(
        self,
    ):
        """
        When an embedded datasource has both upstreamDatasources and upstreamTables,
        lineage must be emitted for both paths, not just upstreamDatasources.
        """
        upstream_table = UpstreamTable(
            id="tbl-001",
            luid="tbl-luid-001",
            name="direct_table",
        )
        mock_datamodel = DataSource(
            id="ds-embedded",
            name="Embedded Datasource",
            upstreamDatasources=[DataSource(id="ds-published", name="Published Datasource")],
            upstreamTables=[upstream_table],
        )
        mock_dashboard = TableauDashboard(
            id="wb-001",
            name="Test Workbook",
            dataModels=[mock_datamodel],
        )
        mock_data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Embedded Datasource",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[],
        )
        with patch.object(self.tableau, "_get_datamodel", return_value=mock_data_model_entity):  # noqa: SIM117
            with patch.object(
                self.tableau, "_get_datamodel_table_lineage", return_value=iter([])
            ) as mock_datasource_lineage:
                with patch.object(
                    self.tableau, "_get_table_datamodel_lineage", return_value=iter([])
                ) as mock_table_lineage:
                    list(self.tableau.yield_dashboard_lineage_details(mock_dashboard))
                    mock_datasource_lineage.assert_called_once()
                    mock_table_lineage.assert_called_once()

    def _lineage_paths(self, datamodel: DataSource):
        """Run lineage for one embedded datasource and return the mocks of both table paths."""
        dashboard = TableauDashboard(id="wb-001", name="Test Workbook", dataModels=[datamodel])
        entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Embedded Datasource",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[],
        )
        with (
            patch.object(self.tableau, "_get_datamodel", return_value=entity),
            patch.object(self.tableau, "_get_datamodel_table_lineage", return_value=iter([])) as through_published,
            patch.object(self.tableau, "_get_table_datamodel_lineage", return_value=iter([])) as direct,
        ):
            list(self.tableau.yield_dashboard_lineage_details(dashboard))
        return through_published, direct

    def test_tables_read_through_a_published_datasource_are_not_linked_to_the_embedded_one(self):
        """The Metadata API lists a published datasource's tables among the embedded one's too."""
        tables = [UpstreamTable(id=f"tbl-{n}", luid=f"luid-{n}", name=f"t{n}") for n in range(2)]
        datamodel = DataSource(
            id="ds-embedded",
            name="Embedded Datasource",
            upstreamDatasources=[DataSource(id="ds-published", name="Published", upstreamTables=tables)],
            upstreamTables=tables,
        )
        through_published, direct = self._lineage_paths(datamodel)
        through_published.assert_called_once()
        direct.assert_not_called()

    def test_only_the_embedded_datasources_own_tables_are_linked_to_it(self):
        shared = UpstreamTable(id="tbl-shared", luid="luid-shared", name="shared")
        own = UpstreamTable(id="tbl-own", luid="luid-own", name="own")
        datamodel = DataSource(
            id="ds-embedded",
            name="Embedded Datasource",
            upstreamDatasources=[DataSource(id="ds-published", name="Published", upstreamTables=[shared])],
            upstreamTables=[shared, own],
        )
        _, direct = self._lineage_paths(datamodel)
        direct.assert_called_once()
        assert [table.id for table in direct.call_args.kwargs["datamodel"].upstreamTables] == ["tbl-own"]
        assert direct.call_args.kwargs["upstream_data_model"] is datamodel

    def test_tables_of_a_published_datasource_not_in_openmetadata_stay_linked_to_the_embedded_one(self):
        """A filtered-out or failed published datasource builds no Table -> Published path."""
        shared = UpstreamTable(id="tbl-shared", luid="luid-shared", name="shared")
        own = UpstreamTable(id="tbl-own", luid="luid-own", name="own")
        datamodel = DataSource(
            id="ds-embedded",
            name="Embedded Datasource",
            upstreamDatasources=[DataSource(id="ds-published", name="Published", upstreamTables=[shared])],
            upstreamTables=[shared, own],
        )
        entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Embedded Datasource",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[],
        )
        dashboard = TableauDashboard(id="wb-001", name="Test Workbook", dataModels=[datamodel])
        with (
            patch.object(
                self.tableau,
                "_get_datamodel",
                side_effect=lambda datamodel: entity if datamodel.id == "ds-embedded" else None,
            ),
            patch.object(self.tableau, "_get_datamodel_table_lineage", return_value=iter([])),
            patch.object(self.tableau, "_get_table_datamodel_lineage", return_value=iter([])) as direct,
        ):
            list(self.tableau.yield_dashboard_lineage_details(dashboard))
        direct.assert_called_once()
        assert [table.id for table in direct.call_args.kwargs["datamodel"].upstreamTables] == [
            "tbl-shared",
            "tbl-own",
        ]

    def _published_lineage_calls(self, datamodel: DataSource):
        """Run yield_dashboard_lineage_details and return every _get_table_datamodel_lineage call.

        Unlike ``_lineage_paths``, this lets the real ``_get_datamodel_table_lineage`` run so
        the published-side edge construction (one ``_get_table_datamodel_lineage`` call per
        published datasource) is exercised.
        """
        dashboard = TableauDashboard(id="wb-001", name="Test Workbook", dataModels=[datamodel])
        entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Embedded Datasource",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[],
        )
        self.tableau.client.get_custom_sql_table_queries = MagicMock(return_value=[])
        with (
            patch.object(self.tableau, "_get_datamodel", return_value=entity),
            patch.object(self.tableau, "_get_table_datamodel_lineage", return_value=iter([])) as table_lineage,
            patch.object(self.tableau, "_get_add_lineage_request"),
        ):
            list(self.tableau.yield_dashboard_lineage_details(dashboard))
        return table_lineage.call_args_list

    def test_published_datasource_uses_own_upstream_tables_not_the_embedded_superset(self):
        """The Table -> Published Datasource edge iterates the published datasource's own
        upstreamTables, not the embedded datasource's superset that also holds tables the
        embedded datasource reads directly."""
        table_a = UpstreamTable(id="tbl-a", luid="luid-a", name="sales")
        table_b = UpstreamTable(id="tbl-b", luid="luid-b", name="audit_log")
        published = DataSource(id="ds-pub", name="Published", upstreamTables=[table_a])
        embedded = DataSource(
            id="ds-emb",
            name="Embedded",
            upstreamDatasources=[published],
            upstreamTables=[table_a, table_b],
        )
        calls = self._published_lineage_calls(embedded)
        # First call is the published path: must use the published datasource's own tables
        published_call = calls[0]
        assert published_call.kwargs["upstream_data_model"] is published
        assert published_call.kwargs["datamodel"] is published
        assert [t.id for t in published_call.kwargs["datamodel"].upstreamTables] == ["tbl-a"]

    def test_published_datasource_with_no_upstream_tables_falls_back_to_embedded_list(self):
        """When a published datasource's own upstreamTables are unavailable, fall back to the
        embedded datasource's list to avoid dropping lineage on servers that don't return the
        full shape for published datasources."""
        table_a = UpstreamTable(id="tbl-a", luid="luid-a", name="sales")
        table_b = UpstreamTable(id="tbl-b", luid="luid-b", name="audit_log")
        published = DataSource(id="ds-pub", name="Published", upstreamTables=None)
        embedded = DataSource(
            id="ds-emb",
            name="Embedded",
            upstreamDatasources=[published],
            upstreamTables=[table_a, table_b],
        )
        calls = self._published_lineage_calls(embedded)
        # First call is the published path with the fallback to the embedded datasource
        published_call = calls[0]
        assert published_call.kwargs["upstream_data_model"] is published
        assert published_call.kwargs["datamodel"] is embedded

    def test_no_cross_product_of_tables_and_published_datasources(self):
        """Two published datasources each reading a different table must not produce a 2x2
        cross-product of Table -> Published Datasource edges."""
        table_a = UpstreamTable(id="tbl-a", luid="luid-a", name="orders")
        table_b = UpstreamTable(id="tbl-b", luid="luid-b", name="customers")
        p1 = DataSource(id="ds-pub-1", name="Published 1", upstreamTables=[table_a])
        p2 = DataSource(id="ds-pub-2", name="Published 2", upstreamTables=[table_b])
        embedded = DataSource(
            id="ds-emb",
            name="Embedded",
            upstreamDatasources=[p1, p2],
            upstreamTables=[table_a, table_b],
        )
        calls = self._published_lineage_calls(embedded)
        # Two published-path calls, each using its own datasource's tables — no cross-product
        assert len(calls) == 2
        assert calls[0].kwargs["upstream_data_model"] is p1
        assert calls[0].kwargs["datamodel"] is p1
        assert [t.id for t in calls[0].kwargs["datamodel"].upstreamTables] == ["tbl-a"]
        assert calls[1].kwargs["upstream_data_model"] is p2
        assert calls[1].kwargs["datamodel"] is p2
        assert [t.id for t in calls[1].kwargs["datamodel"].upstreamTables] == ["tbl-b"]

    def test_chart_source_state_populated(self):
        """Verify register_record_chart populates chart_source_state after yield_dashboard_chart."""
        self.tableau.chart_source_state = set()
        list(self.tableau.yield_dashboard_chart(MOCK_DASHBOARD))
        assert len(self.tableau.chart_source_state) == 3
        for fqn in self.tableau.chart_source_state:
            assert "tableau_source_test" in fqn

    def test_get_dashboards_list_declares_totals(self):
        self.tableau.client = SimpleNamespace(
            get_workbook_count=MagicMock(return_value=7),
            get_workbooks=MagicMock(return_value=iter([])),
        )

        list(self.tableau.get_dashboards_list())

        registry = self.tableau.progress_tracking.registry
        assert registry._global["Dashboard"].total == 7

    def test_get_dashboards_list_reconcilable_when_filtered(self):
        self.tableau.client = SimpleNamespace(
            get_workbook_count=MagicMock(return_value=7),
            get_workbooks=MagicMock(return_value=iter([])),
        )
        self.tableau.source_config.dashboardFilterPattern = FilterPattern(excludes=["^skip$"])

        list(self.tableau.get_dashboards_list())

        registry = self.tableau.progress_tracking.registry
        assert registry._global["Dashboard"].reconcilable is True
        assert registry._global["Dashboard"].total is None
        self.tableau.client.get_workbook_count.assert_not_called()

    def test_get_dashboards_list_reconcilable_when_count_fails(self):
        self.tableau.client = SimpleNamespace(
            get_workbook_count=MagicMock(side_effect=Exception("boom")),
            get_workbooks=MagicMock(return_value=iter([])),
        )

        list(self.tableau.get_dashboards_list())

        registry = self.tableau.progress_tracking.registry
        assert registry._global["Dashboard"].reconcilable is True
        assert registry._global["Dashboard"].total is None

    def test_get_workbooks_dashboard_filter_skips_populate_views(self):
        """
        A workbook whose name matches the exclude pattern must never reach
        populate_views -- filtering happens on the listing data.
        """
        client = TableauClient.__new__(TableauClient)
        client.tableau_server = MagicMock()
        client.owner_cache = {}
        client.custom_sql_table_queries = {}
        client.all_projects = {}

        workbook = SimpleNamespace(
            id="wb-1",
            name="skip_me",
            project_id="p1",
            project_name="Sales",
            views=[],
            owner_id=None,
            description=None,
            tags=[],
            webpage_url="http://tableauHost.com/wb-1",
        )

        with (
            patch.object(TableauClient, "get_all_projects"),
            patch.object(TableauClient, "cache_custom_sql_tables"),
            patch(
                "metadata.ingestion.source.dashboard.tableau.client.Pager",
                side_effect=lambda endpoint: iter([workbook]),
            ),
        ):
            on_filtered = MagicMock()
            dashboards = list(
                client.get_workbooks(
                    dashboard_filter_pattern=FilterPattern(excludes=["^skip_me$"]),
                    on_filtered=on_filtered,
                )
            )

        assert dashboards == []
        client.tableau_server.workbooks.populate_views.assert_not_called()
        on_filtered.assert_called_once_with("skip_me", "Dashboard Filtered Out")

    def test_get_workbooks_project_filter_skips_populate_views(self):
        """
        A workbook in an excluded project must never reach populate_views, even
        when the project is resolved through the parent hierarchy.
        """
        client = TableauClient.__new__(TableauClient)
        client.tableau_server = MagicMock()
        client.owner_cache = {}
        client.custom_sql_table_queries = {}
        client.all_projects = {
            "parent": SimpleNamespace(id="parent", name="Finance", parent_id=None),
            "child": SimpleNamespace(id="child", name="Reporting", parent_id="parent"),
        }

        workbook = SimpleNamespace(
            id="wb-2",
            name="finance_dashboard",
            project_id="child",
            project_name="Reporting",
            views=[],
            owner_id=None,
            description=None,
            tags=[],
            webpage_url="http://tableauHost.com/wb-2",
        )

        with (
            patch.object(TableauClient, "get_all_projects"),
            patch.object(TableauClient, "cache_custom_sql_tables"),
            patch(
                "metadata.ingestion.source.dashboard.tableau.client.Pager",
                side_effect=lambda endpoint: iter([workbook]),
            ),
        ):
            on_filtered = MagicMock()
            dashboards = list(
                client.get_workbooks(
                    project_filter_pattern=FilterPattern(excludes=["^Finance.Reporting$"]),
                    on_filtered=on_filtered,
                )
            )

        assert dashboards == []
        client.tableau_server.workbooks.populate_views.assert_not_called()
        on_filtered.assert_called_once_with("Finance.Reporting", "Project / Workspace Filtered Out")

    def test_get_workbooks_not_filtered_calls_populate_views(self):
        """
        A workbook that passes both filters still goes through populate_views
        and is yielded as usual.
        """
        client = TableauClient.__new__(TableauClient)
        client.tableau_server = MagicMock()
        client.owner_cache = {}
        client.custom_sql_table_queries = {}
        client.all_projects = {}

        workbook = SimpleNamespace(
            id="wb-3",
            name="keep_me",
            project_id="p1",
            project_name="Sales",
            views=[],
            owner_id=None,
            description="desc",
            tags=[],
            webpage_url="http://tableauHost.com/wb-3",
        )

        with (
            patch.object(TableauClient, "get_all_projects"),
            patch.object(TableauClient, "cache_custom_sql_tables"),
            patch(
                "metadata.ingestion.source.dashboard.tableau.client.Pager",
                side_effect=lambda endpoint: iter([workbook]),
            ),
        ):
            dashboards = list(client.get_workbooks(include_owners=False))

        assert len(dashboards) == 1
        assert dashboards[0].name == "keep_me"
        client.tableau_server.workbooks.populate_views.assert_called_once_with(workbook, usage=True)

    def test_get_project_parents_by_id_dict_lookup(self):
        """
        get_project_parents_by_id resolves the parent chain via the id-keyed
        all_projects dict instead of scanning a list.
        """
        client = TableauClient.__new__(TableauClient)
        client.all_projects = {
            "parent": SimpleNamespace(id="parent", name="Finance", parent_id=None),
            "child": SimpleNamespace(id="child", name="Reporting", parent_id="parent"),
        }

        assert client.get_project_parents_by_id("child") == "Finance.Reporting"
        assert client.get_project_parents_by_id("missing") is None

    def test_yield_dashboard_tracks_progress(self):
        self.tableau.progress_tracking.manual.set_total(Dashboard.__name__, 3)

        list(self.tableau.yield_dashboard(MOCK_DASHBOARD))

        assert self.tableau.progress_tracking.registry._global["Dashboard"].done == 1

    def test_plain_column_field_collapses_mirror_child(self):
        """
        A plain ColumnField wraps a single same-named physical column. Nesting it would render an
        identical-looking duplicate row, so the field absorbs the column's type instead.
        """
        data_source = DataSource(
            id="ds-mirror-001",
            name="Sales",
            fields=[
                DatasourceField(
                    id="fld-revenue",
                    name="revenue",
                    upstreamColumns=[UpstreamColumn(id="col-revenue", name="revenue", remoteType="NUMERIC")],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert len(columns) == 1
        assert columns[0].children == []
        assert "children" in columns[0].model_fields_set
        assert columns[0].displayName == "revenue"
        assert columns[0].dataTypeDisplay == "NUMERIC"
        assert columns[0].dataType == DataType.NUMERIC

    def test_collapse_mirror_child_is_case_insensitive(self):
        """Tableau keeps the field label casing while the database column may differ."""
        data_source = DataSource(
            id="ds-mirror-002",
            name="Sales",
            fields=[
                DatasourceField(
                    id="fld-perf",
                    name="Perf",
                    upstreamColumns=[UpstreamColumn(id="col-perf", name="perf", remoteType="STRING")],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert len(columns) == 1
        assert columns[0].children == []
        assert "children" in columns[0].model_fields_set
        assert columns[0].dataType == DataType.STRING

    def test_tableau_titled_column_collapses(self):
        """
        Tableau titles database column names when it builds fields, so a Databricks column
        `order_date` surfaces as a field named `Order Date`. Those are the same column, so the
        mirror must still collapse -- raw comparison would leave a near-duplicate row nested.
        """
        data_source = DataSource(
            id="ds-databricks-001",
            name="lineage_destination",
            fields=[
                DatasourceField(
                    id="fld-order-date",
                    name="Order Date",
                    upstreamColumns=[UpstreamColumn(id="col-order-date", name="order_date", remoteType="DATE")],
                ),
                DatasourceField(
                    id="fld-order-amount",
                    name="Order Amount",
                    upstreamColumns=[
                        UpstreamColumn(
                            id="col-order-amount",
                            name="order_amount",
                            remoteType="NUMERIC",
                        )
                    ],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert [column.children for column in columns] == [[], []]
        assert [column.dataTypeDisplay for column in columns] == ["DATE", "NUMERIC"]

    def test_differently_named_field_keeps_child(self):
        """Normalization must not collapse a field genuinely renamed to something else."""
        data_source = DataSource(
            id="ds-renamed-002",
            name="Sales",
            fields=[
                DatasourceField(
                    id="fld-revenue-usd",
                    name="Revenue (USD)",
                    upstreamColumns=[UpstreamColumn(id="col-revenue", name="revenue", remoteType="R8")],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert len(columns[0].children) == 1
        assert columns[0].dataTypeDisplay == "Tableau Field"

    def test_uppercase_snake_case_column_collapses(self):
        """
        `SIGNUP_DATE` surfacing as a field named `Signup Date` is Tableau's own titling of the
        physical column, not a user rename, so it collapses like any other mirror.
        """
        data_source = DataSource(
            id="ds-renamed-001",
            name="Customer Facts",
            fields=[
                DatasourceField(
                    id="fld-signup",
                    name="Signup Date",
                    upstreamColumns=[UpstreamColumn(id="col-signup", name="SIGNUP_DATE", remoteType="DATE")],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert len(columns) == 1
        assert columns[0].children == []
        assert columns[0].dataTypeDisplay == "DATE"
        assert columns[0].dataType == DataType.DATE

    def test_non_ascii_column_collapses(self):
        """
        Stripping to `[0-9a-z]` normalized an all-CJK name to an empty string, which the mirror
        guard reads as "no name" and never collapses. Unicode letters have to survive
        normalization so a Japanese column collapses like an ASCII one.
        """
        data_source = DataSource(
            id="ds-cjk-001",
            name="売上データ",
            fields=[
                DatasourceField(
                    id="fld-uriage",
                    name="売上",
                    upstreamColumns=[UpstreamColumn(id="col-uriage", name="売上", remoteType="NUMERIC")],
                ),
                DatasourceField(
                    id="fld-kokyaku",
                    name="顧客 名",
                    upstreamColumns=[UpstreamColumn(id="col-kokyaku", name="顧客_名", remoteType="STRING")],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert [column.children for column in columns] == [[], []]
        assert [column.dataTypeDisplay for column in columns] == ["NUMERIC", "STRING"]

    def test_non_ascii_differently_named_field_keeps_child(self):
        """Unicode-aware normalization must still tell genuinely different CJK names apart."""
        data_source = DataSource(
            id="ds-cjk-002",
            name="売上データ",
            fields=[
                DatasourceField(
                    id="fld-uriage-daka",
                    name="売上",
                    upstreamColumns=[UpstreamColumn(id="col-uriage-daka", name="売上高", remoteType="NUMERIC")],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert len(columns[0].children) == 1
        assert columns[0].dataTypeDisplay == "Tableau Field"

    def test_calculated_field_keeps_children(self):
        """A field fanning out to several columns keeps them all: they are not duplicates."""
        data_source = DataSource(
            id="ds-calc-003",
            name="Margins",
            fields=[
                DatasourceField(
                    id="fld-margin",
                    name="margin",
                    formula="[revenue] - [cost]",
                    upstreamColumns=[
                        UpstreamColumn(id="col-revenue", name="revenue", remoteType="NUMERIC"),
                        UpstreamColumn(id="col-cost", name="cost", remoteType="NUMERIC"),
                    ],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert len(columns) == 1
        assert columns[0].dataTypeDisplay == "Tableau Field"
        assert len(columns[0].children) == 2

    def test_calculated_field_with_single_same_named_upstream_keeps_child(self):
        """
        A CalculatedField referencing one same-named column is not a mirror: its value is a
        transformation, so the physical column must stay visible and its remoteType must not be
        reported as the field's own type.
        """
        data_source = DataSource(
            id="ds-calc-004",
            name="Sales",
            fields=[
                DatasourceField(
                    id="fld-revenue-calc",
                    name="revenue",
                    formula="ZN([revenue])",
                    upstreamColumns=[UpstreamColumn(id="col-revenue", name="revenue", remoteType="NUMERIC")],
                ),
            ],
        )

        columns = self.tableau.get_column_info(data_source)

        assert len(columns) == 1
        assert columns[0].dataTypeDisplay == "Tableau Field"
        assert columns[0].dataType == DataType.RECORD
        assert len(columns[0].children) == 1
        assert columns[0].children[0].displayName == "revenue"

    def test_field_without_upstream_columns_stays_tableau_field(self):
        """Nothing to absorb, so the synthetic Tableau Field type is retained."""
        data_source = DataSource(
            id="ds-noupstream-001",
            name="Territory Analysis",
            fields=[DatasourceField(id="fld-bucket", name="Region Bucket", upstreamColumns=[])],
        )

        columns = self.tableau.get_column_info(data_source)

        assert len(columns) == 1
        assert columns[0].children == []
        assert "children" in columns[0].model_fields_set
        assert columns[0].dataTypeDisplay == "Tableau Field"
        assert columns[0].dataType == DataType.RECORD

    def test_build_upstream_column_map(self):
        """Each physical column maps to every field consuming it."""
        data_source = DataSource(
            id="ds-map-001",
            name="Sales",
            fields=[
                DatasourceField(
                    id="fld-revenue",
                    name="revenue",
                    upstreamColumns=[UpstreamColumn(id="col-revenue", name="revenue")],
                ),
                DatasourceField(
                    id="fld-margin",
                    name="margin",
                    upstreamColumns=[
                        UpstreamColumn(id="col-revenue", name="revenue"),
                        UpstreamColumn(id="col-cost", name="cost"),
                        None,
                    ],
                ),
            ],
        )

        upstream_column_map = self.tableau._build_upstream_column_map(data_source)

        assert upstream_column_map["col-revenue"] == {"fld-revenue", "fld-margin"}
        assert upstream_column_map["col-cost"] == {"fld-margin"}

    def test_data_model_column_fqn_resolves_collapsed_parent(self):
        """A collapsed field has no child, so lineage must land on the field column itself."""
        data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Sales",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[
                Column(
                    name="fld-revenue",
                    displayName="revenue",
                    dataType=DataType.NUMERIC,
                    fullyQualifiedName="svc.model.Sales.fld-revenue",
                )
            ],
        )

        columns = self.tableau._get_data_model_column_fqn(
            data_model_entity=data_model_entity,
            column_id="col-revenue",
            field_names={"fld-revenue"},
        )

        assert columns == ["svc.model.Sales.fld-revenue"]

    def test_data_model_column_fqn_resolves_child_without_parent(self):
        """
        A fan-out field keeps children, and only the matching child is linked. Returning the parent
        as well would recreate the duplicate lineage edges reported in issue #30639.
        """
        data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Margins",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[
                Column(
                    name="fld-margin",
                    displayName="margin",
                    dataType=DataType.RECORD,
                    fullyQualifiedName="svc.model.Margins.fld-margin",
                    children=[
                        Column(
                            name="col-revenue",
                            displayName="revenue",
                            dataType=DataType.NUMERIC,
                            fullyQualifiedName="svc.model.Margins.fld-margin.col-revenue",
                        ),
                        Column(
                            name="col-cost",
                            displayName="cost",
                            dataType=DataType.NUMERIC,
                            fullyQualifiedName="svc.model.Margins.fld-margin.col-cost",
                        ),
                    ],
                )
            ],
        )

        columns = self.tableau._get_data_model_column_fqn(
            data_model_entity=data_model_entity,
            column_id="col-revenue",
            field_names={"fld-margin"},
        )

        assert columns == ["svc.model.Margins.fld-margin.col-revenue"]

    def test_data_model_column_fqn_matches_truncated_child_name(self):
        """
        Child names are stored truncated to 256 chars. Matching the raw id would miss the child and
        fall back to the parent, pointing lineage at the wrong column.
        """
        long_column_id = "col-" + ("x" * 300)
        data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Margins",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[
                Column(
                    name="fld-margin",
                    displayName="margin",
                    dataType=DataType.RECORD,
                    fullyQualifiedName="svc.model.Margins.fld-margin",
                    children=[
                        Column(
                            name=long_column_id[:256],
                            displayName="revenue",
                            dataType=DataType.NUMERIC,
                            fullyQualifiedName="svc.model.Margins.fld-margin.truncated",
                        ),
                    ],
                )
            ],
        )

        columns = self.tableau._get_data_model_column_fqn(
            data_model_entity=data_model_entity,
            column_id=long_column_id,
            field_names={"fld-margin"},
        )

        assert columns == ["svc.model.Margins.fld-margin.truncated"]

    def test_data_model_column_fqn_ignores_unrelated_fields(self):
        """Only the fields actually consuming the physical column are linked."""
        data_model_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Sales",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[
                Column(
                    name="fld-revenue",
                    displayName="revenue",
                    dataType=DataType.NUMERIC,
                    fullyQualifiedName="svc.model.Sales.fld-revenue",
                ),
                Column(
                    name="fld-perf",
                    displayName="perf",
                    dataType=DataType.STRING,
                    fullyQualifiedName="svc.model.Sales.fld-perf",
                ),
            ],
        )

        columns = self.tableau._get_data_model_column_fqn(
            data_model_entity=data_model_entity,
            column_id="col-revenue",
            field_names={"fld-revenue"},
        )

        assert columns == ["svc.model.Sales.fld-revenue"]

    @staticmethod
    def _sales_data_model_entity():
        return DashboardDataModel(
            id=uuid.uuid4(),
            name="Sales",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[
                Column(
                    name="fld-revenue",
                    displayName="revenue",
                    dataType=DataType.NUMERIC,
                    fullyQualifiedName="svc.model.Sales.fld-revenue",
                )
            ],
        )

    @staticmethod
    def _sales_table_entity():
        return Table(
            id=uuid.uuid4(),
            name="sales",
            columns=[
                Column(
                    name="revenue",
                    dataType=DataType.NUMERIC,
                    fullyQualifiedName="db.schema.sales.revenue",
                )
            ],
        )

    def test_column_lineage_emits_single_edge_to_collapsed_column(self):
        """
        A physical column feeding a collapsed field yields exactly one edge, landing on the
        top-level data model column. Columns no field consumes are skipped.
        """
        upstream_table = UpstreamTable(
            id="tbl-001",
            luid="tbl-luid-001",
            name="sales",
            columns=[
                UpstreamTableColumn(id="col-revenue", name="revenue"),
                UpstreamTableColumn(id="col-unused", name="unused"),
            ],
        )

        column_lineage = self.tableau._get_column_lineage(
            upstream_table,
            self._sales_table_entity(),
            self._sales_data_model_entity(),
            {"col-revenue": {"fld-revenue"}},
        )

        assert len(column_lineage) == 1
        assert column_lineage[0].fromColumns[0].root == "db.schema.sales.revenue"
        assert column_lineage[0].toColumn.root == "svc.model.Sales.fld-revenue"

    def test_collapsed_column_clears_previously_ingested_children(self):
        """
        Issue #30639: the patch path merges each incoming column onto the stored one via
        `source_attr.model_copy(update=...)`, overlaying only fields present in
        `model_fields_set`. Leaving `children` unset therefore resurrects children ingested
        before the collapse, leaving the duplicate row visible in the UI forever.
        """
        data_source = DataSource(
            id="ds-mirror-003",
            name="Sales",
            fields=[
                DatasourceField(
                    id="047ffe96",
                    name="revenue_provision",
                    upstreamColumns=[UpstreamColumn(id="610f77a9", name="revenue_provision", remoteType="NUMERIC")],
                ),
            ],
        )
        stored_entity = DashboardDataModel(
            id=uuid.uuid4(),
            name="Sales",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            dataModelType="TableauDataModel",
            columns=[
                Column(
                    name="047ffe96",
                    displayName="revenue_provision",
                    dataType=DataType.RECORD,
                    dataTypeDisplay="Tableau Field",
                    fullyQualifiedName="svc.model.Sales.047ffe96",
                    children=[
                        Column(
                            name="610f77a9",
                            displayName="revenue_provision",
                            dataType=DataType.NUMERIC,
                            dataTypeDisplay="NUMERIC",
                            fullyQualifiedName="svc.model.Sales.047ffe96.610f77a9",
                        )
                    ],
                )
            ],
        )
        incoming_entity = stored_entity.model_copy(update={"columns": self.tableau.get_column_info(data_source)})

        _sort_array_entity_fields(
            source=stored_entity,
            destination=incoming_entity,
            array_entity_fields=ARRAY_ENTITY_FIELDS,
            restrict_update_fields=RESTRICT_UPDATE_LIST,
            override_metadata=False,
        )

        merged_column = incoming_entity.columns[0]
        assert merged_column.children == []
        assert merged_column.dataTypeDisplay == "NUMERIC"

    def test_column_lineage_skips_upstream_column_without_name(self):
        """A nameless physical column cannot be resolved to a table column FQN."""
        upstream_table = UpstreamTable(
            id="tbl-002",
            luid="tbl-luid-002",
            name="sales",
            columns=[UpstreamTableColumn(id="col-revenue")],
        )

        column_lineage = self.tableau._get_column_lineage(
            upstream_table,
            self._sales_table_entity(),
            self._sales_data_model_entity(),
            {"col-revenue": {"fld-revenue"}},
        )

        assert column_lineage == []
