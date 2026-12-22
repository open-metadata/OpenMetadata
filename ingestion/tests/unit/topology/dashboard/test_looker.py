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
Test looker source
"""

import uuid
from datetime import datetime, timedelta
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import MagicMock, patch

from looker_sdk.sdk.api40.methods import Looker40SDK
from looker_sdk.sdk.api40.models import Dashboard as LookerDashboard
from looker_sdk.sdk.api40.models import (
    DashboardBase,
    DashboardElement,
    LookmlModelExplore,
    LookmlModelExploreFieldset,
    Query,
    User,
)
from pydantic import AnyUrl

from metadata.generated.schema.api.data.createChart import CreateChartRequest
from metadata.generated.schema.api.data.createDashboard import CreateDashboardRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.data.chart import ChartType
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm
from metadata.generated.schema.entity.data.metric import Metric
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.dashboardService import (
    DashboardConnection,
    DashboardService,
    DashboardServiceType,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
)
from metadata.generated.schema.security.credentials.githubCredentials import GitHubCredentials
from metadata.generated.schema.type.basic import FullyQualifiedEntityName
from metadata.generated.schema.type.entityLineage import EntitiesEdge, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.generated.schema.type.tagLabel import LabelType, TagSource
from metadata.generated.schema.type.usageDetails import UsageDetails, UsageStats
from metadata.generated.schema.type.usageRequest import UsageRequest
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.dashboard.dashboard_service import DashboardUsage
from metadata.ingestion.source.dashboard.looker.metadata import LookerSource, split_tier_tags
from metadata.utils import fqn

MOCK_LOOKER_CONFIG = {
    "source": {
        "type": "looker",
        "serviceName": "test_looker",
        "serviceConnection": {
            "config": {
                "type": "Looker",
                "clientId": "00000",
                "clientSecret": "abcdefg",
                "hostPort": "https://my-looker.com",
            }
        },
        "sourceConfig": {
            "config": {
                "type": "DashboardMetadata",
                "includeOwners": True,
            }
        },
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "token"},
        },
    },
}

MOCK_DASHBOARD_BASE = [
    DashboardBase(
        id="1",
        title="title1",
    ),
    DashboardBase(
        id="2",
        title="title2",
    ),
]


MOCK_DASHBOARD_ELEMENTS = [
    DashboardElement(
        id="chart_id1",
        title="chart_title1",
        subtitle_text="subtitle",
        body_text="Some body text",
        note_text="Some note",
        type="line",
        query=Query(model="model", view="view", share_url="https://my-looker.com/hello"),
    )
]

MOCK_LOOKER_DASHBOARD = LookerDashboard(
    id=MOCK_DASHBOARD_BASE[0].id,
    title=MOCK_DASHBOARD_BASE[0].title,
    dashboard_elements=MOCK_DASHBOARD_ELEMENTS,
    description="description",
    user_id="user_id",
)

MOCK_USER = User(email="user@mail.com")

MOCK_DASHBOARD_SERVICE = DashboardService(
    id="c3eb265f-5445-4ad3-ba5e-797d3a3071bb",
    name="quicksight_source_test",
    fullyQualifiedName=FullyQualifiedEntityName("looker_source_test"),
    connection=DashboardConnection(),
    serviceType=DashboardServiceType.Looker,
)

EXPECTED_PARSED_VIEWS = {
    "v1": "table1",
    "v2": "select * from v2",
    "v3": "select * from (select * from v2)",
    "v4": "select * from (select * from (select * from v2)) inner join (table1)",
}


class LookerUnitTest(TestCase):
    """
    Validate how we work with Looker metadata
    """

    @patch("metadata.ingestion.source.dashboard.dashboard_service.DashboardServiceSource.test_connection")
    def setUp(self, test_connection) -> None:
        test_connection.return_value = False
        self.config = OpenMetadataWorkflowConfig.model_validate(MOCK_LOOKER_CONFIG)

        # This already validates that the source can be initialized
        self.looker: LookerSource = LookerSource.create(
            MOCK_LOOKER_CONFIG["source"],
            OpenMetadata(self.config.workflowConfig.openMetadataServerConfig),
        )

        self.looker.context.get().__dict__["dashboard_service"] = MOCK_DASHBOARD_SERVICE.fullyQualifiedName.root

    def test_create(self):
        """
        An invalid config raises an error
        """
        not_looker_source = {
            "type": "mysql",
            "serviceName": "mysql_local",
            "serviceConnection": {
                "config": {
                    "type": "Mysql",
                    "username": "openmetadata_user",
                    "authType": {"password": "openmetadata_password"},
                    "hostPort": "localhost:3306",
                    "databaseSchema": "openmetadata_db",
                }
            },
            "sourceConfig": {
                "config": {
                    "type": "DatabaseMetadata",
                }
            },
        }

        self.assertRaises(
            InvalidSourceException,
            LookerSource.create,
            not_looker_source,
            self.config.workflowConfig.openMetadataServerConfig,
        )

    def test_get_dashboards_list(self):
        """
        Mock the client and check that we get a list and
        raise an exception if needed
        """

        # Check the right return works
        with patch.object(Looker40SDK, "all_dashboards", return_value=MOCK_DASHBOARD_BASE):
            self.assertEqual(self.looker.get_dashboards_list(), MOCK_DASHBOARD_BASE)

        # Check What happens if we have an exception
        def raise_something_bad():
            raise RuntimeError("Something bad")

        with patch.object(Looker40SDK, "all_dashboards", side_effect=raise_something_bad):
            self.assertRaises(Exception, LookerSource.get_dashboards_list)  # noqa: B017

    def test_get_dashboard_name(self):
        """
        Validate how we get the dashboard name
        """
        self.assertEqual(
            self.looker.get_dashboard_name(
                DashboardBase(
                    id="1",
                    title="title1",
                )
            ),
            "title1",
        )

        self.assertEqual(
            self.looker.get_dashboard_name(
                DashboardBase(
                    id="1",
                    title="",
                )
            ),
            "1",
        )

        self.assertEqual(
            self.looker.get_dashboard_name(
                DashboardBase(
                    id="1",
                )
            ),
            "1",
        )

    def test_get_dashboard_details(self):
        """
        Check that if the client gives us a dashboard
        we return it.

        No need to handle exceptions here, as they are
        managed in the service abstract
        """
        with patch.object(Looker40SDK, "dashboard", return_value=MOCK_LOOKER_DASHBOARD):
            self.assertEqual(
                self.looker.get_dashboard_details(MOCK_DASHBOARD_BASE[0]),
                MOCK_LOOKER_DASHBOARD,
            )

    def test_get_owner_ref(self):
        """
        Check how we pick or not the owner
        """
        ref = EntityReference(id=uuid.uuid4(), type="user")

        with (
            patch.object(Looker40SDK, "user", return_value=MOCK_USER),
            patch.object(
                OpenMetadata,
                "get_reference_by_email",
                return_value=ref,
            ),
        ):
            self.assertEqual(self.looker.get_owner_ref(MOCK_LOOKER_DASHBOARD), ref)

        def raise_something_bad():
            raise RuntimeError("Something bad")

        with patch.object(Looker40SDK, "user", side_effect=raise_something_bad):
            self.assertRaises(Exception, LookerSource.get_owner_ref)  # noqa: B017

    def test_yield_dashboard(self):
        """
        Check that we are building properly
        the Dashboard Request
        """
        # If we don't have context, then charts are empty
        # We already tested the ownership, mocking as None for simplicity
        with patch.object(LookerSource, "get_owner_ref", return_value=None):
            create_dashboard_request = CreateDashboardRequest(
                name="1",
                displayName="title1",
                description="description",
                charts=[],
                sourceUrl="https://my-looker.com/dashboards/1",
                service=self.looker.context.get().dashboard_service,
                owners=None,
            )

            self.assertEqual(
                next(self.looker.yield_dashboard(MOCK_LOOKER_DASHBOARD)).right,
                create_dashboard_request,
            )

    def test_display_url_defaults_to_host_port(self):
        assert self.looker._display_url == "https://my-looker.com"

    def test_yield_dashboard_uses_display_url(self):
        self.looker.service_connection.displayUrl = AnyUrl("https://ui.example.com/")

        with patch.object(LookerSource, "get_owner_ref", return_value=None):
            create_dashboard_request = CreateDashboardRequest(
                name="1",
                displayName="title1",
                description="description",
                charts=[],
                sourceUrl="https://ui.example.com/dashboards/1",
                service=self.looker.context.get().dashboard_service,
                owners=None,
            )

            assert next(self.looker.yield_dashboard(MOCK_LOOKER_DASHBOARD)).right == create_dashboard_request

    def test_clean_table_name(self):
        """
        Check table cleaning
        """
        self.assertEqual(self.looker._clean_table_name("MY_TABLE", Dialect.MYSQL), "my_table")

        self.assertEqual(self.looker._clean_table_name("  MY_TABLE  ", Dialect.REDSHIFT), "my_table")

        self.assertEqual(self.looker._clean_table_name("  my_table", Dialect.SNOWFLAKE), "my_table")

        self.assertEqual(self.looker._clean_table_name("TABLE AS ALIAS", Dialect.BIGQUERY), "table")

        self.assertEqual(
            self.looker._clean_table_name("`project_id.dataset_id.table_id` AS ALIAS", Dialect.BIGQUERY),
            "project_id.dataset_id.table_id",
        )

        self.assertEqual(
            self.looker._clean_table_name("`db.schema.table`", Dialect.POSTGRES),
            "`db.schema.table`",
        )

        self.assertEqual(
            self.looker._clean_table_name("`table_catalog`.`table_schema`.`table_name`", Dialect.DATABRICKS),
            "table_catalog.table_schema.table_name",
        )

    def test_render_table_name(self):
        """
        Check that table is rendered correctly if "openmetadata" or default condition apply, or no templating is present
        """
        tagged_table_name_template = """
        {%- if openmetadata -%}
        `BQ-project.dataset.sample_data`
        {%- elsif prod -%}
        `BQ-project.dataset.sample_data`
        {%- elsif dev -%}
        `BQ-project.{{_user_attributes['dbt_dev_schema']}}.sample_data`
        {%- endif -%}
        """
        default_table_name_template = """
        {%- if prod -%}
        `BQ-project.dataset.sample_data`
        {%- elsif dev -%}
        `BQ-project.{{_user_attributes['dbt_dev_schema']}}.sample_data`
        {%- else -%}
        `BQ-project.dataset.sample_data`
        {%- endif -%}
        """
        untagged_table_name_template = """
        {%- if prod -%}
        `BQ-project.dataset.sample_data`
        {%- elsif dev -%}
        `BQ-project.{{_user_attributes['dbt_dev_schema']}}.sample_data`
        {%- endif -%}
        """
        table_name_plain = "`BQ-project.dataset.sample_data`"
        self.assertEqual(
            self.looker._render_table_name(tagged_table_name_template),
            "`BQ-project.dataset.sample_data`",
        )
        self.assertEqual(
            self.looker._render_table_name(default_table_name_template),
            "`BQ-project.dataset.sample_data`",
        )
        self.assertNotEqual(
            self.looker._render_table_name(untagged_table_name_template),
            "`BQ-project.dataset.sample_data`",
        )
        self.assertEqual(
            self.looker._render_table_name(table_name_plain),
            "`BQ-project.dataset.sample_data`",
        )

    def test_resolve_lookml_constants(self):
        """
        Check that LookML constants (@{...}) in sql_table_name are resolved from manifest,
        and unresolved constants are stripped as fallback.
        """
        self.looker._lookml_constants_map = {
            "data_prod_dw_main": "my_dataset",
            "schema_name": "my_schema",
        }

        self.assertEqual(
            self.looker._resolve_lookml_constants("`@{data_prod_dw_main}.View_Dim_Countries`"),
            "`my_dataset.View_Dim_Countries`",
        )

        self.assertEqual(
            self.looker._resolve_lookml_constants("`@{schema_name}.@{data_prod_dw_main}.some_table`"),
            "`my_schema.my_dataset.some_table`",
        )

        # No constants in input — fast path passthrough
        self.assertEqual(
            self.looker._resolve_lookml_constants("`dataset.table`"),
            "`dataset.table`",
        )

        # Unknown constant is stripped, table name still usable
        self.assertEqual(
            self.looker._resolve_lookml_constants("`@{unknown_const}.table`"),
            "`table`",
        )

        # Partial resolution: known resolved, unknown stripped
        self.assertEqual(
            self.looker._resolve_lookml_constants("`@{data_prod_dw_main}.@{unknown}.table`"),
            "`my_dataset.table`",
        )

        # Empty constants map — constants stripped, table name still usable
        self.looker._lookml_constants_map = {}
        self.assertEqual(
            self.looker._resolve_lookml_constants("`@{data_prod_dw_main}.View_Dim_Countries`"),
            "`View_Dim_Countries`",
        )

    def test_resolve_lookml_constants_no_strip(self):
        """
        Check that strip_unresolved=False keeps unknown constants as-is
        (used for derived_table SQL where stripping would produce invalid SQL).
        """
        self.looker._lookml_constants_map = {
            "dataset": "prod_dataset",
        }

        # Known constant resolved
        self.assertEqual(
            self.looker._resolve_lookml_constants("SELECT * FROM @{dataset}.my_table", strip_unresolved=False),
            "SELECT * FROM prod_dataset.my_table",
        )

        # Unknown constant left as-is
        self.assertEqual(
            self.looker._resolve_lookml_constants("SELECT * FROM @{unknown}.my_table", strip_unresolved=False),
            "SELECT * FROM @{unknown}.my_table",
        )

        # Mixed: known resolved, unknown left as-is
        self.assertEqual(
            self.looker._resolve_lookml_constants(
                "SELECT * FROM @{dataset}.@{unknown_schema}.my_table",
                strip_unresolved=False,
            ),
            "SELECT * FROM prod_dataset.@{unknown_schema}.my_table",
        )

    def test_sql_table_name_with_a_constant_rendering_empty_keeps_a_parsable_name(self):
        """A constant whose Liquid renders empty outside Looker left `.Table`, which no FQN parser splits"""
        self.looker._lookml_constants_map = {
            "workspace": "{% if _user_attributes['env'] == 'prod' %}proj.analytics{% endif %}",
        }

        table_name = self.looker._resolve_sql_table_name("@{workspace}.Kim_Model_Scoring", "model", view_name="kim")

        assert table_name == "Kim_Model_Scoring"
        assert fqn.split_table_name(self.looker._clean_table_name(table_name))["table"] == "kim_model_scoring"

    def test_sql_table_name_keeps_the_dot_after_a_quoted_constant(self):
        self.looker._lookml_constants_map = {"project": "proj"}

        assert self.looker._resolve_sql_table_name("`@{project}`.ds.orders", "model") == "`proj`.ds.orders"
        assert self.looker._resolve_sql_table_name("`@{unknown}`.ds.orders", "model") == "ds.orders"

    @patch("metadata.ingestion.source.dashboard.looker.metadata._clone_repo")
    def test_a_repository_that_fails_to_clone_deletes_no_data_model(self, clone_repo):
        """Every view of a repository that failed to clone goes unseen, so deleting the unseen
        data models would delete all of them"""
        clone_repo.side_effect = [True, False]
        self.looker.service_connection.gitCredentials = GitHubCredentials(
            repositoryOwner="org", repositoryName="core,finance", token="token"
        )
        self.looker.source_config.markDeletedDataModels = True
        self.looker.datamodel_source_state.add("test_looker.model.orders_view")

        self.looker.prepare()
        with patch.object(self.looker.metadata, "delete_stale_entities") as delete_stale:
            list(self.looker.mark_datamodels_as_deleted())

        delete_stale.assert_not_called()
        assert [failure.name for failure in self.looker.status.failures] == ["org/finance"]

    @patch("metadata.ingestion.source.dashboard.looker.metadata._clone_repo")
    def test_every_repository_cloned_deletes_the_unseen_data_models(self, clone_repo):
        clone_repo.return_value = True
        self.looker.service_connection.gitCredentials = GitHubCredentials(
            repositoryOwner="org", repositoryName="core,finance", token="token"
        )
        self.looker.source_config.markDeletedDataModels = True
        self.looker.datamodel_source_state.add("test_looker.model.orders_view")

        self.looker.prepare()
        with patch.object(self.looker.metadata, "delete_stale_entities") as delete_stale:
            list(self.looker.mark_datamodels_as_deleted())

        assert delete_stale.call_args.kwargs["live_fqns"] == {"test_looker.model.orders_view"}

    def test_get_dashboard_sources(self):
        """
        Check how we are building the sources
        """
        with patch.object(
            Looker40SDK,
            "lookml_model_explore",
            return_value=LookmlModelExplore(sql_table_name="MY_TABLE", model_name="model2", view_name="view"),
        ):
            dashboard_sources = self.looker.get_dashboard_sources(MOCK_LOOKER_DASHBOARD)
            # Picks it up from the chart, not here
            self.assertEqual(dashboard_sources, {"model_view"})

    def test_build_lineage_request(self):
        """
        We properly build lineage
        """

        source = "db.schema.table"
        db_service_name = "service"
        to_entity = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
        )

        # If no from_entity, return none
        with (
            patch.object(fqn, "build", return_value=None),
            patch.object(OpenMetadata, "get_by_name", return_value=None),
        ):
            self.assertIsNone(self.looker.build_lineage_request(source, db_service_name, to_entity))

        # If from_entity, return a single AddLineageRequest
        table = Table(
            id=uuid.uuid4(),
            name="dashboard_name",
            databaseSchema=EntityReference(id=uuid.uuid4(), type="databaseSchema"),
            columns=[Column(name="id", dataType=DataType.BIGINT)],
        )
        with (
            patch.object(fqn, "build", return_value="service.db.schema.dashboard_name"),
            patch.object(OpenMetadata, "get_by_name", return_value=table),
        ):
            original_lineage = self.looker.build_lineage_request(source, db_service_name, to_entity).right
            expected_lineage = AddLineageRequest(
                edge=EntitiesEdge(
                    fromEntity=EntityReference(id=table.id.root, type="table"),
                    toEntity=EntityReference(id=to_entity.id.root, type="dashboard"),
                    lineageDetails=LineageDetails(source=LineageSource.DashboardLineage, columnsLineage=[]),
                )
            )
            self.assertEqual(original_lineage, expected_lineage)

    def test_yield_dashboard_chart(self):
        """
        Check how we are building charts
        """

        create_chart_request = CreateChartRequest(
            name="chart_id1",
            displayName="chart_title1",
            description="subtitle; Some body text; Some note",
            chartType=ChartType.Line,
            sourceUrl="https://my-looker.com/hello",
            service=self.looker.context.get().dashboard_service,
        )

        self.assertEqual(
            next(self.looker.yield_dashboard_chart(MOCK_LOOKER_DASHBOARD)).right,
            create_chart_request,
        )

        # We don't blow up if the chart cannot be built.
        # Let's mock a random function exploding
        def something_bad(_):
            raise Exception("something bad")  # noqa: TRY002

        with patch.object(LookerSource, "build_chart_description", side_effect=something_bad):
            result = next(self.looker.yield_dashboard_chart(MOCK_LOOKER_DASHBOARD))

        assert result.left is not None
        assert "something bad" in result.left.error

    def test_yield_dashboard_chart_keeps_text_tile(self):
        dashboard = LookerDashboard(
            id="1",
            title="title1",
            dashboard_elements=[DashboardElement(id="4977", type="text", body_text="Searchable text")],
            description="description",
        )

        result = next(self.looker.yield_dashboard_chart(dashboard)).right

        assert result is not None
        assert result.description.root == "Searchable text"
        assert result.sourceUrl.root == "https://my-looker.com/dashboards/1"

    def test_yield_dashboard_chart_merge_tile(self):
        self.looker.service_connection.displayUrl = AnyUrl("https://ui.example.com/")
        dashboard = LookerDashboard(
            id="1",
            title="title1",
            dashboard_elements=[DashboardElement(id="merge_1", title="Merged", type="table", merge_result_id="abc123")],
            description="description",
        )

        create_chart_request = CreateChartRequest(
            name="merge_1",
            displayName="Merged",
            chartType=ChartType.Table,
            sourceUrl="https://ui.example.com/merge?mid=abc123",
            service=self.looker.context.get().dashboard_service,
        )

        assert next(self.looker.yield_dashboard_chart(dashboard)).right == create_chart_request

    def test_yield_dashboard_usage(self):
        """
        Validate the logic for existing or new usage
        """

        self.looker.context.get().__dict__["dashboard"] = "dashboard_name"
        MOCK_LOOKER_DASHBOARD.view_count = 10

        # Start checking dashboard without usage
        # and a view count
        return_value = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            fullyQualifiedName="dashboard_service.dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            self.assertEqual(
                next(self.looker.yield_dashboard_usage(MOCK_LOOKER_DASHBOARD)).right,
                DashboardUsage(
                    dashboard=return_value,
                    usage=UsageRequest(date=self.looker.today, count=10),
                ),
            )

        # Now check what happens if we already have some summary data for today
        return_value = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            fullyQualifiedName="dashboard_service.dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            usageSummary=UsageDetails(dailyStats=UsageStats(count=10), date=self.looker.today),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            # Nothing is returned
            self.assertEqual(len(list(self.looker.yield_dashboard_usage(MOCK_LOOKER_DASHBOARD))), 0)

        # But if we have usage for today but the count is 0, we'll return the details
        return_value = Dashboard(
            id=uuid.uuid4(),
            name="dashboard_name",
            fullyQualifiedName="dashboard_service.dashboard_name",
            service=EntityReference(id=uuid.uuid4(), type="dashboardService"),
            usageSummary=UsageDetails(dailyStats=UsageStats(count=0), date=self.looker.today),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            self.assertEqual(
                next(self.looker.yield_dashboard_usage(MOCK_LOOKER_DASHBOARD)).right,
                DashboardUsage(
                    dashboard=return_value,
                    usage=UsageRequest(date=self.looker.today, count=10),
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
                date=datetime.strftime(datetime.fromisoformat(self.looker.today) - timedelta(1), "%Y-%m-%d"),
            ),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            self.assertEqual(
                next(self.looker.yield_dashboard_usage(MOCK_LOOKER_DASHBOARD)).right,
                DashboardUsage(
                    dashboard=return_value,
                    usage=UsageRequest(date=self.looker.today, count=5),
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
                date=datetime.strftime(datetime.fromisoformat(self.looker.today) - timedelta(1), "%Y-%m-%d"),
            ),
        )
        with patch.object(OpenMetadata, "get_by_name", return_value=return_value):
            self.assertEqual(len(list(self.looker.yield_dashboard_usage(MOCK_LOOKER_DASHBOARD))), 0)

    def test_derived_view_references(self):
        """
        Validate if we can find derived references in a SQL query
        and replace them with their actual values
        """
        # pylint: disable=protected-access
        self.looker._parsed_views.update(
            {
                "v1": "table1",
                "v2": "select * from v2",
            }
        )
        self.looker._unparsed_views.update(
            {
                "v3": "select * from ${v2.SQL_TABLE_NAME}",
                "v4": "select * from ${v3.SQL_TABLE_NAME} inner join ${v1.SQL_TABLE_NAME}",
            }
        )
        self.looker._derived_dependencies.add_edges_from(
            [
                ("v3", "v2"),
                ("v4", "v3"),
                ("v4", "v1"),
            ]
        )
        list(self.looker.build_lineage_for_unparsed_views())

        self.assertEqual(self.looker._parsed_views, EXPECTED_PARSED_VIEWS)
        self.assertEqual(self.looker._unparsed_views, {})

    def test_include_owners_flag_enabled(self):
        """
        Test that when includeOwners is True, owner information is processed
        """
        # Mock the source config to have includeOwners = True
        self.looker.source_config.includeOwners = True

        # Mock a user with email
        mock_user = User(email="test@example.com")

        # Mock the client.user method to return our mock user
        with patch.object(self.looker.client, "user", return_value=mock_user):  # noqa: SIM117
            # Mock the metadata.get_reference_by_email method
            with patch.object(self.looker.metadata, "get_reference_by_email") as mock_get_ref:
                mock_get_ref.return_value = EntityReferenceList(
                    root=[EntityReference(id=uuid.uuid4(), name="Test User", type="user")]
                )

                # Test get_owner_ref with includeOwners = True
                result = self.looker.get_owner_ref(MOCK_LOOKER_DASHBOARD)

                # Should return owner reference
                self.assertIsNotNone(result)
                self.assertEqual(len(result.root), 1)
                self.assertEqual(result.root[0].name, "Test User")

                # Should have called get_reference_by_email
                mock_get_ref.assert_called_once_with("test@example.com")

    def test_include_owners_flag_disabled(self):
        """
        Test that when includeOwners is False, owner information is not processed
        """
        # Mock the source config to have includeOwners = False
        self.looker.source_config.includeOwners = False

        # Test get_owner_ref with includeOwners = False
        result = self.looker.get_owner_ref(MOCK_LOOKER_DASHBOARD)

        # Should return None when includeOwners is False
        self.assertIsNone(result)

    def test_include_owners_flag_with_no_user_id(self):
        """
        Test that when includeOwners is True but dashboard has no user_id, returns None
        """
        # Mock the source config to have includeOwners = True
        self.looker.source_config.includeOwners = True

        # Create a dashboard with no user_id
        dashboard_no_user = LookerDashboard(
            id="no_user_dashboard",
            title="No User Dashboard",
            dashboard_elements=[],
            description="Dashboard without user",
            user_id=None,  # No user_id
        )

        # Test get_owner_ref with no user_id
        result = self.looker.get_owner_ref(dashboard_no_user)

        # Should return None when there's no user_id
        self.assertIsNone(result)

    def test_include_owners_flag_with_exception(self):
        """
        Test that when includeOwners is True but an exception occurs, it's handled gracefully
        """
        # Mock the source config to have includeOwners = True
        self.looker.source_config.includeOwners = True

        # Mock the client.user method to raise an exception
        with patch.object(self.looker.client, "user", side_effect=Exception("API Error")):
            # Test get_owner_ref with exception
            result = self.looker.get_owner_ref(MOCK_LOOKER_DASHBOARD)

            # Should return None when exception occurs
            self.assertIsNone(result)

    def test_explore_source_url(self):
        """
        Check that sourceUrl is set for LookMlExplore data models
        """
        self.looker.service_connection.displayUrl = AnyUrl("https://ui.example.com/")
        mock_explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
        )

        with (
            patch.object(
                LookerSource,
                "register_record_datamodel",
                return_value=None,
            ),
            patch.object(
                LookerSource,
                "_build_data_model",
                return_value=None,
            ),
            patch.object(
                LookerSource,
                "_get_explore_sql",
                return_value=None,
            ),
        ):
            results = [r for r in self.looker.yield_bulk_datamodel(mock_explore) if r.right]
            explore_result = results[0].right
            assert explore_result.sourceUrl.root == "https://ui.example.com/explore/my_model/my_explore"

    def test_view_source_url(self):
        """
        Check that sourceUrl is set for LookMlView data models
        """
        self.looker.service_connection.displayUrl = AnyUrl("https://ui.example.com/")
        from unittest.mock import MagicMock

        from metadata.ingestion.source.dashboard.looker.models import LookMlView

        mock_view = LookMlView(
            name="my_view",
            source_file="views/my_view.view.lkml",
        )
        mock_explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
        )

        mock_parser = MagicMock()
        mock_parser.find_view.return_value = mock_view
        mock_parser.parsed_files = {}

        with (
            patch.object(
                LookerSource,
                "parser",
                new_callable=lambda: property(lambda self: {"my_project": mock_parser}),
            ),
            patch.object(
                LookerSource,
                "register_record_datamodel",
                return_value=None,
            ),
            patch.object(
                LookerSource,
                "_build_data_model",
                return_value=None,
            ),
            patch.object(LookerSource, "add_view_lineage", return_value=iter([])),
        ):
            results = list(self.looker._process_view(view_name="my_view", explore=mock_explore))
            view_result = results[0].right
            assert (
                view_result.sourceUrl.root == "https://ui.example.com/projects/my_project/files/views/my_view.view.lkml"
            )

    def test_view_source_url_none_when_no_source_file(self):
        """
        Check that sourceUrl is None when view has no source_file
        """
        from unittest.mock import MagicMock

        from metadata.ingestion.source.dashboard.looker.models import LookMlView

        mock_view = LookMlView(
            name="my_view",
            source_file=None,
        )
        mock_explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
        )

        mock_parser = MagicMock()
        mock_parser.find_view.return_value = mock_view
        mock_parser.parsed_files = {}

        with (
            patch.object(
                LookerSource,
                "parser",
                new_callable=lambda: property(lambda self: {"my_project": mock_parser}),
            ),
            patch.object(
                LookerSource,
                "register_record_datamodel",
                return_value=None,
            ),
            patch.object(
                LookerSource,
                "_build_data_model",
                return_value=None,
            ),
            patch.object(LookerSource, "add_view_lineage", return_value=iter([])),
        ):
            results = list(self.looker._process_view(view_name="my_view", explore=mock_explore))
            view_result = results[0].right
            self.assertIsNone(view_result.sourceUrl)

    def test_chart_source_url_from_query(self):
        """
        Check that sourceUrl uses query share_url for charts
        """
        self.looker.service_connection.displayUrl = AnyUrl("https://ui.example.com/")
        result = next(self.looker.yield_dashboard_chart(MOCK_LOOKER_DASHBOARD)).right
        assert result.sourceUrl.root == "https://my-looker.com/hello"

    def test_chart_source_url_fallback_to_merge(self):
        """
        Check that sourceUrl falls back to merge URL when no query
        """
        dashboard = LookerDashboard(
            id="1",
            title="test",
            dashboard_elements=[
                DashboardElement(
                    id="chart_no_query",
                    title="chart_title",
                    type="line",
                    merge_result_id="merge123",
                )
            ],
        )
        result = next(self.looker.yield_dashboard_chart(dashboard)).right
        self.assertEqual(
            result.sourceUrl.root,
            "https://my-looker.com/merge?mid=merge123",
        )

    def test_dashboard_source_url(self):
        """
        Check that sourceUrl is set for dashboards
        """
        with patch.object(LookerSource, "get_owner_ref", return_value=None):
            result = next(self.looker.yield_dashboard(MOCK_LOOKER_DASHBOARD)).right
            self.assertEqual(
                result.sourceUrl.root,
                "https://my-looker.com/dashboards/1",
            )

    def test_process_view_missing_view_yields_no_error(self):
        """
        When a view is not found in the configured repos,
        _process_view should log a warning but NOT yield an error.
        """
        from unittest.mock import MagicMock

        from metadata.ingestion.source.dashboard.looker.models import ViewName

        mock_parser = MagicMock()
        mock_parser.find_view.return_value = None

        explore = LookmlModelExplore(model_name="test_model", project_name="test_project")
        self.looker._repo_credentials = True
        self.looker._project_parsers = {"test_project": mock_parser}

        results = list(self.looker._process_view(ViewName("missing_view"), explore))
        assert len(results) == 0

    def test_chart_source_state_populated(self):
        """Verify register_record_chart populates chart_source_state after yield_dashboard_chart."""
        self.looker.chart_source_state = set()
        list(self.looker.yield_dashboard_chart(MOCK_LOOKER_DASHBOARD))
        assert len(self.looker.chart_source_state) == 1
        assert any("looker_source_test" in fqn for fqn in self.looker.chart_source_state)

    def test_list_datamodels_declares_datamodel_total(self):
        """
        Check that list_datamodels declares the DashboardDataModel progress
        total from the explore navigation, and marks it reconcilable so
        standalone views can grow it later.
        """
        models = [
            SimpleNamespace(
                name="m1",
                project_name="p",
                explores=[SimpleNamespace(name="e1"), SimpleNamespace(name="e2")],
            ),
            SimpleNamespace(name="m2", project_name="p", explores=[SimpleNamespace(name="e3")]),
        ]
        self.looker.client.all_lookml_models = MagicMock(return_value=models)
        self.looker.client.lookml_model_explore = MagicMock(side_effect=Exception("skip detail"))

        list(self.looker.list_datamodels())

        counter = self.looker.progress_tracking.registry._global["DashboardDataModel"]
        self.assertEqual(counter.total, 3)
        self.assertTrue(counter.reconcilable)

    def test_list_datamodels_excludes_filtered_models_from_total(self):
        """
        Check that list_datamodels excludes explores belonging to models
        filtered out by dataModelFilterPattern when computing the
        DashboardDataModel progress total, matching what
        fetch_lookml_explores actually yields.
        """
        models = [
            SimpleNamespace(
                name="m1",
                project_name="p",
                explores=[SimpleNamespace(name="e1"), SimpleNamespace(name="e2")],
            ),
            SimpleNamespace(name="m2", project_name="p", explores=[SimpleNamespace(name="e3")]),
        ]
        self.looker.client.all_lookml_models = MagicMock(return_value=models)
        self.looker.client.lookml_model_explore = MagicMock(side_effect=Exception("skip detail"))
        self.looker.source_config.dataModelFilterPattern = FilterPattern(excludes=["^m2$"])

        list(self.looker.list_datamodels())

        counter = self.looker.progress_tracking.registry._global["DashboardDataModel"]
        self.assertEqual(counter.total, 2)

    def test_list_datamodels_excludes_filtered_explore_from_total(self):
        """
        Check that a dataModelFilterPattern matching an explore's composite
        datamodel name (model_explore) excludes only that explore from the
        total, mirroring the per-explore filter in yield_bulk_datamodel.
        """
        models = [
            SimpleNamespace(
                name="m1",
                project_name="p",
                explores=[SimpleNamespace(name="e1"), SimpleNamespace(name="e2")],
            ),
            SimpleNamespace(name="m2", project_name="p", explores=[SimpleNamespace(name="e3")]),
        ]
        self.looker.client.all_lookml_models = MagicMock(return_value=models)
        self.looker.client.lookml_model_explore = MagicMock(side_effect=Exception("skip detail"))
        self.looker.source_config.dataModelFilterPattern = FilterPattern(excludes=["m1_e2"])

        list(self.looker.list_datamodels())

        counter = self.looker.progress_tracking.registry._global["DashboardDataModel"]
        self.assertEqual(counter.total, 2)

    def test_get_dashboards_list_declares_dashboard_total(self):
        """
        Check that get_dashboards_list declares the Dashboard progress total
        from the name-filtered dashboard list.
        """
        dashboards = [
            SimpleNamespace(id="1", title="Keep"),
            SimpleNamespace(id="2", title="Keep2"),
        ]
        self.looker.client.all_dashboards = MagicMock(return_value=dashboards)

        result = self.looker.get_dashboards_list()

        self.assertEqual(len(result), 2)
        registry = self.looker.progress_tracking.registry
        self.assertEqual(registry._global["Dashboard"].total, 2)

    def test_get_dashboards_list_reconcilable_when_project_filtered(self):
        """
        projectFilterPattern is applied downstream in the base get_dashboard
        (needs per-dashboard project detail), so get_dashboards_list falls back
        to a reconcilable running count instead of an unreachable pre-filter
        total.
        """
        dashboards = [
            SimpleNamespace(id="1", title="Keep"),
            SimpleNamespace(id="2", title="Keep2"),
        ]
        self.looker.client.all_dashboards = MagicMock(return_value=dashboards)
        self.looker.source_config.projectFilterPattern = FilterPattern(excludes=["^skip$"])

        result = self.looker.get_dashboards_list()

        self.assertEqual(len(result), 2)
        registry = self.looker.progress_tracking.registry
        self.assertTrue(registry._global["Dashboard"].reconcilable)
        self.assertIsNone(registry._global["Dashboard"].total)

    def test_yield_bulk_datamodel_tracks_progress(self):
        """
        Check that yield_bulk_datamodel advances the DashboardDataModel
        counter after successfully yielding the explore request.
        """
        self.looker.progress_tracking.manual.set_total("DashboardDataModel", 5)

        mock_explore = LookmlModelExplore(
            name="my_explore",
            model_name="my_model",
            project_name="my_project",
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
        )

        with (
            patch.object(LookerSource, "register_record_datamodel", return_value=None),
            patch.object(LookerSource, "_build_data_model", return_value=None),
            patch.object(LookerSource, "_get_explore_sql", return_value=None),
        ):
            list(self.looker.yield_bulk_datamodel(mock_explore))

        counter = self.looker.progress_tracking.registry._global["DashboardDataModel"]
        self.assertGreaterEqual(counter.done, 1)

    def test_yield_standalone_datamodels_tracks_progress(self):
        """
        Check that yield_standalone_datamodels advances the
        DashboardDataModel counter after successfully yielding a view request.
        """
        from metadata.ingestion.source.dashboard.looker.models import LookMlView

        self.looker.progress_tracking.manual.set_total("DashboardDataModel", 5)

        mock_view = LookMlView(name="my_view", source_file="views/my_view.view.lkml")
        mock_parser = MagicMock()
        mock_parser._views_cache = {"my_view": mock_view}
        mock_parser.parsed_files = {}

        self.looker._repo_credentials = True
        self.looker._project_parsers = {"my_project": mock_parser}
        self.looker._views_cache = {}
        self.looker._all_lookml_models = [SimpleNamespace(name="my_model")]
        self.looker.service_connection.displayUrl = AnyUrl("https://ui.example.com/")

        with (
            patch.object(LookerSource, "register_record_datamodel", return_value=None),
            patch.object(LookerSource, "_build_data_model", return_value=None),
            patch.object(LookerSource, "_add_standalone_view_lineage", return_value=iter([])),
        ):
            results = list(self.looker.yield_standalone_datamodels())

        counter = self.looker.progress_tracking.registry._global["DashboardDataModel"]
        self.assertGreaterEqual(counter.done, 1)
        assert (
            results[0].right.sourceUrl.root
            == "https://ui.example.com/projects/my_project/files/views/my_view.view.lkml"
        )

    def test_yield_dashboard_tracks_progress(self):
        """
        Check that yield_dashboard advances the Dashboard counter after
        successfully yielding the dashboard request.
        """
        self.looker.progress_tracking.manual.set_total("Dashboard", 5)

        with patch.object(LookerSource, "get_owner_ref", return_value=None):
            list(self.looker.yield_dashboard(MOCK_LOOKER_DASHBOARD))

        counter = self.looker.progress_tracking.registry._global["Dashboard"]
        self.assertGreaterEqual(counter.done, 1)

    def _yield_explore_with_tags(self, tags, existing_tag_fqns, stored_tier=None, label_type=LabelType.Manual):
        explore_fqn = fqn._build(MOCK_DASHBOARD_SERVICE.fullyQualifiedName.root, "model", "my_model_tiered_explore")
        stored = {explore_fqn: (stored_tier, label_type)} if stored_tier else {}
        explore = LookmlModelExplore(
            name="tiered_explore",
            model_name="my_model",
            project_name="my_project",
            tags=tags,
            fields=LookmlModelExploreFieldset(dimensions=[], measures=[]),
        )
        with (
            patch.object(LookerSource, "register_record_datamodel", return_value=None),
            patch.object(LookerSource, "_build_data_model", return_value=None),
            patch.object(LookerSource, "_get_explore_sql", return_value=None),
            patch.object(
                self.looker.metadata,
                "get_by_name",
                side_effect=lambda entity, fqn, include=None, **_: self._stored_or_tag(
                    entity, fqn, include, existing_tag_fqns, stored
                ),
            ),
        ):
            return [result.right for result in self.looker.yield_bulk_datamodel(explore) if result.right]

    @staticmethod
    def _stored_or_tag(entity, fqn, include, existing_tag_fqns, stored, extra_labels=(), term_tiers=None):
        """Fake OpenMetadata reads. `stored` maps an asset FQN to its (Tier, label type), and an asset is
        only found with include="all", as a soft-deleted one would be. `term_tiers` maps a glossary term
        FQN to the Tier it carries."""
        if entity in (DashboardDataModel, Metric):
            if fqn not in stored or include != "all":
                return None
            tier, label_type = stored[fqn]
            labels = [_label(tier, label_type)] if tier else []
            return SimpleNamespace(tags=[*labels, *extra_labels])
        if entity is GlossaryTerm:
            tier = (term_tiers or {}).get(fqn)
            return SimpleNamespace(tags=[_label(tier, LabelType.Manual)] if tier else [])
        return MagicMock() if fqn in existing_tag_fqns else None

    def test_split_tier_tags(self):
        assert split_tier_tags([]) == ([], [])
        assert split_tier_tags(["finance", "Tier.Tier1"]) == (["finance"], ["Tier1"])
        assert split_tier_tags(["Tier.Tier2", "Tier.Tier1"]) == ([], ["Tier2"])
        assert split_tier_tags(["Tiers.x", "tier.Tier1"]) == (["Tiers.x", "tier.Tier1"], [])

    def test_lookml_tier_tag_becomes_tier_not_looker_tag(self):
        results = self._yield_explore_with_tags(
            ["Tier.Tier1", "finance", "Tier.Tier3"], existing_tag_fqns={"Tier.Tier1", "LookerTags.finance"}
        )

        definitions = [r for r in results if isinstance(r, OMetaTagAndClassification)]
        assert [(d.tag_request.classification.root, d.tag_request.name.root) for d in definitions] == [
            ("LookerTags", "finance")
        ]

        data_model = next(r for r in results if not isinstance(r, OMetaTagAndClassification))
        assert sorted(label.tagFQN.root for label in data_model.tags) == ["LookerTags.finance", "Tier.Tier1"]

    def test_lookml_tier_tag_missing_in_openmetadata_is_dropped(self):
        results = self._yield_explore_with_tags(["Tier.Gold", "finance"], existing_tag_fqns={"LookerTags.finance"})

        definitions = [r for r in results if isinstance(r, OMetaTagAndClassification)]
        assert [(d.tag_request.classification.root, d.tag_request.name.root) for d in definitions] == [
            ("LookerTags", "finance")
        ]
        data_model = next(r for r in results if not isinstance(r, OMetaTagAndClassification))
        assert [label.tagFQN.root for label in data_model.tags] == ["LookerTags.finance"]

    def test_stored_different_tier_is_kept_without_override(self):
        """Sending both Tiers would make the server reject the whole data model (mutually exclusive)."""
        results = self._yield_explore_with_tags(
            ["Tier.Tier1", "finance"], existing_tag_fqns={"Tier.Tier1", "LookerTags.finance"}, stored_tier="Tier.Tier2"
        )

        data_model = next(r for r in results if not isinstance(r, OMetaTagAndClassification))
        assert [label.tagFQN.root for label in data_model.tags] == ["LookerTags.finance"]

    def test_lookml_tier_replaces_stored_tier_with_override(self):
        self.looker.source_config.overrideMetadata = True
        try:
            results = self._yield_explore_with_tags(
                ["Tier.Tier1"], existing_tag_fqns={"Tier.Tier1"}, stored_tier="Tier.Tier2"
            )
        finally:
            self.looker.source_config.overrideMetadata = False

        data_model = next(r for r in results if not isinstance(r, OMetaTagAndClassification))
        assert [label.tagFQN.root for label in data_model.tags] == ["Tier.Tier1"]

    def test_tier_inherited_from_the_service_does_not_block_the_lookml_tier(self):
        """The server ignores a Derived (inherited) label on PUT, so it cannot conflict."""
        results = self._yield_explore_with_tags(
            ["Tier.Tier1"], existing_tag_fqns={"Tier.Tier1"}, stored_tier="Tier.Tier3", label_type=LabelType.Derived
        )

        data_model = next(r for r in results if not isinstance(r, OMetaTagAndClassification))
        assert [label.tagFQN.root for label in data_model.tags] == ["Tier.Tier1"]

    def test_stored_same_tier_is_sent_again(self):
        results = self._yield_explore_with_tags(
            ["Tier.Tier1"], existing_tag_fqns={"Tier.Tier1"}, stored_tier="Tier.Tier1"
        )

        data_model = next(r for r in results if not isinstance(r, OMetaTagAndClassification))
        assert [label.tagFQN.root for label in data_model.tags] == ["Tier.Tier1"]

    def test_tier_is_neither_looked_up_nor_sent_when_tags_are_off(self):
        self.looker.source_config.includeTags = False
        try:
            with patch.object(self.looker.metadata, "get_by_name") as get_by_name:
                labels = self.looker._looker_tag_labels(
                    entity_type=DashboardDataModel, entity_fqn="svc.model.m_e", tags=["Tier.Tier1"]
                )
        finally:
            self.looker.source_config.includeTags = True

        assert labels is None
        get_by_name.assert_not_called()

    def test_metric_keeps_stored_tier_even_with_override(self):
        """A Metric is written by a single PUT, which merges tags whatever overrideMetadata says."""
        self.looker.source_config.overrideMetadata = True
        try:
            with patch.object(
                self.looker.metadata,
                "get_by_name",
                side_effect=lambda entity, fqn, include=None, **_: self._stored_or_tag(
                    entity,
                    fqn,
                    include,
                    {"Tier.Tier1", "LookerTags.reputation"},
                    {"looker-abc": ("Tier.Tier2", LabelType.Manual)},
                ),
            ):
                labels = self.looker._looker_tag_labels(
                    entity_type=Metric, entity_fqn="looker-abc", tags=["Tier.Tier1", "reputation"]
                )
        finally:
            self.looker.source_config.overrideMetadata = False

        assert [label.tagFQN.root for label in labels] == ["LookerTags.reputation"]

    def test_tier_is_skipped_when_the_stored_one_cannot_be_read(self):
        def failing_read(entity, fqn, **_):
            if entity is DashboardDataModel:
                raise RuntimeError("server unavailable")
            return MagicMock()

        with patch.object(self.looker.metadata, "get_by_name", side_effect=failing_read):
            labels = self.looker._looker_tag_labels(
                entity_type=DashboardDataModel, entity_fqn="svc.model.m_e", tags=["Tier.Tier1", "finance"]
            )

        assert [label.tagFQN.root for label in labels] == ["LookerTags.finance"]

    def _tier_labels_with_term(self, stored_tier, label_type, term_tier):
        term = _label("Glossary.Revenue", LabelType.Manual, TagSource.Glossary)
        with patch.object(
            self.looker.metadata,
            "get_by_name",
            side_effect=lambda entity, fqn, include=None, **_: self._stored_or_tag(
                entity,
                fqn,
                include,
                {"Tier.Tier1"},
                {"svc.model.m_e": (stored_tier, label_type)},
                [term],
                {"Glossary.Revenue": term_tier} if term_tier else None,
            ),
        ):
            return self.looker._looker_tag_labels(
                entity_type=DashboardDataModel, entity_fqn="svc.model.m_e", tags=["Tier.Tier1"]
            )

    def test_inherited_tier_is_ignored_even_when_the_asset_has_a_glossary_term(self):
        """The server ignores every Derived label on PUT; a term without a Tier adds no conflict."""
        labels = self._tier_labels_with_term("Tier.Tier3", LabelType.Derived, term_tier=None)

        assert [label.tagFQN.root for label in labels] == ["Tier.Tier1"]

    def test_a_glossary_terms_tier_blocks_the_lookml_tier_even_with_override(self):
        """The server derives the term's tags itself and checks them as exclusive, override or not."""
        self.looker.source_config.overrideMetadata = True
        try:
            labels = self._tier_labels_with_term(None, LabelType.Manual, term_tier="Tier.Tier2")
        finally:
            self.looker.source_config.overrideMetadata = False

        assert labels is None


def _label(tag_fqn, label_type, source=TagSource.Classification):
    return SimpleNamespace(tagFQN=SimpleNamespace(root=tag_fqn), labelType=label_type, source=source)
