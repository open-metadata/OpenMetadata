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
"""Filter decisions in the database topology: no search lookups to decide, each exclusion reported once."""

from unittest.mock import MagicMock, patch

import pytest

from metadata.generated.schema.entity.data.table import TableType
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.source.database.common_db_source import CommonDbSourceService, TableNameAndType
from metadata.ingestion.source.database.common_nosql_source import CommonNoSQLSource
from metadata.ingestion.source.database.common_nosql_source import TableNameAndType as CollectionNameAndType
from metadata.ingestion.source.database.database_service import DatabaseServiceSource

SEARCH = "metadata.utils.fqn.search_table_from_es"
EXCLUDE_SKIP = FilterPattern(excludes=[".*skip.*"])


def _source(**source_config) -> MagicMock:
    source = MagicMock()
    source.source_config = MagicMock(useFqnForFiltering=False, **source_config)
    context = source.context.get.return_value
    context.database_service = "svc"
    context.database = "db"
    context.database_schema = "sch"
    return source


@pytest.mark.parametrize("use_fqn", [False, True])
def test_views_are_filtered_without_a_search_lookup(use_fqn):
    source = _source(includeTables=False, includeViews=True, tableFilterPattern=EXCLUDE_SKIP)
    source.source_config.useFqnForFiltering = use_fqn
    source.query_view_names_and_types.return_value = [
        TableNameAndType(name="keep_view", type_=TableType.View),
        TableNameAndType(name="skip_view", type_=TableType.View),
    ]
    source.standardize_table_name.side_effect = lambda _schema, name: name

    with patch(SEARCH) as search:
        kept = list(CommonDbSourceService.get_tables_name_and_type(source))

    search.assert_not_called()
    assert kept == [("keep_view", TableType.View)]
    source.status.filter.assert_called_once_with("svc.db.sch.skip_view", "Table Filtered Out")


def test_nosql_collections_are_filtered_without_a_search_lookup():
    source = _source(includeTables=True, includeViews=False, tableFilterPattern=EXCLUDE_SKIP)
    source.query_table_names_and_types.return_value = [
        CollectionNameAndType(name="keep_coll"),
        CollectionNameAndType(name="skip_coll"),
    ]

    with patch(SEARCH) as search:
        kept = list(CommonNoSQLSource.get_tables_name_and_type(source))

    search.assert_not_called()
    assert kept == [("keep_coll", TableType.Regular)]


def test_nosql_mark_deleted_listing_does_not_report_excluded_schemas_again():
    source = _source(schemaFilterPattern=EXCLUDE_SKIP)
    source.get_schema_name_list.return_value = ["keep_db", "skip_db"]
    source.get_database_schema_names = CommonNoSQLSource.get_database_schema_names.__get__(source)
    source.get_raw_database_schema_names = CommonNoSQLSource.get_raw_database_schema_names.__get__(source)

    kept = list(DatabaseServiceSource._get_filtered_schema_names(source, add_to_status=False))

    assert kept == ["keep_db"]
    source.status.filter.assert_not_called()


def test_nosql_ingestion_still_reports_each_excluded_schema():
    source = _source(schemaFilterPattern=EXCLUDE_SKIP)
    source.get_schema_name_list.return_value = ["keep_db", "skip_db"]

    assert list(CommonNoSQLSource.get_database_schema_names(source)) == ["keep_db"]
    source.status.filter.assert_called_once_with("svc.db.skip_db", "Schema Filtered Out")


def test_mark_deleted_databases_does_not_report_excluded_databases_again():
    source = _source(markDeletedDatabases=True, databaseFilterPattern=EXCLUDE_SKIP)
    source.get_database_names_raw.return_value = ["keep_db", "skip_db"]
    source.database_entity_source_state = {"svc.keep_db"}
    source._get_filtered_database_names = DatabaseServiceSource._get_filtered_database_names.__get__(source)

    with patch(
        "metadata.ingestion.source.database.database_service.delete_entity_from_source", return_value=iter(())
    ) as delete:
        list(DatabaseServiceSource.mark_databases_as_deleted(source))

    source.status.filter.assert_not_called()
    # The seen-set is unchanged: the processed databases plus every filtered-in one.
    assert delete.call_args.kwargs["entity_source_state"] == {"svc.keep_db"}
