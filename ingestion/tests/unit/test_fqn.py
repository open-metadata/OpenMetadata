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
Test FQN build behavior
"""

from unittest import TestCase
from unittest.mock import MagicMock

import pytest

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.apiCollection import APICollection
from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.mlmodel import MlModel
from metadata.generated.schema.entity.data.pipeline import Pipeline
from metadata.generated.schema.entity.data.searchIndex import SearchIndex
from metadata.generated.schema.entity.data.storedProcedure import StoredProcedure
from metadata.generated.schema.entity.data.table import Column, DataModel, Table
from metadata.generated.schema.entity.data.topic import Topic
from metadata.generated.schema.type.basic import FullyQualifiedEntityName
from metadata.ingestion.models.custom_basemodel_validation import (
    RESERVED_ARROW_KEYWORD,
    RESERVED_COLON_KEYWORD,
    RESERVED_QUOTE_KEYWORD,
)
from metadata.ingestion.ometa.utils import quote
from metadata.utils import fqn


class TestFqn(TestCase):
    """
    Validate FQN building
    """

    def test_split(self):
        this = self

        class FQNTest:
            """
            Test helper class
            """

            def __init__(self, parts, fqn):
                self.parts = parts
                self.fqn = fqn

            def validate(self, actual_parts, actual_fqn):
                this.assertEqual(self.fqn, actual_fqn)
                this.assertEqual(len(self.parts), len(actual_parts))

                for i in range(len(self.parts)):
                    if "." in self.parts[i]:
                        this.assertEqual(fqn.quote_name(self.parts[i]), actual_parts[i])
                    else:
                        this.assertEqual(self.parts[i], actual_parts[i])

        xs = [
            FQNTest(["a", "b", "c", "d"], "a.b.c.d"),
            FQNTest(["a.1", "b", "c", "d"], '"a.1".b.c.d'),
            FQNTest(["a", "b.2", "c", "d"], 'a."b.2".c.d'),
            FQNTest(["a", "b", "c.3", "d"], 'a.b."c.3".d'),
            FQNTest(["a", "b", "c", "d.4"], 'a.b.c."d.4"'),
            FQNTest(["a.1", "b.2", "c", "d"], '"a.1"."b.2".c.d'),
            FQNTest(["a.1", "b.2", "c.3", "d"], '"a.1"."b.2"."c.3".d'),
            FQNTest(["a.1", "b.2", "c.3", "d.4"], '"a.1"."b.2"."c.3"."d.4"'),
            FQNTest(["fqn", "test.test.test"], 'fqn."test.test.test"'),
            FQNTest(["fqn", "testtesttest"], "fqn.testtesttest"),
            FQNTest(["fqn", "testtes ttest"], "fqn.testtes ttest"),
        ]
        for x in xs:
            x.validate(fqn.split(x.fqn), fqn._build(*x.parts))

    def test_quote_name(self):
        """
        Make sure that fqns are properly quoted
        """
        # Unquote_named name remains unquote_named
        self.assertEqual("a", fqn.quote_name("a"))
        # Add quote_names when "." exists in the name
        self.assertEqual('"a.b"', fqn.quote_name("a.b"))
        # Leave existing valid quote_names
        self.assertEqual('"a.b"', fqn.quote_name('"a.b"'))
        # Remove quote_names when not needed
        self.assertEqual("a", fqn.quote_name('"a"'))

        with self.assertRaises(Exception) as context:
            fqn.quote_name('"a')
        self.assertEqual('Invalid name "a', str(context.exception))
        with self.assertRaises(Exception) as context:
            fqn.quote_name('a"')
        self.assertEqual('Invalid name a"', str(context.exception))
        with self.assertRaises(Exception) as context:
            fqn.quote_name('a"b')
        self.assertEqual('Invalid name a"b', str(context.exception))

    def test_quote_name_rejects_newline(self):
        """
        Names with embedded newlines (which Snowflake's ``information_schema``
        occasionally returns when source tables were created from scripts that
        forgot to strip a trailing ``\\n``) are not valid OpenMetadata FQN
        components — the OM server's ``quoteName`` rejects them too. Python's
        ``quote_name`` therefore raises here to keep the client/server
        contract consistent. The defensive try/except added to
        ``_get_schema_columns`` (snowflake/utils.py) and
        ``CommonDbSourceService.get_tables_name_and_type``
        (common_db_source.py) catch this ValueError and let the rest of the
        schema continue ingesting.
        """
        with self.assertRaises(ValueError) as context:
            fqn.quote_name("REPRO_BACKUP\n  ")
        self.assertIn("Invalid name", str(context.exception))
        with self.assertRaises(ValueError):
            fqn.quote_name("a\nb")

    def test_invalid(self):
        with self.assertRaises(Exception):  # noqa: B017
            fqn.split('a.."')

    def test_build_table(self):
        """
        Validate Table FQN building
        """
        mocked_metadata = MagicMock()
        mocked_metadata.es_search_from_fqn.return_value = None
        table_fqn = fqn.build(
            metadata=mocked_metadata,
            entity_type=Table,
            service_name="service",
            database_name="db",
            schema_name="schema",
            table_name="table",
        )
        self.assertEqual(table_fqn, "service.db.schema.table")

        table_fqn_dots = fqn.build(
            metadata=mocked_metadata,
            entity_type=Table,
            service_name="service",
            database_name="data.base",
            schema_name="schema",
            table_name="table",
        )
        self.assertEqual(table_fqn_dots, 'service."data.base".schema.table')

        table_fqn_space = fqn.build(
            metadata=mocked_metadata,
            entity_type=Table,
            service_name="service",
            database_name="data base",
            schema_name="schema",
            table_name="table",
        )
        self.assertEqual(table_fqn_space, "service.data base.schema.table")

    def test_split_test_case_fqn(self):
        """test for split test case"""
        split_fqn = fqn.split_test_case_fqn(
            "local_redshift.dev.dbt_jaffle.customers.customer_id.expect_column_max_to_be_between"
        )

        assert split_fqn.service == "local_redshift"
        assert split_fqn.database == "dev"
        assert split_fqn.schema_ == "dbt_jaffle"
        assert split_fqn.table == "customers"
        assert split_fqn.column == "customer_id"
        assert split_fqn.test_case == "expect_column_max_to_be_between"

        split_fqn = fqn.split_test_case_fqn("local_redshift.dev.dbt_jaffle.customers.expect_table_column_to_be_between")

        assert not split_fqn.column
        assert split_fqn.test_case == "expect_table_column_to_be_between"

        with pytest.raises(ValueError):
            fqn.split_test_case_fqn("local_redshift.dev.dbt_jaffle.customers")

    def test_quote_fqns(self):
        """We can properly quote FQNs for URL usage"""
        assert quote(FullyQualifiedEntityName("a.b.c")) == "a.b.c"
        # Works with strings directly
        assert quote("a.b.c") == "a.b.c"
        assert quote(FullyQualifiedEntityName('"foo.bar".baz')) == "%22foo.bar%22.baz"
        assert quote('"foo.bar/baz".hello') == "%22foo.bar%2Fbaz%22.hello"

    def test_table_with_quotes(self):
        """Test FQN building for table names containing quotes"""
        mocked_metadata = MagicMock()
        mocked_metadata.es_search_from_fqn.return_value = None

        table_name = 'users "2024"'
        result = fqn.build(
            metadata=mocked_metadata,
            entity_type=Table,
            service_name="mysql",
            database_name="test_db",
            schema_name="public",
            table_name=table_name,
            skip_es_search=True,
        )

        expected = f"mysql.test_db.public.users {RESERVED_QUOTE_KEYWORD}2024{RESERVED_QUOTE_KEYWORD}"
        self.assertEqual(result, expected)

    def test_column_with_special_chars(self):
        """Test FQN building for column names with multiple special characters"""
        mocked_metadata = MagicMock()
        mocked_metadata.es_search_from_fqn.return_value = None

        column_name = 'data::type>"info"'
        result = fqn.build(
            metadata=mocked_metadata,
            entity_type=Column,
            service_name="postgres",
            database_name="analytics",
            schema_name="reporting",
            table_name="metrics",
            column_name=column_name,
        )

        expected = f"postgres.analytics.reporting.metrics.data{RESERVED_COLON_KEYWORD}type{RESERVED_ARROW_KEYWORD}{RESERVED_QUOTE_KEYWORD}info{RESERVED_QUOTE_KEYWORD}"
        self.assertEqual(result, expected)

    def test_both_table_and_column_special_chars(self):
        """Test FQN building when both table and column have special characters"""
        mocked_metadata = MagicMock()
        mocked_metadata.es_search_from_fqn.return_value = None

        table_name = "report::daily"
        column_name = 'value>"USD"'

        result = fqn.build(
            metadata=mocked_metadata,
            entity_type=Column,
            service_name="snowflake",
            database_name="warehouse",
            schema_name="analytics",
            table_name=table_name,
            column_name=column_name,
        )

        expected = f"snowflake.warehouse.analytics.report{RESERVED_COLON_KEYWORD}daily.value{RESERVED_ARROW_KEYWORD}{RESERVED_QUOTE_KEYWORD}USD{RESERVED_QUOTE_KEYWORD}"
        self.assertEqual(result, expected)

    def test_no_transformation_needed(self):
        """Test FQN building for names without special characters"""
        mocked_metadata = MagicMock()
        mocked_metadata.es_search_from_fqn.return_value = None

        result = fqn.build(
            metadata=mocked_metadata,
            entity_type=Table,
            service_name="mysql",
            database_name="test_db",
            schema_name="public",
            table_name="normal_table_name",
            skip_es_search=True,
        )

        self.assertEqual(result, "mysql.test_db.public.normal_table_name")

    def test_real_world_scenarios(self):
        """Test FQN building for real-world database scenarios"""
        mocked_metadata = MagicMock()
        mocked_metadata.es_search_from_fqn.return_value = None

        # Snowflake case-sensitive identifier
        snowflake_table = '"MixedCase_Table"'
        result1 = fqn.build(
            metadata=mocked_metadata,
            entity_type=Table,
            service_name="snowflake",
            database_name="ANALYTICS",
            schema_name="PUBLIC",
            table_name=snowflake_table,
            skip_es_search=True,
        )
        expected1 = f"snowflake.ANALYTICS.PUBLIC.{RESERVED_QUOTE_KEYWORD}MixedCase_Table{RESERVED_QUOTE_KEYWORD}"
        self.assertEqual(result1, expected1)

        # PostgreSQL type cast in column
        postgres_column = "created_at::timestamp"
        result2 = fqn.build(
            metadata=mocked_metadata,
            entity_type=Column,
            service_name="postgres",
            database_name="mydb",
            schema_name="public",
            table_name="events",
            column_name=postgres_column,
        )
        expected2 = f"postgres.mydb.public.events.created_at{RESERVED_COLON_KEYWORD}timestamp"
        self.assertEqual(result2, expected2)

        # BigQuery partition notation
        bigquery_table = 'events_2024$"daily"'
        result3 = fqn.build(
            metadata=mocked_metadata,
            entity_type=Table,
            service_name="bigquery",
            database_name="my-project",
            schema_name="dataset",
            table_name=bigquery_table,
            skip_es_search=True,
        )
        expected3 = f"bigquery.my-project.dataset.events_2024${RESERVED_QUOTE_KEYWORD}daily{RESERVED_QUOTE_KEYWORD}"
        self.assertEqual(result3, expected3)

    def test_prefix_entity_for_wildcard_search(self):
        """Test wildcard search prefix generation for all supported entity types"""

        # Table (4 slots: service.database.schema.table)
        # Full FQN - no wildcards needed
        table_fqn = "my_service.my_db.my_schema.my_table"
        result = fqn.prefix_entity_for_wildcard_search(Table, table_fqn)
        self.assertEqual(result, "my_service.my_db.my_schema.my_table")

        # Table with partial FQN - needs wildcards
        table_fqn_partial = "my_schema.my_table"
        result = fqn.prefix_entity_for_wildcard_search(Table, table_fqn_partial)
        self.assertEqual(result, "*.*.my_schema.my_table")

        # Table with just table name - needs all wildcards
        table_fqn_minimal = "my_table"
        result = fqn.prefix_entity_for_wildcard_search(Table, table_fqn_minimal)
        self.assertEqual(result, "*.*.*.my_table")

        # Table with quoted parts
        table_fqn_quoted = '"my.schema".my_table'
        result_quoted = fqn.prefix_entity_for_wildcard_search(Table, table_fqn_quoted)
        self.assertEqual(result_quoted, '*.*."my.schema".my_table')

        # DatabaseSchema (3 slots: service.database.schema)
        schema_fqn = "public"
        result = fqn.prefix_entity_for_wildcard_search(DatabaseSchema, schema_fqn)
        self.assertEqual(result, "*.*.public")

        schema_fqn_full = "postgres_service.analytics_db.public"
        result = fqn.prefix_entity_for_wildcard_search(DatabaseSchema, schema_fqn_full)
        self.assertEqual(result, "postgres_service.analytics_db.public")

        # Database (2 slots: service.database)
        database_fqn = "production_db"
        result = fqn.prefix_entity_for_wildcard_search(Database, database_fqn)
        self.assertEqual(result, "*.production_db")

        database_fqn_full = "mysql_service.production_db"
        result = fqn.prefix_entity_for_wildcard_search(Database, database_fqn_full)
        self.assertEqual(result, "mysql_service.production_db")

        # Dashboard (2 slots: service.dashboard)
        dashboard_fqn = "sales_dashboard"
        result = fqn.prefix_entity_for_wildcard_search(Dashboard, dashboard_fqn)
        self.assertEqual(result, "*.sales_dashboard")

        # APICollection (2 slots: service.collection)
        api_collection_fqn = "users_api"
        result = fqn.prefix_entity_for_wildcard_search(APICollection, api_collection_fqn)
        self.assertEqual(result, "*.users_api")

        # Chart (2 slots: service.chart)
        chart_fqn = "revenue_chart"
        result = fqn.prefix_entity_for_wildcard_search(Chart, chart_fqn)
        self.assertEqual(result, "*.revenue_chart")

        # MlModel (2 slots: service.model)
        mlmodel_fqn = "fraud_detection_model"
        result = fqn.prefix_entity_for_wildcard_search(MlModel, mlmodel_fqn)
        self.assertEqual(result, "*.fraud_detection_model")

        # Topic (2 slots: service.topic)
        topic_fqn = "potato"
        result = fqn.prefix_entity_for_wildcard_search(Topic, topic_fqn)
        self.assertEqual(result, "*.potato")

        topic_fqn_full = "kafka.user_events"
        result = fqn.prefix_entity_for_wildcard_search(Topic, topic_fqn_full)
        self.assertEqual(result, "kafka.user_events")

        # SearchIndex (2 slots: service.index)
        search_index_fqn = "product_index"
        result = fqn.prefix_entity_for_wildcard_search(SearchIndex, search_index_fqn)
        self.assertEqual(result, "*.product_index")

        # Tag (2 slots: classification.tag)
        tag_fqn = "Sensitive"
        result = fqn.prefix_entity_for_wildcard_search(Tag, tag_fqn)
        self.assertEqual(result, "*.Sensitive")

        tag_fqn_full = "PII.Sensitive"
        result = fqn.prefix_entity_for_wildcard_search(Tag, tag_fqn_full)
        self.assertEqual(result, "PII.Sensitive")

        # DataModel (2 slots: service.model)
        data_model_fqn = "customer_model"
        result = fqn.prefix_entity_for_wildcard_search(DataModel, data_model_fqn)
        self.assertEqual(result, "*.customer_model")

        # StoredProcedure (4 slots: service.database.schema.procedure)
        stored_proc_fqn = "calculate_revenue"
        result = fqn.prefix_entity_for_wildcard_search(StoredProcedure, stored_proc_fqn)
        self.assertEqual(result, "*.*.*.calculate_revenue")

        stored_proc_fqn_partial = "public.calculate_revenue"
        result = fqn.prefix_entity_for_wildcard_search(StoredProcedure, stored_proc_fqn_partial)
        self.assertEqual(result, "*.*.public.calculate_revenue")

        stored_proc_fqn_full = "oracle.sales_db.public.calculate_revenue"
        result = fqn.prefix_entity_for_wildcard_search(StoredProcedure, stored_proc_fqn_full)
        self.assertEqual(result, "oracle.sales_db.public.calculate_revenue")

        # Pipeline (2 slots: service.pipeline)
        pipeline_fqn = "daily_ingestion"
        result = fqn.prefix_entity_for_wildcard_search(Pipeline, pipeline_fqn)
        self.assertEqual(result, "*.daily_ingestion")

        # Test error cases
        # FQN with too many parts
        with pytest.raises(fqn.FQNBuildingException) as exc:
            fqn.prefix_entity_for_wildcard_search(Table, "service.db.schema.table.extra")
        assert "has too many parts" in str(exc.value)

        # Test unsupported entity type (Column doesn't have slots defined)
        with pytest.raises(fqn.FQNBuildingException) as exc:
            fqn.prefix_entity_for_wildcard_search(Column, "column")
        assert "not supported for wildcard search" in str(exc.value)

    def test_split_table_name_standard(self):
        result = fqn.split_table_name("database.schema.table")
        assert result == {
            "database": "database",
            "database_schema": "schema",
            "table": "table",
        }

    def test_split_table_name_two_parts(self):
        result = fqn.split_table_name("schema.table")
        assert result == {
            "database": None,
            "database_schema": "schema",
            "table": "table",
        }

    def test_split_table_name_one_part(self):
        result = fqn.split_table_name("table")
        assert result == {
            "database": None,
            "database_schema": None,
            "table": "table",
        }

    def test_split_table_name_four_parts(self):
        """BigQuery INFORMATION_SCHEMA tables have 4-part names like
        project.region.INFORMATION_SCHEMA.JOBS_TIMELINE"""
        result = fqn.split_table_name("project.region.INFORMATION_SCHEMA.JOBS_TIMELINE")
        assert result == {
            "database": "region",
            "database_schema": "INFORMATION_SCHEMA",
            "table": "JOBS_TIMELINE",
        }

    def test_split_table_name_five_parts(self):
        result = fqn.split_table_name("a.b.c.d.e")
        assert result == {
            "database": "c",
            "database_schema": "d",
            "table": "e",
        }

    def test_split_table_name_quoted_part_with_dot(self):
        """A dot inside a quoted identifier is part of the name, not a separator.

        Stripping quotes before splitting shifted every part: the database was
        dropped and the quoted name was split across schema and table.
        """
        assert fqn.split_table_name('mydb.public."order.items"') == {
            "database": "mydb",
            "database_schema": "public",
            "table": "order.items",
        }
        assert fqn.split_table_name('"my.db".public.orders') == {
            "database": "my.db",
            "database_schema": "public",
            "table": "orders",
        }
        assert fqn.split_table_name('mydb."my.schema".orders') == {
            "database": "mydb",
            "database_schema": "my.schema",
            "table": "orders",
        }
        assert fqn.split_table_name('"order.items"') == {
            "database": None,
            "database_schema": None,
            "table": "order.items",
        }
        assert fqn.split_table_name('"database"."schema"."table"') == {
            "database": "database",
            "database_schema": "schema",
            "table": "table",
        }
        # Stray/unbalanced quotes are still stripped, as before the fix, even
        # when the stray quote sits before a separator.
        assert fqn.split_table_name('db.sch."tbl') == {
            "database": "db",
            "database_schema": "sch",
            "table": "tbl",
        }
        assert fqn.split_table_name('db."sch.tbl') == {
            "database": "db",
            "database_schema": "sch",
            "table": "tbl",
        }
        assert fqn.split_table_name('"db.sch.tbl') == {
            "database": "db",
            "database_schema": "sch",
            "table": "tbl",
        }
        assert fqn.split_table_name('db."sch."tbl') == {
            "database": "db",
            "database_schema": "sch",
            "table": "tbl",
        }

    def test_split_raw_name_matches_str_split_without_quotes(self):
        """
        The quote-aware split must be a drop-in replacement for `str.split(".")`
        on unquoted input, empty components included.
        """
        for raw in ["db.schema.table", "schema.table", "table", "", "a..b", ".a", "a.", "..", "a.b.c.d.e"]:
            assert fqn.split_raw_name(raw) == raw.split(".")

    def test_split_raw_name_keeps_quoted_components_whole(self):
        """
        A `.` inside a quoted identifier is part of the name, not a separator (issue #31481).
        Quotes are retained so the component can be fed straight back to quote_name.
        """
        assert fqn.split_raw_name('"folder.subfolder".my_view') == ['"folder.subfolder"', "my_view"]
        assert fqn.split_raw_name('db."folder.subfolder".my_view') == ["db", '"folder.subfolder"', "my_view"]
        assert fqn.split_raw_name('"a.b.c.d"') == ['"a.b.c.d"']
        assert fqn.split_raw_name('"a.b"."c.d"') == ['"a.b"', '"c.d"']

    def test_split_raw_name_tolerates_malformed_input(self):
        """Names come from parsed SQL, so unbalanced quotes must not raise."""
        assert fqn.split_raw_name('"unbalanced') == ['"unbalanced']
        assert fqn.split_raw_name('"unbalanced.name') == ['"unbalanced.name']
        assert fqn.split_raw_name('a."b') == ["a", '"b']

    def test_split_raw_name_output_is_quote_name_safe(self):
        """
        The whole point of the quote-aware split: every component it returns must be
        acceptable to quote_name, so downstream FQN building cannot blow up.
        """
        for raw in [
            '"folder.subfolder".my_view',
            'db."folder.subfolder".my_view',
            "db.schema.table",
            '"a.b"."c.d"',
        ]:
            for part in fqn.split_raw_name(raw):
                fqn.quote_name(part)

    def test_dotted_schema_survives_fqn_round_trip(self):
        """
        Regression for Dremio view lineage (issue #31481): the FQN rebuilt from a split
        component must equal the FQN that was ingested, for any folder nesting depth.
        """
        for folders in (["f1"], ["f1", "f2"], ["f1", "f2", "f3"]):
            ingested = fqn._build("svc", "db", ".".join(folders), "vw")
            _, database, schema, table = fqn.split(ingested)
            assert fqn._build("svc", database, schema, table) == ingested
