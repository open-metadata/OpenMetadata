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
Generic call to handle table columns for sql connectors.
"""

import re
import traceback

from sqlalchemy.engine.reflection import Inspector
from sqlalchemy.exc import NoSuchTableError

from metadata.generated.schema.entity.data.table import (
    Column,
    ColumnName,
    Constraint,
    ConstraintType,
    DataType,
    TableConstraint,
    TableType,
)
from metadata.ingestion.source.database.column_type_parser import EXACT_NUMERIC_TYPES, ColumnTypeParser
from metadata.ingestion.source.database.json_schema_extractor import (
    infer_json_schema_from_sample,
)
from metadata.utils.helpers import clean_up_starting_ending_double_quotes_in_string
from metadata.utils.logger import ingestion_logger
from metadata.utils.schema_inference import InferenceLimits, InferenceReport

logger = ingestion_logger()

JSON_COLUMN_TYPES = {
    DataType.JSON.value,
    "JSON",
    "JSONB",
    "VARIANT",
    "OBJECT",
}

STRING_COLUMN_TYPES = {
    DataType.STRING.value,
    "STRING",
    "VARCHAR",
    "TEXT",
}

DEFAULT_JSON_SCHEMA_SAMPLE_SIZE = 10


class SqlColumnHandlerMixin:
    """
    Mixin class to handle sql source columns
    """

    def fetch_column_tags(  # pylint: disable=unused-argument
        self, column: dict, col_obj: Column
    ) -> None:
        if self.source_config.includeTags:
            logger.info("Fetching tags not implemented for this connector")
            self.source_config.includeTags = False

    def process_additional_table_constraints(self, column: dict, table_constraints: list[TableConstraint]) -> None:
        """
        By Default there are no additional table constraints
        """

    @staticmethod
    def _filter_invalid_constraints(
        table_columns: list[Column] | None,
        table_constraints: list[TableConstraint | None] | None,
    ) -> list[TableConstraint]:
        """
        Remove constraints referencing columns not present in the processed
        column list.  This can happen when hidden system columns (e.g.
        Redshift AUTO-distribution columns) are returned by the catalog but
        fail to be processed into Column objects.  Constraints without any
        column references are also filtered to avoid server-side NPE during
        validation.
        """
        if not table_constraints:
            return []
        if not table_columns:
            return []
        column_names_lower = {col.name.root.lower() for col in table_columns}
        valid = []
        for constraint in table_constraints:
            if constraint is None:
                continue
            if not constraint.columns:
                logger.warning(
                    "Filtering out table constraint %s: missing or empty columns",
                    constraint.constraintType.name,
                )
            elif all(c.lower() in column_names_lower for c in constraint.columns):
                valid.append(constraint)
            else:
                logger.warning(
                    "Filtering out table constraint %s: references columns %s not found in processed columns",
                    constraint.constraintType.name,
                    [c for c in constraint.columns if c.lower() not in column_names_lower],
                )
        return valid

    def _get_display_datatype(
        self,
        data_type_display: str,
        col_type: str,
        col_data_length: str,
        arr_data_type: str,
        precision: tuple[str, ...] | None,
    ) -> str:
        if precision:
            if len(precision) == 1:
                return data_type_display if data_type_display else f"{col_type}({precision[0]})"
            return data_type_display if data_type_display else f"{col_type}({precision[0]},{precision[1]})"
        data_type_display = (
            f"{data_type_display}"
            if data_type_display
            else f"{col_type}({col_data_length})"
            if col_data_length
            else col_type
        )
        if col_type == "ARRAY":
            if arr_data_type is None:
                arr_data_type = DataType.UNKNOWN.value
            data_type_display = f"array<{arr_data_type}>"
        return data_type_display

    def _process_col_type(self, column: dict, schema: str) -> tuple:
        data_type_display = None
        arr_data_type = None
        parsed_string = None
        if column.get("system_data_type") and column.get("is_complex"):
            column["system_data_type"] = self.clean_raw_data_type(column["system_data_type"])
            if not column["system_data_type"].startswith(schema):
                parsed_string = ColumnTypeParser._parse_datatype_string(  # pylint: disable=protected-access
                    column["system_data_type"]
                )
                parsed_string["name"] = column["name"]
        else:
            col_type = ColumnTypeParser.get_column_type(column["type"])
            # For arrays, we'll get the item type if possible, or parse the string representation of the column
            # if SQLAlchemy does not provide any further information
            if col_type == "ARRAY" and getattr(column["type"], "item_type", None):
                arr_data_type = ColumnTypeParser.get_column_type(column["type"].item_type)
            if col_type == "ARRAY" and re.match(r"(?:\w*)(?:\()(\w*)(?:.*)", str(column["type"])):
                arr_data_type = re.match(r"(?:\w*)(?:[(]*)(\w*)(?:.*)", str(column["type"])).groups()
                if isinstance(arr_data_type, (list, tuple)):
                    arr_data_type = ColumnTypeParser.get_column_type(arr_data_type[0])
                data_type_display = column["type"]
            if col_type == DataType.ARRAY.value and not arr_data_type:
                arr_data_type = DataType.UNKNOWN.value
            data_type_display = data_type_display or column.get("display_type")
        return data_type_display, arr_data_type, parsed_string

    @staticmethod
    def _get_columns_with_constraints(
        schema_name: str, table_name: str, inspector: Inspector
    ) -> tuple[list, list, list]:
        try:
            unique_constraints = inspector.get_unique_constraints(table_name, schema_name)
        except NotImplementedError:
            logger.debug(
                f"Cannot obtain unique constraints for table [{schema_name}.{table_name}]: NotImplementedError"
            )
            unique_constraints = []
        try:
            foreign_constraints = inspector.get_foreign_keys(table_name, schema_name)
        except NotImplementedError:
            logger.debug(
                f"Cannot obtain foreign constraints for table [{schema_name}.{table_name}]: NotImplementedError"
            )
            foreign_constraints = []
        try:
            pk_constraints = inspector.get_pk_constraint(table_name, schema_name)
        except (NotImplementedError, KeyError, NoSuchTableError):
            logger.debug(
                f"Cannot obtain primary key constraints for table [{schema_name}.{table_name}]: NotImplementedError"
            )
            pk_constraints = {}

        pk_columns = (pk_constraints.get("constrained_columns") if pk_constraints else None) or []

        foreign_columns = []
        for foreign_constraint in foreign_constraints:
            if len(foreign_constraint) > 0 and foreign_constraint.get("constrained_columns"):
                foreign_constraint.update(
                    {
                        "constrained_columns": [
                            clean_up_starting_ending_double_quotes_in_string(column)
                            for column in foreign_constraint.get("constrained_columns")
                        ],
                        "referred_columns": [
                            clean_up_starting_ending_double_quotes_in_string(column)
                            for column in foreign_constraint.get("referred_columns")
                        ],
                    }
                )
                foreign_columns.append(foreign_constraint)

        unique_columns = []
        for constraint in unique_constraints:
            if constraint.get("column_names"):
                unique_columns.append(  # noqa: PERF401
                    [
                        clean_up_starting_ending_double_quotes_in_string(column)
                        for column in constraint.get("column_names")
                    ]
                )

        pk_columns = [
            clean_up_starting_ending_double_quotes_in_string(pk_column)
            for pk_column in pk_columns  # pyright: ignore[reportOptionalIterable]
        ]

        return pk_columns, unique_columns, foreign_columns

    def _process_complex_col_type(self, parsed_string: dict, column: dict) -> Column:
        parsed_string["dataLength"] = self._check_col_length(parsed_string["dataType"], column["type"])
        parsed_string["description"] = column.get("comment")
        if column["system_data_type"] == "array":
            array_data_type_display = (
                repr(column["type"]).replace("(", "<").replace(")", ">").replace("=", ":").replace("<>", "").lower()
            )
            parsed_string["dataTypeDisplay"] = f"{array_data_type_display}"
            parsed_string["arrayDataType"] = ColumnTypeParser._parse_primitive_datatype_string(  # pylint: disable=protected-access
                array_data_type_display[6:-1]
            )["dataType"]
        return Column(**parsed_string)

    def _get_columns_internal(
        self,
        schema_name: str,
        table_name: str,
        db_name: str,
        inspector: Inspector,
        table_type: TableType = None,
    ):
        """
        Get columns list
        """

        return inspector.get_columns(table_name, schema_name, table_type=table_type, db_name=db_name)

    def get_columns_and_constraints(  # pylint: disable=too-many-locals
        self,
        schema_name: str,
        table_name: str,
        db_name: str,
        inspector: Inspector,
        table_type: TableType = None,
    ) -> tuple[list[Column] | None, list[TableConstraint] | None, list[dict] | None]:
        """
        Get columns types and constraints information
        """

        table_constraints = []

        # Get inspector information:
        (
            pk_columns,
            unique_columns,
            foreign_columns,
        ) = self._get_columns_with_constraints(schema_name, table_name, inspector)

        column_level_unique_constraints = set()
        for col in unique_columns:
            if len(col) == 1:
                column_level_unique_constraints.add(col[0])
            else:  # noqa: PLR5501
                if not any(
                    tc.constraintType == ConstraintType.UNIQUE and tc.columns == col for tc in table_constraints
                ):
                    table_constraints.append(
                        TableConstraint(
                            constraintType=ConstraintType.UNIQUE,
                            columns=col,
                        )
                    )
        if len(pk_columns) > 1:
            table_constraints.append(
                TableConstraint(
                    constraintType=ConstraintType.PRIMARY_KEY,
                    columns=pk_columns,
                )
            )

        table_columns = []

        try:
            columns = self._get_columns_internal(schema_name, table_name, db_name, inspector, table_type)
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(
                f"Unexpected exception getting columns for table [{table_name}] "
                f"(schema: '{schema_name}', db: '{db_name}'): {exc}"
            )
            columns = []

        def process_column(column: dict):
            (
                data_type_display,
                arr_data_type,
                parsed_string,
            ) = self._process_col_type(column, schema_name)
            self.process_additional_table_constraints(column=column, table_constraints=table_constraints)
            if parsed_string is None:
                col_type = ColumnTypeParser.get_column_type(column["type"])
                col_constraint = self._get_column_constraints(column, pk_columns, column_level_unique_constraints)
                col_data_length = self._check_col_length(col_type, column["type"])
                precision = ColumnTypeParser.check_col_precision(col_type, column["type"])
                if col_type is None:
                    col_type = DataType.UNKNOWN.name
                    data_type_display = col_type.lower()
                    logger.warning(f"Unknown type {repr(column['type'])}: {column['name']}")  # noqa: RUF010
                data_type_display = self._get_display_datatype(
                    data_type_display,
                    col_type,
                    col_data_length,
                    arr_data_type,
                    precision,
                )
                col_data_length = 1 if col_data_length is None else col_data_length

                om_column = Column(
                    name=ColumnName(
                        root=(
                            column["name"]
                            # Passing whitespace if column name is an empty string
                            # since pydantic doesn't accept empty string
                            if column["name"]
                            else " "
                        )
                    ),
                    description=column.get("comment"),
                    dataType=col_type,
                    dataTypeDisplay=column.get("system_data_type", data_type_display),
                    dataLength=col_data_length,
                    constraint=col_constraint,
                    arrayDataType=arr_data_type,
                    ordinalPosition=column.get("ordinalPosition") or column.get("ordinal_position"),
                )
                if precision:
                    # Precision and scale must be integer values
                    om_column.precision = int(precision[0])
                    if len(precision) > 1:
                        om_column.scale = int(precision[1])
                    elif col_type in EXACT_NUMERIC_TYPES:
                        # NUMERIC(p) means NUMERIC(p, 0) (SQL standard, BigQuery); FLOAT(p)/DOUBLE(p) have no scale
                        om_column.scale = 0
            else:
                om_column = self._process_complex_col_type(column=column, parsed_string=parsed_string)
                om_column.constraint = self._get_column_constraints(column, pk_columns, column_level_unique_constraints)

                if column.get("children"):
                    # Prioritize source-provided children for column processing.
                    # If 'children' are directly provided in the source metadata,
                    # process and assign them to the output column, overriding any derived children.
                    # Currently, this is only used for BigQuery.
                    om_column.children = [process_column(children) for children in column.get("children")]
            om_column.tags = self.get_column_tag_labels(table_name=table_name, column=column)
            return om_column

        for column in columns:
            try:
                om_column = process_column(column)
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Unexpected exception processing column [{column}]: {exc}")
                continue
            table_columns.append(om_column)

        table_constraints = self._filter_invalid_constraints(table_columns, table_constraints)

        self._extract_json_schema_for_columns(
            table_columns=table_columns,
            schema_name=schema_name,
            table_name=table_name,
        )

        return table_columns, table_constraints, foreign_columns

    @staticmethod
    def _check_col_length(datatype: str, col_raw_type: object):
        if datatype and datatype.upper() in {"CHAR", "VARCHAR", "BINARY", "VARBINARY"}:
            try:
                return col_raw_type.length if col_raw_type.length else 1
            except AttributeError:
                return 1
            return 1
        return None

    @staticmethod
    def _get_column_constraints(column, pk_columns, unique_columns) -> Constraint | None:
        """
        Prepare column constraints for the Table Entity
        """
        constraint = None
        if column["nullable"]:
            constraint = Constraint.NULL
        elif not column["nullable"]:
            constraint = Constraint.NOT_NULL

        if column["name"] in pk_columns:
            if len(pk_columns) > 1:
                return None
            constraint = Constraint.PRIMARY_KEY
        elif column["name"] in unique_columns:
            constraint = Constraint.UNIQUE if column["nullable"] else Constraint.NOT_NULL_UNIQUE
        return constraint

    def clean_raw_data_type(self, raw_data_type):
        return raw_data_type

    def _is_json_schema_extraction_enabled(self) -> bool:
        """Check if JSON schema extraction is enabled in source config."""
        if not hasattr(self, "source_config") or self.source_config is None:
            return False
        return getattr(self.source_config, "extractJsonSchema", False)

    def _get_json_schema_sample_size(self) -> int:
        """Get the sample size for JSON schema extraction."""
        if not hasattr(self, "source_config") or self.source_config is None:
            return DEFAULT_JSON_SCHEMA_SAMPLE_SIZE
        return getattr(
            self.source_config,
            "jsonSchemaSampleSize",
            DEFAULT_JSON_SCHEMA_SAMPLE_SIZE,
        )

    def _get_schema_inference_limits(self) -> InferenceLimits:
        """Get the depth and per-column child limits for the inferred JSON children."""
        return InferenceLimits.from_source_config(getattr(self, "source_config", None))

    def _is_json_column(self, column: Column) -> bool:
        """Check if a column is a JSON type column."""
        if column.dataType and column.dataType.value in JSON_COLUMN_TYPES:
            return True
        if column.dataTypeDisplay and column.dataTypeDisplay.upper() in JSON_COLUMN_TYPES:  # noqa: SIM103
            return True
        return False

    def _is_string_column(self, column: Column) -> bool:
        """Check if a column is a STRING type column that might contain JSON."""
        if column.dataType and column.dataType.value in STRING_COLUMN_TYPES:
            return True
        if column.dataTypeDisplay and column.dataTypeDisplay.upper() in STRING_COLUMN_TYPES:  # noqa: SIM103
            return True
        return False

    def _extract_json_schema_for_columns(
        self,
        table_columns: list[Column],
        schema_name: str,
        table_name: str,
    ) -> None:
        """
        Extract JSON schema for JSON columns by sampling data from the table.
        Updates the columns in-place with jsonSchema and children if extraction succeeds.
        """
        if not self._is_json_schema_extraction_enabled():
            return

        if not hasattr(self, "engine") or self.engine is None:
            logger.debug("Engine not available for JSON schema extraction, skipping")
            return

        json_columns = [col for col in table_columns if self._is_json_column(col)]
        string_columns = [col for col in table_columns if self._is_string_column(col)]
        columns_to_process = json_columns + string_columns

        if not columns_to_process:
            return

        logger.debug(
            f"JSON schema extraction for [{schema_name}.{table_name}]: "
            f"json_columns={[c.name.root for c in json_columns]}, "
            f"string_columns={[c.name.root for c in string_columns]}"
        )

        sample_size = self._get_json_schema_sample_size()
        limits = self._get_schema_inference_limits()
        report = InferenceReport()
        column_names = [col.name.root for col in columns_to_process]

        try:
            json_values_by_column = self._sample_json_column_data(
                schema_name=schema_name,
                table_name=table_name,
                column_names=column_names,
                sample_size=sample_size,
            )
            for column in columns_to_process:
                col_name = column.name.root
                if col_name in json_values_by_column:
                    json_values = json_values_by_column[col_name]
                    if json_values:
                        json_schema_str, children = infer_json_schema_from_sample(
                            json_values, limits=limits, report=report, path=col_name
                        )
                        if json_schema_str:
                            column.jsonSchema = json_schema_str
                        # An empty list means the limits cut every child of a column of JSON objects.
                        if children is not None:
                            column.children = children
                            if self._is_string_column(column):
                                column.dataType = DataType.JSON
                                column.dataTypeDisplay = "json"
                        logger.debug(
                            f"Extracted JSON schema for column [{col_name}] in table [{schema_name}.{table_name}]"
                        )
            status = getattr(self, "status", None)
            if status is not None:
                report.emit(status, f"{schema_name}.{table_name}", limits)

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(
                f"Failed to extract JSON schema for table [{schema_name}.{table_name}]: {exc}. "
                f"Continuing without JSON schema information."
            )

    def _sample_json_column_data(
        self,
        schema_name: str,
        table_name: str,
        column_names: list[str],
        sample_size: int,
    ) -> dict[str, list]:
        """
        Sample data from JSON columns in a table.
        Returns: Dict mapping column names to lists of JSON values
        """
        result: dict[str, list] = {c: [] for c in column_names}

        if not column_names or sample_size <= 0:
            return result

        def _rows_to_result(rows):
            for i, col_name in enumerate(column_names):
                result[col_name] = [row[i] for row in rows if row[i] is not None]
            return result

        # Dialect-aware quoting (works for snowflake/mysql/databricks/etc.)
        preparer = self.engine.dialect.identifier_preparer
        quote = preparer.quote

        # Address the table as schema.table, never prefixed with the OpenMetadata
        # database. Sources that iterate several databases rebind the engine to the
        # current one in `set_inspector`, and connectors with no database layer of
        # their own report a synthetic name ("default") that the source cannot be
        # queried with, which made every statement below unresolvable for them.
        parts = [p for p in (schema_name, table_name) if p]
        full_table_name = ".".join(quote(p) for p in parts)

        # Attempt 1: SQLAlchemy Core with explicit columns (no autoload)
        # We explicitly define columns to avoid expensive DESCRIBE/introspection
        # queries that autoload_with would trigger for every table.
        try:
            from sqlalchemy import Column as SaColumn
            from sqlalchemy import MetaData, Table, select

            metadata = MetaData()

            # Define columns explicitly without autoload to avoid DESCRIBE queries
            table = Table(
                table_name,
                metadata,
                *[SaColumn(col_name) for col_name in column_names],
                schema=schema_name,
            )

            cols = [table.c[col_name] for col_name in column_names]
            stmt = select(*cols).limit(sample_size)

            with self.engine.connect() as connection:
                rows = connection.execute(stmt).fetchall()

            return _rows_to_result(rows)

        except Exception as exc:
            logger.debug("Reflection/select path failed:\n%s", traceback.format_exc())
            logger.warning(
                "Failed reflection sampling from [%s.%s]: %s",
                schema_name,
                table_name,
                exc,
            )
        # Attempt 2: text() fallback (option 2) but dialect-safe
        try:
            from sqlalchemy import text

            quoted_columns = ", ".join(quote(c) for c in column_names)
            query = text(f"SELECT {quoted_columns} FROM {full_table_name} LIMIT :limit")

            with self.engine.connect() as connection:
                rows = connection.execute(query, {"limit": sample_size}).fetchall()

            return _rows_to_result(rows)

        except Exception as exc:
            logger.debug("text() fallback path failed:\n%s", traceback.format_exc())
            logger.warning(
                "Failed text sampling from [%s.%s] (full: %s): %s",
                schema_name,
                table_name,
                full_table_name,
                exc,
            )
        return result
