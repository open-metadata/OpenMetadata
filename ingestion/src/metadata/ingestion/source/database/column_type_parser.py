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
Generic Column Type Parser.
"""

import re
from typing import Any

from sqlalchemy.dialects.postgresql import BYTEA
from sqlalchemy.sql import sqltypes as types
from sqlalchemy.types import TypeEngine

from metadata.generated.schema.entity.data.table import DataType
from metadata.ingestion.source import sqa_types


def create_sqlalchemy_type(name: str):
    # Reflection passes typmod arguments to dialect type constructors, e.g.
    # GEOMETRY("Point", "4326") for geometry(Point,4326) during
    # MetaData.reflect(). These placeholder types carry no state, so accept
    # and ignore whatever the dialect hands over.
    sqlalchemy_type = type(
        name,
        (TypeEngine,),
        {
            "__init__": lambda self, *args, **kwargs: None,
            "__repr__": lambda self: f"{name}()",
        },
    )
    return sqlalchemy_type  # noqa: RET504


NUMERIC_TYPES_SUPPORTING_PRECISION = {
    "DOUBLE",
    "NUMBER",
    "NUMERIC",
    "FLOAT",
    "DECIMAL",
}

# Fixed-point types whose scale defaults to 0 when only a precision is declared, e.g. NUMERIC(19)
EXACT_NUMERIC_TYPES = {"NUMBER", "NUMERIC", "DECIMAL"}


class ColumnTypeParser:
    """
    Column Type Parser Class
    """

    _BRACKETS = {"(": ")", "[": "]", "{": "}", "<": ">"}  # noqa: RUF012

    _COLUMN_TYPE_MAPPING: dict[type[types.TypeEngine], str] = {  # noqa: RUF012
        types.ARRAY: "ARRAY",
        types.Boolean: "BOOLEAN",
        types.CHAR: "CHAR",
        types.CLOB: "CLOB",
        types.Date: "DATE",
        types.DATE: "DATE",
        types.DateTime: "DATETIME",
        types.DATETIME: "DATETIME",
        types.DECIMAL: "DECIMAL",
        types.Enum: "ENUM",
        types.Interval: "INTERVAL",
        types.JSON: "JSON",
        types.LargeBinary: "BYTES",
        types.NullType: "NULL",
        types.Numeric: "INT",
        types.PickleType: "BYTES",
        types.String: "STRING",
        types.Time: "TIME",
        types.TIMESTAMP: "TIMESTAMP",
        types.VARCHAR: "VARCHAR",
        types.BINARY: "BINARY",
        types.INTEGER: "INT",
        types.Integer: "INT",
        types.BigInteger: "BIGINT",
        types.VARBINARY: "VARBINARY",
        # Custom wrapper types enriching SQA type system
        sqa_types.SQAMap: "MAP",
        sqa_types.SQAStruct: "STRUCT",
        BYTEA: "BYTEA",
    }

    _SOURCE_TYPE_TO_OM_TYPE = {  # noqa: RUF012
        "ARRAY": "ARRAY",
        "BIGINT": "BIGINT",
        "BIGNUMERIC": "NUMERIC",
        "BIGSERIAL": "BIGINT",
        "BINARY": "BINARY",
        "BIT": "BIT",
        "BLOB": "BLOB",
        "BOOL": "BOOLEAN",
        "BOOLEAN": "BOOLEAN",
        "BPCHAR": "CHAR",
        "BYTE": "BINARY",
        "BYTEINT": "BYTEINT",
        "BYTES": "BYTES",
        "CHAR": "CHAR",
        "CHARACTER VARYING": "VARCHAR",
        "BINARY VARYING": "VARBINARY",
        "CURSOR": "BINARY",
        "DATE": "DATE",
        "DATEV2": "DATE",
        "DATETIME": "DATETIME",
        "DATETIMEV2": "DATETIME",
        "DATETIME2": "DATETIME",
        "DATETIMEOFFSET": "DATETIME",
        "DECIMAL": "DECIMAL",
        "DOUBLE PRECISION": "DOUBLE",
        "DOUBLE_PRECISION": "DOUBLE",
        "DOUBLE": "DOUBLE",
        "ENUM": "ENUM",
        "FLOAT": "FLOAT",
        "FLOAT4": "FLOAT",
        "FLOAT32": "FLOAT",
        "FLOAT64": "DOUBLE",
        "FLOAT8": "DOUBLE",
        "GEOGRAPHY": "GEOGRAPHY",
        "GEOMETRY": "GEOMETRY",
        "HYPERLOGLOG": "BINARY",
        "IMAGE": "IMAGE",
        "INT": "INT",
        "INT2": "SMALLINT",
        "INT4": "INT",
        "INT8": "BIGINT",
        "INT16": "BIGINT",
        "TUPLE": "TUPLE",
        "SPATIAL": "SPATIAL",
        "INT32": "BIGINT",
        "INT64": "BIGINT",
        "INT128": "BIGINT",
        "INT256": "BIGINT",
        "INTEGER": "INT",
        "UINT": "INT",
        "UINT2": "SMALLINT",
        "UINT4": "INT",
        "UINT8": "BIGINT",
        "UINT16": "BIGINT",
        "UINT32": "BIGINT",
        "UINT64": "BIGINT",
        "UINT128": "BIGINT",
        "UINT256": "BIGINT",
        "INTERVAL DAY TO SECOND": "INTERVAL",
        "INTERVAL YEAR TO MONTH": "INTERVAL",
        "INTERVAL": "INTERVAL",
        "LARGEINT": "LARGEINT",
        "LONG RAW": "BINARY",
        "LONG VARCHAR": "VARCHAR",
        "LONGBLOB": "LONGBLOB",
        "MAP": "MAP",
        "MEDIUMBLOB": "MEDIUMBLOB",
        "MEDIUMINT": "INT",
        "MEDIUMTEXT": "MEDIUMTEXT",
        "MONEY": "MONEY",
        "NCHAR": "CHAR",
        "NTEXT": "NTEXT",
        "NULL": "NULL",
        "NUMBER": "NUMBER",
        "NUMERIC": "NUMERIC",
        "NVARCHAR": "VARCHAR",
        "OBJECT": "JSON",
        "RAW": "BINARY",
        "REAL": "FLOAT",
        "RECORD": "STRUCT",
        "ROWID": "VARCHAR",
        "ROWVERSION": "NUMBER",
        "SET": "SET",
        "SMALLDATETIME": "DATETIME",
        "SMALLINT": "SMALLINT",
        "SMALLMONEY": "NUMBER",
        "SMALLSERIAL": "SMALLINT",
        "SQL_VARIANT": "VARBINARY",
        "STRING": "STRING",
        "STRUCT": "STRUCT",
        "ROW": "STRUCT",
        "TABLE": "BINARY",
        "TEXT": "TEXT",
        "TIME": "TIME",
        "TIMESTAMP WITHOUT TIME ZONE": "TIMESTAMP",
        "TIMESTAMP WITH TIME ZONE": "TIMESTAMP",
        "TIME WITH TIME ZONE": "TIME",
        "TIME WITHOUT TIME ZONE": "TIME",
        "TIMESTAMP": "TIMESTAMP",
        "TIMESTAMPTZ": "TIMESTAMP",
        "TIMESTAMPZ": "TIMESTAMPZ",
        "TIMESTAMP_NTZ": "TIMESTAMP",
        "TIMESTAMP_LTZ": "TIMESTAMP",
        "TIMESTAMP_TZ": "TIMESTAMP",
        "TIMETZ": "TIME",
        "TINYINT": "TINYINT",
        "UNION": "UNION",
        "UROWID": "VARCHAR",
        "VARBINARY": "VARBINARY",
        "VARBYTE": "VARBINARY",
        "VARCHAR": "VARCHAR",
        "VARIANT": "JSON",
        "JSON": "JSON",
        "JSONB": "JSON",
        "UUID": "UUID",
        "POINT": "GEOMETRY",
        "POLYGON": "GEOMETRY",
        "AggregateFunction()": "AGGREGATEFUNCTION",
        "BYTEA": "BYTEA",
        "UNKNOWN": "UNKNOWN",
        # redshift
        "HLLSKETCH": "HLLSKETCH",
        "SUPER": "SUPER",
        # postgres
        "BOX": "GEOMETRY",
        "CIRCLE": "GEOMETRY",
        "LINE": "GEOMETRY",
        "LSEG": "GEOMETRY",
        "PATH": "GEOMETRY",
        "PG_LSN": "PG_LSN",
        "PG_SNAPSHOT": "PG_SNAPSHOT",
        "TSQUERY": "TSQUERY",
        "TXID_SNAPSHOT": "TXID_SNAPSHOT",
        "XML": "XML",
        "TSVECTOR": "TSVECTOR",
        "MACADDR": "MACADDR",
        "MACADDR8": "MACADDR",
        "CIDR": "CIDR",
        "INET": "INET",
        "TSRANGE": "DATETIMERANGE",
        # DB2
        "XMLVARCHAR": "XML",
        "XMLCLOB": "XML",
        "XMLFILE": "XML",
        "TIMESTMP": "TIMESTAMP",
        "LONGVARCHAR": "VARCHAR",
        "GRAPHIC": "CHAR",
        "VARGRAPHIC": "VARCHAR",
        "LONGVARGRAPHIC": "VARCHAR",
        "LONG VARGRAPHIC": "VARCHAR",
        "DBCLOB": "CLOB",
        "DECFLOAT": "DOUBLE",
        "CHARACTER": "CHAR",
        # ORACLE
        "BINARY_DOUBLE": "DOUBLE",
        "BINARY_FLOAT": "FLOAT",
        "XMLTYPE": "XML",
        "BFILE": "BINARY",
        "CLOB": "CLOB",
        "NCLOB": "CLOB",
        "LONG": "LONG",
        # clickhouse
        "LOWCARDINALITY": "LOWCARDINALITY",
        "DATETIME64": "DATETIME",
        "SimpleAggregateFunction()": "AGGREGATEFUNCTION",
        "IPV4": "IPV4",
        "IPV6": "IPV6",
        # Databricks
        "VOID": "NULL",
        # mysql
        "TINYBLOB": "BLOB",
        "LONGTEXT": "TEXT",
        "TINYTEXT": "TEXT",
        "YEAR": "YEAR",
        # Tableau
        "EMPTY": "NULL",
        "I2": "INT",
        "I4": "INT",
        "R4": "FLOAT",
        "R8": "DOUBLE",
        "CY": "NUMERIC",
        "BSTR": "BINARY",
        "IDISPATCH": "BINARY",
        "ERROR": "VARCHAR",
        "IUNKNOWN": "UNKNOWN",
        "UI1": "INT",
        "BYREF": "BINARY",
        "I1": "INT",
        "UI2": "SMALLINT",
        "UI4": "INT",
        "I8": "BIGINT",
        "UI8": "BIGINT",
        "GUID": "BINARY",
        "VECTOR": "BINARY",
        "FILETIME": "BINARY",
        "RESERVED": "BINARY",
        "STR": "STRING",
        "WSTR": "STRING",
        "UDT": "JSON",
        "DBDATE": "DATE",
        "DBTIME": "TIME",
        "DBTIMESTAMP": "TIMESTAMP",
        "HCHAPTER": "VARCHAR",
        "PROPVARIANT": "BINARY",
        "VARNUMERIC": "NUMERIC",
        "WDC_INT": "INT",
        "WDC_FLOAT": "FLOAT",
        "WDC_STRING": "STRING",
        "WDC_DATETIME": "DATETIME",
        "WDC_BOOL": "BOOLEAN",
        "WDC_DATE": "DATE",
        "WDC_GEOMETRY": "GEOMETRY",
        # SAP ERP
        "CLNT": "INT",
        "INT1": "INT",
        "LRAW": "BLOB",
        "UNIT": "CHAR",
        "NUMC": "CHAR",
        "LANG": "CHAR",
        "CUKY": "CHAR",
        "DATS": "DATE",
        "TIMS": "TIME",
        "FLTP": "FLOAT",
        "QUAN": "DECIMAL",
        "DEC": "DECIMAL",
        "CURR": "DECIMAL",
        "STRG": "STRING",
        "RSTR": "STRING",
        # azuresql
        "HIERARCHYID": "HIERARCHYID",
    }

    _COMPLEX_TYPE = re.compile("^(struct|map|array|uniontype)")

    _COMPLEX_KEYWORD = re.compile(r"^(array|map|uniontype|union|struct)\s+<")

    _ELEMENT_KEYWORD = re.compile(r"^([a-z_][a-z0-9_]*)\s+<")

    _FIXED_DECIMAL = re.compile(r"(decimal|numeric)(\(\s*(\d+)\s*(?:,\s*(\d+)\s*)?\))?")

    @staticmethod
    def get_column_type(column_type: Any) -> str:
        for func in [
            ColumnTypeParser.get_column_type_mapping,
            ColumnTypeParser.get_source_type_mapping,
            ColumnTypeParser.get_source_type_contains_brackets,
        ]:
            column_type_result = func(column_type)
            if column_type_result:
                return column_type_result
        return ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE.get("UNKNOWN")

    @staticmethod
    def get_column_type_mapping(column_type: Any) -> str:
        return ColumnTypeParser._COLUMN_TYPE_MAPPING.get(type(column_type), None)

    @staticmethod
    def get_source_type_mapping(column_type: Any) -> str:
        return ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE.get(str(column_type), None)

    @staticmethod
    def get_source_type_contains_brackets(column_type: Any) -> str:
        return ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE.get(
            str(column_type).split("(", maxsplit=1)[0].split("<")[0].upper(), None
        )

    @staticmethod
    def _parse_datatype_string(
        data_type: str,
        **kwargs: Any,  # pylint: disable=unused-argument
    ) -> object | dict[str, object]:
        data_type = data_type.lower().strip()
        # Do not normalize whitespace on the whole expression: a quoted struct
        # field name can contain a tab that the old parser kept, distinct from
        # a space it deleted (`zip<TAB>code` vs `zip code`). Whitespace is
        # normalized only in type parts, after each field name is split from
        # its type below and in _parse_primitive_datatype_string, so spaces
        # inside multi-word type names (double precision, interval day to
        # second) survive to the lookup while child names and FQNs do not
        # change. Preserving spaced child names is a separate change.
        data_type = ColumnTypeParser._COMPLEX_KEYWORD.sub(r"\1<", data_type)
        if data_type.startswith("array<"):
            if data_type[-1] != ">":
                raise ValueError(f"expected '>' found: {data_type}")
            # Drop whitespace between the element keyword and '<' for any
            # keyword (record <...>, row <...>, lowcardinality <...>), as the
            # old parser did by deleting spaces up front; only the leading
            # keyword is touched, never a quoted field name inside.
            element_type = ColumnTypeParser._ELEMENT_KEYWORD.sub(r"\1<", data_type[6:-1].strip())
            arr_data_type = ColumnTypeParser._parse_primitive_datatype_string(element_type)["dataType"]
            children = None
            if arr_data_type == DataType.STRUCT.value:
                struct_parsed = ColumnTypeParser._parse_struct_fields_string(element_type[7:-1])
                # record<>/row<> also map to STRUCT, but the parsed display
                # rewrites the keyword to struct<>; reuse it only for a
                # written struct<> with children, else keep the written form.
                if element_type.startswith("struct<") and struct_parsed["children"]:
                    element_display = ColumnTypeParser._display_from_parse(struct_parsed, element_type)
                else:
                    element_display = ColumnTypeParser._type_display(element_type)
                children = struct_parsed["children"]
            else:
                element_display = ColumnTypeParser._type_display(element_type)
            data_type_string = {
                "dataType": "ARRAY",
                "arrayDataType": arr_data_type,
                "dataTypeDisplay": f"array<{element_display}>",
            }
            if children is not None:
                data_type_string["children"] = children
            return data_type_string
        if data_type.startswith("map<"):
            if data_type[-1] != ">":
                raise ValueError(f"expected '>' found: {data_type}")
            parts = ColumnTypeParser._ignore_brackets_split(data_type[4:-1], ",")
            if len(parts) != 2:
                raise ValueError(
                    "The map type string format is: 'map<key_type,value_type>', " + f"but got: {data_type}"
                )
            display = ",".join(ColumnTypeParser._type_display(part) for part in parts)
            return {"dataType": "MAP", "dataTypeDisplay": f"map<{display}>"}
        if data_type.startswith("uniontype<") or data_type.startswith("union<"):  # noqa: PIE810
            if data_type[-1] != ">":
                raise ValueError(f"'>' should be the last char, but got: {data_type}")
            parts = ColumnTypeParser._ignore_brackets_split(data_type[10:-1], ",")
            temp = []
            for part in parts:
                temp.append(ColumnTypeParser._parse_datatype_string(part))  # noqa: PERF401
            return temp
        if data_type.startswith("struct<"):
            if data_type[-1] != ">":
                raise ValueError(f"expected '>', found: {data_type}")
            return ColumnTypeParser._parse_struct_fields_string(data_type[7:-1])
        if ":" in data_type:
            return ColumnTypeParser._parse_struct_fields_string(data_type)
        return ColumnTypeParser._parse_primitive_datatype_string(data_type)

    @staticmethod
    def _display_from_parse(parsed: object, raw_type: str) -> str:
        """Display for a type that was just parsed, without walking it again.

        Only a complex parse (array</map</struct<, or bare struct fields)
        built a display worth reusing; a primitive parse reports only the OM
        type (varchar(255) and array(int) both lose their written form), so
        its display still comes from normalizing the raw string.
        """
        raw = ColumnTypeParser._COMPLEX_KEYWORD.sub(r"\1<", raw_type.lower().strip())
        if isinstance(parsed, dict) and (
            raw.startswith(("array<", "map<")) or (parsed.get("dataType") == "STRUCT" and parsed.get("children"))
        ):
            return str(parsed["dataTypeDisplay"])
        return ColumnTypeParser._type_display(raw_type)

    @staticmethod
    def _split_name_type(part: str) -> list[str]:
        """Split a `name TYPE` struct field on the separator whitespace.

        A quoted field name can contain spaces (`zip code` int), so split
        after its closing quote; a space inside type parameters
        (decimal(10, 2)) is not the separator either.
        """
        stripped = part.strip()
        if stripped[:1] in ("`", '"') and stripped.find(stripped[0], 1) > 0:
            close = stripped.find(stripped[0], 1)
            return [piece for piece in (stripped[: close + 1], stripped[close + 1 :].strip()) if piece]
        level = 0
        for index, char in enumerate(stripped):
            if char in ColumnTypeParser._BRACKETS:
                level += 1
            elif char in ColumnTypeParser._BRACKETS.values():
                level -= 1
            elif char.isspace() and level == 0:
                return [stripped[:index], stripped[index:].strip()]
        return [stripped]

    @staticmethod
    def _type_display(data_type: str) -> str:
        """Display form of a type string: whitespace normalized in type parts only.

        Struct field names keep their source spacing (a tab stays a tab, a
        space stays a space), so the display can differ from the child names,
        which delete spaces as before.
        """
        data_type = data_type.lower().strip()
        data_type = ColumnTypeParser._COMPLEX_KEYWORD.sub(r"\1<", data_type)
        if data_type.startswith("array<") and data_type.endswith(">"):
            return f"array<{ColumnTypeParser._type_display(data_type[6:-1])}>"
        if data_type.startswith("map<") and data_type.endswith(">"):
            parts = ColumnTypeParser._ignore_brackets_split(data_type[4:-1], ",")
            return f"map<{','.join(ColumnTypeParser._type_display(part) for part in parts)}>"
        if data_type.startswith(("uniontype<", "union<")) and data_type.endswith(">"):
            keyword, _, inner = data_type.partition("<")
            parts = ColumnTypeParser._ignore_brackets_split(inner[:-1], ",")
            return f"{keyword}<{','.join(ColumnTypeParser._type_display(part) for part in parts)}>"
        is_struct = data_type.startswith("struct<") and data_type.endswith(">")
        if is_struct:
            data_type = data_type[7:-1]
            if not data_type.strip():
                return "struct<>"
        # Only a top-level ':' marks bare struct fields; a colon inside
        # parentheses (geometry(point:4326)) belongs to a primitive type.
        try:
            has_top_level_colon = len(ColumnTypeParser._ignore_brackets_split(data_type, ":")) > 1
        except ValueError:
            has_top_level_colon = False
        if is_struct or has_top_level_colon:
            fields = []
            parts = ColumnTypeParser._ignore_brackets_split(data_type, ",", skip_no_child_validation=True)
            while parts and not parts[-1].strip():
                parts.pop()
            for part in parts:
                name_and_type = ColumnTypeParser._ignore_brackets_split(part, ":")
                stripped = part.strip()
                space_split = ColumnTypeParser._split_name_type(part)
                if len(name_and_type) >= 2:
                    field_name = ":".join(name_and_type[:-1]).strip()
                    fields.append(f"{field_name}:{ColumnTypeParser._type_display(name_and_type[-1])}")
                elif (
                    is_struct
                    and len(space_split) == 2
                    # A spaced complex keyword (struct<array <int>>) is an
                    # unnamed type, not a field named "array".
                    and not space_split[1].startswith("<")
                    # An unnamed multi-word type (struct<double precision>,
                    # struct<timestamp(6) without time zone>) is a type, not
                    # a name/type pair; precision can sit mid-type.
                    and re.sub(r"\s+", " ", re.sub(r"\(\s*\d+\s*(?:,\s*\d+\s*)?\)", "", stripped)).strip().upper()
                    not in ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE
                ):
                    # StarRocks/Doris print struct fields as `name TYPE`, and
                    # a struct nested in a map/array value reaches here in
                    # that form (the colonizing helper only rewrites struct
                    # and array bodies). Keep the wrapper and recurse into
                    # the field type instead of dropping struct<> entirely.
                    field_name, field_type = space_split
                    fields.append(f"{field_name}:{ColumnTypeParser._type_display(field_type)}")
                elif is_struct:
                    fields.append(ColumnTypeParser._type_display(part))
                else:
                    fields.append(part.strip())
            return f"struct<{','.join(fields) or 'unknown'}>"
        normalized = re.sub(r"\s+", " ", data_type)
        normalized = re.sub(r"\s+([<,()\[\]{}>])", r"\1", normalized)
        return re.sub(r"([<,(\[{])\s+", r"\1", normalized)

    @staticmethod
    def _parse_struct_fields_string(stuct_type: str) -> dict[str, object]:
        if not stuct_type.strip():
            return {"children": [], "dataTypeDisplay": "struct<unknown>", "dataType": "STRUCT"}
        parts = ColumnTypeParser._ignore_brackets_split(stuct_type, ",", skip_no_child_validation=True)
        # A trailing comma followed by whitespace was accepted before, when
        # spaces were deleted up front; keep accepting it.
        while parts and not parts[-1].strip():
            parts.pop()
        columns = []
        display_fields = []
        for part in parts:
            name_and_type = ColumnTypeParser._ignore_brackets_split(part, ":")
            if len(name_and_type) < 2:
                raise ValueError("expected format is: 'field_name:field_type', " + f"but got: {part}")
            # A field type never contains a top-level ':' (colons only appear inside
            # bracketed types, which the split above protects), so the last segment is
            # the type and everything before it is the field name. Delta column-mapped
            # struct fields carry ':' in the name itself, so rejoin the leading segments.
            field_type_string = name_and_type[-1]
            raw_field_name = ":".join(name_and_type[:-1]).strip()
            field_name = raw_field_name
            if field_name.startswith("`"):
                if field_name[-1] != "`":
                    raise ValueError(f"'`' should be the last char, but got: {stuct_type}")
                field_name = field_name[1:-1]
            # Keep the historical child name: spaces deleted (zip code -> zipcode),
            # so nested child FQNs are unchanged by the multi-word type fix above.
            # Other whitespace is not touched, as before: a tab in a quoted name
            # stays, so `zip<TAB>code` and `zip code` remain distinct children.
            field_name = field_name.replace(" ", "")
            field_type = ColumnTypeParser._parse_datatype_string(field_type_string)
            field_type["name"] = field_name
            columns.append(field_type)
            display_fields.append(
                f"{raw_field_name}:{ColumnTypeParser._display_from_parse(field_type, field_type_string)}"
            )

        return {
            "children": columns,
            "dataTypeDisplay": f"struct<{','.join(display_fields) or 'unknown'}>",
            "dataType": "STRUCT",
        }

    @staticmethod
    def _parse_primitive_datatype_string(  # pylint: disable=too-many-return-statements
        dtype: str,
    ) -> dict[str, object]:
        # A primitive type has no field names, so whitespace can be normalized
        # here: runs collapse to one space (double<TAB>precision -> double
        # precision) and spaces around punctuation are dropped.
        dtype = re.sub(r"\s+", " ", dtype.lower().strip())
        dtype = re.sub(r"\s+([,()\[\]{}<>])", r"\1", dtype)
        dtype = re.sub(r"([,(\[{<])\s+", r"\1", dtype)
        if dtype.upper() in ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE:
            return {
                "dataType": ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE[dtype.upper()],
                "dataTypeDisplay": dtype,
            }
        decimal_match = ColumnTypeParser._FIXED_DECIMAL.match(dtype)
        if decimal_match:
            # The digits of a numeric are its precision and scale, never a character length:
            # dataLength is defined for char/varchar/binary only (entity/data/table.json).
            parsed: dict[str, object] = {
                "dataType": ColumnTypeParser.get_column_type(decimal_match.group(0)),
                "dataTypeDisplay": dtype,
            }
            if decimal_match.group(3) is not None:
                parsed["precision"] = int(decimal_match.group(3))
            # decimal(p) leaves the scale unstated, as SQLAlchemy does for numeric(p).
            if decimal_match.group(4) is not None:
                parsed["scale"] = int(decimal_match.group(4))
            return parsed
        if dtype == "date":
            return {"dataType": "DATE", "dataTypeDisplay": dtype}
        if dtype == "timestamp":
            return {"dataType": "TIMESTAMP", "dataTypeDisplay": dtype}
        data_type = ColumnTypeParser.get_column_type(dtype)
        if not data_type:
            return {"dataType": "NULL", "dataTypeDisplay": dtype}
        data_length = 1
        match = re.match(r".*\(([\w]*)\)", dtype)
        if match:
            try:
                data_length = int(match.groups()[0])
            except ValueError:
                # If conversion fails, keep it as 1 (default)
                data_length = 1
        return {
            "dataType": data_type,
            "dataTypeDisplay": data_type,
            "dataLength": data_length,
        }

    @staticmethod
    def _ignore_brackets_split(string: str, separator: str, skip_no_child_validation: bool = False) -> list[str]:
        parts = []
        buf = ""
        level = 0
        for char in string:
            if char in ColumnTypeParser._BRACKETS:
                level += 1
                buf += char
            elif char in ColumnTypeParser._BRACKETS.values():
                if level == 0:
                    raise ValueError(f"Brackets are not correctly paired: {string}")
                level -= 1
                buf += char
            elif char == separator and level > 0:
                buf += char
            elif char == separator:
                parts.append(buf)
                buf = ""
            else:
                buf += char

        if len(buf) == 0 and not skip_no_child_validation:
            raise ValueError(f"The {separator} cannot be the last char: {string}")
        if buf:
            parts.append(buf)
        return parts

    @staticmethod
    def check_col_precision(datatype: str, col_raw_type: object) -> tuple[str, ...] | None:
        """
        Method retuerns the precision details of column if available
        """
        if datatype and datatype.upper() in NUMERIC_TYPES_SUPPORTING_PRECISION:
            args = re.search(r"\((.*)\)", str(col_raw_type))
            if args and args.group(1):
                args = tuple(re.split(r"\s*,\s*", args.group(1)))
                return args  # noqa: RET504
        return None

    @staticmethod
    def is_primitive_om_type(raw_type: str) -> bool:
        return not ColumnTypeParser._COMPLEX_TYPE.match(raw_type)
