#  Copyright 2025 OpenMetadata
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
Odoo source tests: what the models and fields of an Odoo database become in OpenMetadata
"""

from unittest.mock import MagicMock, patch

import pytest

from metadata.generated.schema.entity.data.table import (
    ConstraintType,
    DataType,
    RelationshipType,
    Table,
    TableType,
)
from metadata.ingestion.source.database.odoo.metadata import (
    OdooSource,
    model_description,
    text_or_none,
)

SERVICE = "odoo_service"
DATABASE = "prod"

CONFIG = {
    "source": {
        "type": "odoo",
        "serviceName": SERVICE,
        "serviceConnection": {
            "config": {
                "type": "Odoo",
                "hostPort": "http://localhost:8069",
                "odooDatabase": DATABASE,
                "username": "admin",
                "password": "secret",
            }
        },
        "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
    },
    "sink": {"type": "metadata-rest", "config": {}},
    "workflowConfig": {
        "openMetadataServerConfig": {
            "hostPort": "http://localhost:8585/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "odoo"},
        }
    },
}

PARTNER_FIELDS = [
    {"name": "id", "ttype": "integer", "required": True, "field_description": "ID", "help": False, "relation": False},
    {
        "name": "name",
        "ttype": "char",
        "required": True,
        "field_description": "Name",
        "help": "Legal name",
        "relation": False,
    },
    {
        "name": "parent_id",
        "ttype": "many2one",
        "required": False,
        "field_description": "Parent",
        "help": False,
        "relation": "res.partner",
    },
    {
        "name": "category_id",
        "ttype": "many2many",
        "required": False,
        "field_description": "Tags",
        "help": False,
        "relation": "res.partner.category",
    },
]


def referred_table(table_name: str, with_id: bool = True) -> MagicMock:
    id_column = MagicMock()
    id_column.name.root = "id"
    id_column.fullyQualifiedName.root = f"{SERVICE}.{DATABASE}.odoo.{table_name}.id"
    table = MagicMock()
    table.columns = [id_column] if with_id else []
    return table


@pytest.fixture
def source():
    metadata = MagicMock()
    with (
        patch.object(OdooSource, "test_connection"),
        patch("metadata.ingestion.source.database.odoo.connection.OdooClient") as client_class,
    ):
        odoo_source = OdooSource.create(CONFIG["source"], metadata)
    odoo_source.client = client_class.return_value
    odoo_source.context.get().__dict__["database_service"] = SERVICE
    odoo_source.context.get().__dict__["database"] = DATABASE
    odoo_source.context.get().__dict__["database_schema"] = "odoo"
    return odoo_source


class TestTextOrNone:
    @pytest.mark.parametrize("empty", [False, None, ""])
    def test_empty_values_become_none(self, empty):
        assert text_or_none(empty) is None

    def test_text_is_kept(self):
        assert text_or_none("Legal name") == "Legal name"


class TestModelDescription:
    def test_docstring_is_dedented_and_trimmed(self):
        info = "\n    Sales orders.\n\n    A quotation that was confirmed.\n    "
        assert model_description(info).root == "Sales orders.\n\nA quotation that was confirmed."

    @pytest.mark.parametrize(
        "info",
        [
            False,
            "",
            "\n    Main super-class for regular database-persisted Odoo models.\n\n    Odoo models are created...\n",
        ],
    )
    def test_missing_and_base_class_docstrings_describe_nothing(self, info):
        assert model_description(info) is None


class TestColumns:
    def test_columns_follow_field_order_and_types(self, source):
        columns = source.get_columns(PARTNER_FIELDS)
        assert [(c.name.root, c.dataType, c.ordinalPosition) for c in columns] == [
            ("id", DataType.INT, 1),
            ("name", DataType.STRING, 2),
            ("parent_id", DataType.INT, 3),
            ("category_id", DataType.ARRAY, 4),
        ]

    def test_to_many_field_declares_its_element_type(self, source):
        assert source.get_columns(PARTNER_FIELDS)[3].arrayDataType == DataType.INT

    def test_odoo_false_description_is_not_ingested(self, source):
        columns = source.get_columns(PARTNER_FIELDS)
        assert columns[0].description is None
        assert columns[1].description.root == "Legal name"

    def test_relation_is_visible_in_the_type_display(self, source):
        assert source.get_columns(PARTNER_FIELDS)[2].dataTypeDisplay == "many2one(res.partner)"

    def test_unknown_odoo_type_is_unknown_not_a_failure(self, source):
        column = source.build_column(1, {"name": "x", "ttype": "future_type"})
        assert column.dataType == DataType.UNKNOWN

    def test_primary_key_requires_an_id_field(self, source):
        assert source.get_primary_key(PARTNER_FIELDS)[0].constraintType == ConstraintType.PRIMARY_KEY
        assert source.get_primary_key([PARTNER_FIELDS[1]]) is None


class TestTables:
    def test_models_become_tables_with_readable_names(self, source):
        source.client.list_models.return_value = iter([{"model": "res.partner", "name": "Contact", "info": False}])
        source.client.list_fields.return_value = iter(PARTNER_FIELDS)
        assert list(source.get_tables_name_and_type()) == [("res.partner", TableType.Regular)]

        request = next(source.yield_table(("res.partner", TableType.Regular))).right
        assert (request.name.root, request.displayName, request.description) == ("res.partner", "Contact", None)

    def test_table_filter_pattern_excludes_models(self, source):
        source.source_config.tableFilterPattern = MagicMock(includes=None, excludes=[r"^ir\..*"])
        source.client.list_models.return_value = iter([{"model": "ir.rule"}, {"model": "res.partner"}])
        assert [name for name, _ in source.get_tables_name_and_type()] == ["res.partner"]

    def test_failed_listing_yields_no_tables_so_nothing_is_marked_deleted(self, source):
        def second_page_fails():
            yield {"model": "res.partner"}
            raise RuntimeError("timeout on page 2")

        source.client.list_models.return_value = second_page_fails()

        assert list(source.get_tables_name_and_type()) == []
        assert len(source.status.failures) == 1

    def test_failure_on_one_table_is_reported_not_raised(self, source):
        source.client.list_fields.side_effect = RuntimeError("boom")
        result = next(source.yield_table(("res.partner", TableType.Regular)))
        assert result.left is not None and "res.partner" in result.left.error


class TestForeignKeys:
    def test_only_many2one_fields_are_queued(self, source):
        source.queue_foreign_keys("res.partner", PARTNER_FIELDS)
        assert [(k.column_name, k.referred_table_name) for k in source.pending_foreign_keys] == [
            ("parent_id", "res.partner")
        ]

    def test_foreign_key_points_at_the_id_column_of_the_referred_table(self, source):
        source.queue_foreign_keys("res.partner", PARTNER_FIELDS)
        source.metadata.get_by_name.return_value = referred_table("res.partner")

        constraint = source.build_foreign_key(source.pending_foreign_keys[0])

        assert constraint.constraintType == ConstraintType.FOREIGN_KEY
        assert constraint.relationshipType == RelationshipType.MANY_TO_ONE
        assert constraint.columns == ["parent_id"]
        assert [ref.root for ref in constraint.referredColumns] == [f"{SERVICE}.{DATABASE}.odoo.res.partner.id"]

    @pytest.mark.parametrize("referred", [None, referred_table("res.partner", with_id=False)])
    def test_foreign_key_is_skipped_when_the_referred_table_is_not_usable(self, source, referred):
        source.queue_foreign_keys("res.partner", PARTNER_FIELDS)
        source.metadata.get_by_name.return_value = referred
        assert source.build_foreign_key(source.pending_foreign_keys[0]) is None

    def test_keys_are_patched_onto_their_table_once_all_tables_exist(self, source):
        source.queue_foreign_keys("res.partner", PARTNER_FIELDS)
        table = Table.model_construct(columns=[], tableConstraints=None)
        source.metadata.get_by_name.side_effect = lambda entity, fqn, fields=None: (
            table if fields else referred_table("res.partner")
        )

        patches = [result.right for result in source.yield_table_constraints()]

        assert len(patches) == 1
        assert patches[0].new_entity.tableConstraints[0].constraintType == ConstraintType.FOREIGN_KEY
        assert table.tableConstraints is None

    def test_no_patch_when_no_key_can_be_resolved(self, source):
        source.queue_foreign_keys("res.partner", PARTNER_FIELDS)
        source.metadata.get_by_name.return_value = None
        assert list(source.yield_table_constraints()) == []
