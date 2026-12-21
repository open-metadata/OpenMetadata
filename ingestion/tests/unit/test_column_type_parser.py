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
Test column type in column_type_parser
"""

import json
import logging
import os
from unittest import TestCase

import pytest
from sqlalchemy import Column, Integer, MetaData, Table
from sqlalchemy.dialects import postgresql
from sqlalchemy.schema import CreateTable

from metadata.generated.schema.entity.data.table import DataType
from metadata.ingestion.source.dashboard.superset.mixin import SupersetSourceMixin
from metadata.ingestion.source.database.column_type_parser import (
    ColumnTypeParser,
    create_sqlalchemy_type,
)
from metadata.utils.datalake.datalake_utils import GenericDataFrameColumnParser

COLUMN_TYPE_PARSE = [
    "array<string>",
    "struct<a:int,b:string>",
    "struct<>",
    "struct<a:struct<b:array<string>,c:bigint>>",
    "struct<a:array<string>>",
    "struct<bigquerytestdatatype51:array<struct<bigquery_test_datatype_511:array<string>>>>",
    "struct<record_1:struct<record_2:struct<record_3:struct<record_4:string>>>>",
    "array<struct<check_datatype:array<string>>>",
    "struct<type:string,provider:array<int>>",
    "s",
    "bigint",
    "double",
    "VARCHAR(16777216)",
    "date",
    "timestamp",
    "array<int>",
    "array<struct<type:string,provider:array<int>>>",
    "array<binary>",
    "map<integer,string>",
    "string",
    "uniontype<int,double,array<string>,struct<a:int,b:string>>",
    "array<array<double>>",
]

COLUMN_TYPE = [
    "ARRAY",
    "BIGINT",
    "BINARY VARYING",
    "CURSOR",
    "DATETIME",
    "DATETIMEOFFSET",
    "GEOGRAPHY",
    "INT2",
    "INT8",
    "INT128",
    "UINT2",
    "LONGBLOB",
    "JSONB",
    "POINT",
    "Random1",
]

EXPTECTED_COLUMN_TYPE = [
    "ARRAY",
    "BIGINT",
    "VARBINARY",
    "BINARY",
    "DATETIME",
    "DATETIME",
    "GEOGRAPHY",
    "SMALLINT",
    "BIGINT",
    "BIGINT",
    "SMALLINT",
    "LONGBLOB",
    "JSON",
    "GEOMETRY",
    "UNKNOWN",
]
root = os.path.dirname(__file__)  # noqa: PTH120


try:
    with open(  # noqa: PTH123
        os.path.join(root, "resources/expected_output_column_parser.json"),  # noqa: PTH118
        encoding="UTF-8",
    ) as f:
        EXPECTED_OUTPUT = json.loads(f.read())["data"]
except Exception as exc:
    logging.error(exc)


class ColumnTypeParseTest(TestCase):
    def test_check_datatype_support(self):
        for index, parse_string in enumerate(COLUMN_TYPE_PARSE):
            parsed_string = ColumnTypeParser._parse_datatype_string(  # pylint: disable=protected-access
                parse_string
            )
            self.assertTrue(
                parsed_string == EXPECTED_OUTPUT[index],
                msg=f"{index}: {parse_string} : {parsed_string}",
            )

    def test_check_column_type(self):
        self.assertEqual(len(COLUMN_TYPE), len(EXPTECTED_COLUMN_TYPE))
        for index, column in enumerate(COLUMN_TYPE):
            column_type = ColumnTypeParser.get_column_type(column_type=column)
            self.assertEqual(EXPTECTED_COLUMN_TYPE[index], column_type)


def test_check_datalake_type():
    import pandas as pd  # pylint: disable=import-outside-toplevel

    assert_col_type_dict = {
        "column1": DataType.INT,
        "column2": DataType.STRING,
        "column3": DataType.BOOLEAN,
        "column4": DataType.FLOAT,
        "column5": DataType.DATETIME,
        "column6": DataType.DATETIME,
        "column7": DataType.INT,
        "column8": DataType.STRING,
        "column9": DataType.STRING,
        "column10": DataType.JSON,
        "column11": DataType.ARRAY,
    }
    df = pd.read_csv(root + "/test_column_type_parser.csv")
    for column_name in df.columns.values.tolist():
        assert assert_col_type_dict.get(column_name) == GenericDataFrameColumnParser.fetch_col_types(df, column_name)


def test_superset_parse_array_data_type():
    """Test the parse_array_data_type method with different input scenarios"""
    col_parse = {"dataType": "ARRAY", "arrayDataType": "STRING"}
    result = SupersetSourceMixin.parse_array_data_type(None, col_parse)
    assert result == DataType.STRING
    col_parse = {"dataType": "ARRAY", "arrayDataType": None}
    result = SupersetSourceMixin.parse_array_data_type(None, col_parse)
    assert result == DataType.UNKNOWN
    col_parse = {"dataType": "STRING", "arrayDataType": None}
    result = SupersetSourceMixin.parse_array_data_type(None, col_parse)
    assert result == None  # noqa: E711


def test_struct_field_name_with_colons():
    """Delta column-mapped struct field names contain ':' -- issue #29996.

    The last top-level ':' separates name from type; the rest belongs to the name.
    """
    parsed = ColumnTypeParser._parse_datatype_string(
        "struct<baselineproportions:1:behavioral_segment_search_for_dm:bigint>"
    )
    children = parsed["children"]

    assert parsed["dataType"] == "STRUCT"
    assert len(children) == 1
    assert children[0]["name"] == "baselineproportions:1:behavioral_segment_search_for_dm"
    assert children[0]["dataType"] == "BIGINT"


def test_struct_field_name_with_colons_backtick_quoted():
    """Databricks may render a colon-path field name backtick-quoted."""
    parsed = ColumnTypeParser._parse_datatype_string("struct<`a:b:c`:bigint>")
    children = parsed["children"]

    assert len(children) == 1
    assert children[0]["name"] == "a:b:c"
    assert children[0]["dataType"] == "BIGINT"


def test_struct_field_name_with_colons_mixed_and_nested():
    """A colon-name field alongside a normal field and a nested struct field."""
    parsed = ColumnTypeParser._parse_datatype_string("struct<a:b:string,plain:int,nested:c:struct<inner:int>>")
    children = parsed["children"]

    assert [child["name"] for child in children] == ["a:b", "plain", "nested:c"]
    assert children[0]["dataType"] == "STRING"
    assert children[1]["dataType"] == "INT"
    assert children[2]["dataType"] == "STRUCT"
    assert children[2]["children"][0]["name"] == "inner"


def test_struct_field_without_colon_still_raises():
    """A field with no ':' at all is still an invalid struct field format."""
    with pytest.raises(ValueError, match="field_name:field_type"):
        ColumnTypeParser._parse_datatype_string("struct<justaname>")


class TestDecimalPrecisionContract:
    """`dataLength` is the length of a char/varchar/binary (entity/data/table.json), so a numeric's
    digits belong in `precision` and `scale`.

    Connectors splat this dict straight into `Column`, so the keys emitted here are the contract
    every one of them depends on - glue, athena, unitycatalog, amundsen, quicksight and superset all
    read it.
    """

    @pytest.mark.parametrize(
        "dtype,precision,scale",
        [
            ("decimal(10,2)", 10, 2),
            ("numeric(38,10)", 38, 10),
            ("decimal(10, 2)", 10, 2),
            ("decimal(10)", 10, None),
            ("decimal", None, None),
        ],
        ids=["decimal", "numeric", "spaced", "precision_only", "bare"],
    )
    def test_precision_and_scale_are_emitted(self, dtype, precision, scale):
        parsed = ColumnTypeParser._parse_datatype_string(dtype)

        assert parsed.get("precision") == precision
        assert parsed.get("scale") == scale

    @pytest.mark.parametrize(
        "dtype",
        ["decimal(10,2)", "numeric(38,10)", "decimal(10)", "decimal"],
    )
    def test_a_numeric_never_reports_a_character_length(self, dtype):
        """Reporting precision as dataLength is what made Glue decimals look like fixed-width text."""
        assert "dataLength" not in ColumnTypeParser._parse_datatype_string(dtype)

    @pytest.mark.parametrize("dtype,length", [("varchar(50)", 50), ("char(10)", 10)])
    def test_character_length_is_unaffected(self, dtype, length):
        parsed = ColumnTypeParser._parse_datatype_string(dtype)

        assert parsed["dataLength"] == length
        assert "precision" not in parsed

    def test_the_display_string_is_preserved(self):
        assert ColumnTypeParser._parse_datatype_string("decimal(10,2)")["dataTypeDisplay"] == "decimal(10,2)"

    def test_a_nested_decimal_child_carries_precision(self):
        child = ColumnTypeParser._parse_datatype_string("struct<amount:decimal(10,2)>")["children"][0]

        assert (child["precision"], child["scale"]) == (10, 2)
        assert "dataLength" not in child

    def test_an_array_of_decimal_is_unchanged(self):
        parsed = ColumnTypeParser._parse_datatype_string("array<decimal(10,2)>")

        assert parsed["dataType"] == "ARRAY"
        assert parsed["arrayDataType"] == "DECIMAL"


@pytest.mark.parametrize(
    "type_string,expected,expected_children",
    [
        ("double precision", "DOUBLE", None),
        ("character varying(255)", "VARCHAR", None),
        ("timestamp with time zone", "TIMESTAMP", None),
        ("timestamp(6) with time zone", "TIMESTAMP", None),
        ("interval day to second", "INTERVAL", None),
        ("array<interval year to month>", "ARRAY", None),
        ("struct<field1:interval day to second>", "STRUCT", [("field1", "INTERVAL")]),
        (
            "struct<a:double precision,b:character varying(10)>",
            "STRUCT",
            [("a", "DOUBLE"), ("b", "VARCHAR")],
        ),
        ("long vargraphic", "VARCHAR", None),
        ("double\tprecision", "DOUBLE", None),
    ],
)
def test_multiword_type_names_are_not_unknown(type_string, expected, expected_children):
    parsed = ColumnTypeParser._parse_datatype_string(type_string)
    assert parsed["dataType"] == expected
    if type_string.startswith("array<"):
        assert parsed["arrayDataType"] == "INTERVAL"
    if expected_children is not None:
        assert [(child["name"], child["dataType"]) for child in parsed["children"]] == expected_children


def test_multiword_struct_children_exact_types_and_unchanged_child_names():
    parsed = ColumnTypeParser._parse_datatype_string(
        "struct<first name:double precision,code:character varying(10),at:timestamp with time zone>"
    )
    assert [(c["name"], c["dataType"]) for c in parsed["children"]] == [
        ("firstname", "DOUBLE"),
        ("code", "VARCHAR"),
        ("at", "TIMESTAMP"),
    ]
    assert parsed["children"][1]["dataLength"] == 10


@pytest.mark.parametrize(
    "type_string,expected",
    [
        ("struct<a : int, b : string>", "STRUCT"),
        ("map<string, double precision>", "MAP"),
        ("decimal (10, 2)", "DECIMAL"),
        ("array< int >", "ARRAY"),
    ],
)
def test_spaced_type_strings_keep_old_results(type_string, expected):
    assert ColumnTypeParser._parse_datatype_string(type_string)["dataType"] == expected


def test_create_sqlalchemy_type_repr_ignores_reflection_arguments():
    """MetaData.reflect passes typmod args, e.g. GEOMETRY("Point", "4326") for
    geometry(Point,4326); the placeholder type must accept and ignore them (#40870).
    """
    geometry = create_sqlalchemy_type("GEOMETRY")

    assert repr(geometry()) == "GEOMETRY()"
    assert repr(geometry("Point", "4326")) == "GEOMETRY()"
    assert repr(geometry("Point", "4326", collation="default")) == "GEOMETRY()"


def test_create_sqlalchemy_type_reflects_geometry_with_typmod():
    geometry = create_sqlalchemy_type("GEOMETRY")
    dialect = postgresql.dialect()
    dialect.ischema_names = {**dialect.ischema_names, "geometry": geometry}

    reflected = dialect._reflect_type(  # pylint: disable=protected-access
        format_type="geometry(Point,4326)",
        domains={},
        enums={},
        type_description="column b.g",
        collation="C",
    )

    assert isinstance(reflected, geometry)


def test_create_sqlalchemy_type_reflects_geometry_array_with_typmod():
    geometry = create_sqlalchemy_type("GEOMETRY")
    dialect = postgresql.dialect()
    dialect.ischema_names = {**dialect.ischema_names, "geometry": geometry}

    reflected = dialect._reflect_type(  # pylint: disable=protected-access
        format_type="geometry(Point,4326)[]",
        domains={},
        enums={},
        type_description="column b.g",
        collation=None,
    )

    assert isinstance(reflected.item_type, geometry)


def test_create_sqlalchemy_type_renders_in_ddl():
    geometry = create_sqlalchemy_type("GEOMETRY")
    table = Table(
        "b",
        MetaData(),
        Column("id", Integer),
        Column("g", geometry("Point", "4326")),
        schema="public",
    )

    assert "g GEOMETRY" in str(CreateTable(table))


def test_struct_child_names_keep_old_space_stripping():
    # Split scope: only the type lookup keeps spaces. Child names (and so
    # nested FQNs) stay exactly as before this fix, nested and in arrays.
    parsed = ColumnTypeParser._parse_datatype_string(
        "struct<zip code:varchar,outer field:struct<inner field:double precision>>"
    )
    assert [(c["name"], c["dataType"]) for c in parsed["children"]] == [
        ("zipcode", "VARCHAR"),
        ("outerfield", "STRUCT"),
    ]
    nested = parsed["children"][1]["children"]
    assert [(c["name"], c["dataType"]) for c in nested] == [("innerfield", "DOUBLE")]

    array_parsed = ColumnTypeParser._parse_datatype_string("array<struct<zip code:int>>")
    assert [(c["name"], c["dataType"]) for c in array_parsed["children"]] == [("zipcode", "INT")]

    quoted = ColumnTypeParser._parse_datatype_string("struct<`zip code`:int>")
    assert quoted["children"][0]["name"] == "zipcode"

    # The display string keeps the source spacing even though child names do not.
    assert parsed["dataTypeDisplay"] == ("struct<zip code:varchar,outer field:struct<inner field:double precision>>")

    array_multiword = ColumnTypeParser._parse_datatype_string(
        "array<struct<zip code:double precision,at:interval day to second>>"
    )
    assert [(c["name"], c["dataType"]) for c in array_multiword["children"]] == [
        ("zipcode", "DOUBLE"),
        ("at", "INTERVAL"),
    ]

    spaced = ColumnTypeParser._parse_datatype_string("struct<a : int, b : string>")
    assert [c["name"] for c in spaced["children"]] == ["a", "b"]


def test_tab_in_quoted_struct_field_name_stays_distinct_from_space():
    # Whitespace is normalized only in the type part, after each field name is
    # split from its type. The old parser deleted spaces from names but kept
    # tabs, so these two quoted fields stayed distinct; collapsing every
    # whitespace run on the whole expression first would emit zipcode twice.
    parsed = ColumnTypeParser._parse_datatype_string("struct<`zip\tcode`:int,`zip code`:double\tprecision>")
    assert [(c["name"], c["dataType"]) for c in parsed["children"]] == [
        ("zip\tcode", "INT"),
        ("zipcode", "DOUBLE"),
    ]
    assert parsed["dataTypeDisplay"] == "struct<`zip\tcode`:int,`zip code`:double precision>"

    array_parsed = ColumnTypeParser._parse_datatype_string("array<struct<`zip\tcode`:int,`zip code`:int>>")
    assert [c["name"] for c in array_parsed["children"]] == ["zip\tcode", "zipcode"]
    assert array_parsed["dataTypeDisplay"] == "array<struct<`zip\tcode`:int,`zip code`:int>>"

    nested = ColumnTypeParser._parse_datatype_string("struct<outer:struct<`zip\tcode`:int,`zip code`:int>>")
    assert [c["name"] for c in nested["children"][0]["children"]] == ["zip\tcode", "zipcode"]

    assert ColumnTypeParser._parse_datatype_string("double\tprecision")["dataType"] == "DOUBLE"

    # A trailing comma followed by whitespace was accepted when spaces were
    # deleted up front, and stays accepted.
    trailing = ColumnTypeParser._parse_datatype_string("struct<a:int, >")
    assert [c["name"] for c in trailing["children"]] == ["a"]


def test_nested_display_keeps_written_primitive_forms():
    # Child displays come from the parse itself; primitive lengths, an empty
    # nested struct, and parenthesis-style array/map still display as written
    # rather than as their OM type.
    parsed = ColumnTypeParser._parse_datatype_string(
        "struct<a:struct<b:varchar(255)>,c:array<struct<d:varchar(32)>>,e:struct<>,f:array(int),g:map(varchar,int)>"
    )
    assert parsed["dataTypeDisplay"] == (
        "struct<a:struct<b:varchar(255)>,c:array<struct<d:varchar(32)>>,e:struct<>,f:array(int),g:map(varchar,int)>"
    )


def test_nested_struct_in_name_type_form_keeps_wrapper():
    # StarRocks/Doris print struct fields as `name TYPE`; a struct nested in
    # a map value reaches the display builder in that form, and its
    # struct<> wrapper must survive (full display string asserted).
    parsed = ColumnTypeParser._parse_datatype_string("struct<a:map<varchar(10),struct<b int,c int>>>")
    assert parsed["children"][0]["dataTypeDisplay"] == "map<varchar(10),struct<b:int,c:int>>"
    assert parsed["dataTypeDisplay"] == "struct<a:map<varchar(10),struct<b:int,c:int>>>"

    # The same wrapper loss applied to array/union elements and to a
    # top-level name-TYPE struct; a known unnamed multi-word type stays unnamed.
    assert ColumnTypeParser._type_display("array<struct<b int,c int>>") == "array<struct<b:int,c:int>>"
    assert ColumnTypeParser._type_display("union<struct<b int>,int>") == "union<struct<b:int>,int>"
    assert ColumnTypeParser._type_display("struct<b int,c double precision>") == ("struct<b:int,c:double precision>")
    assert ColumnTypeParser._type_display("struct<int,double precision>") == "struct<int,double precision>"
    assert ColumnTypeParser._type_display("struct<a map<varchar(10),struct<b int>>,c:int>") == (
        "struct<a:map<varchar(10),struct<b:int>>,c:int>"
    )
    # A quoted field name keeps its spaces; only the name/type split colonizes.
    assert ColumnTypeParser._type_display("struct<`zip code` int>") == "struct<`zip code`:int>"
    # Unnamed types with mid-type precision or a spaced complex keyword are
    # types, not name/type pairs.
    assert ColumnTypeParser._type_display("struct<timestamp(6) without time zone>") == (
        "struct<timestamp(6) without time zone>"
    )
    assert ColumnTypeParser._type_display("struct<array <int>>") == "struct<array<int>>"
    assert ColumnTypeParser._type_display("struct<struct <b int>>") == "struct<struct<b:int>>"
    # A space inside type parameters is not the name/type separator.
    assert ColumnTypeParser._type_display("struct<decimal(10, 2)>") == "struct<decimal(10,2)>"
    assert ColumnTypeParser._type_display("struct<enum('a', 'b')>") == "struct<enum('a','b')>"


def test_array_of_record_and_row_keep_written_keyword():
    # record<>/row<> elements map to STRUCT, but their display keeps the
    # written keyword instead of being rewritten to struct<>.
    record = ColumnTypeParser._parse_datatype_string("array<record<a:int>>")
    assert record["arrayDataType"] == "STRUCT"
    assert record["dataTypeDisplay"] == "array<record<a:int>>"
    assert [(c["name"], c["dataType"]) for c in record["children"]] == [("a", "INT")]

    # Only the type and display are pinned for row<>: its children slicing
    # predates this change and is unchanged here.
    row = ColumnTypeParser._parse_datatype_string("array<row<abc:int,d:int>>")
    assert row["arrayDataType"] == "STRUCT"
    assert row["dataTypeDisplay"] == "array<row<abc:int,d:int>>"

    assert ColumnTypeParser._parse_datatype_string("array<struct<>>")["dataTypeDisplay"] == "array<struct<>>"

    nested = ColumnTypeParser._parse_datatype_string("struct<a:array<record<b:int>>>")
    assert nested["dataTypeDisplay"] == "struct<a:array<record<b:int>>>"


def test_space_before_angle_bracket_still_resolves_element_type():
    # A space before < used to be deleted up front; the element type must
    # still resolve instead of coming out UNKNOWN with no children.
    record = ColumnTypeParser._parse_datatype_string("array<record <a:int>>")
    assert record["arrayDataType"] == "STRUCT"
    assert record["dataTypeDisplay"] == "array<record<a:int>>"
    assert [(c["name"], c["dataType"]) for c in record["children"]] == [("a", "INT")]

    row = ColumnTypeParser._parse_datatype_string("array<row <abc:int,d:int>>")
    assert row["arrayDataType"] == "STRUCT"
    assert row["dataTypeDisplay"] == "array<row<abc:int,d:int>>"

    low_cardinality = ColumnTypeParser._parse_datatype_string("array<lowcardinality <string>>")
    assert low_cardinality["arrayDataType"] == "LOWCARDINALITY"
    assert low_cardinality["dataTypeDisplay"] == "array<lowcardinality<string>>"

    assert ColumnTypeParser._parse_datatype_string("lowcardinality <string>")["dataType"] == "LOWCARDINALITY"
