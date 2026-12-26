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
Module to define helper methods for datalake and to fetch data and metadata
from different auths and different file systems.
"""

import ast
import json
import random
import re
import traceback
from collections import Counter
from typing import TYPE_CHECKING, Any, Optional, Union, cast

from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.ingestion.source.database.column_helpers import truncate_column_name
from metadata.ingestion.source.database.column_type_parser import ColumnTypeParser
from metadata.parsers.json_schema_parser import parse_json_schema
from metadata.readers.dataframe.models import (
    DatalakeColumnWrapper,
    DatalakeTableSchemaWrapper,
)
from metadata.readers.dataframe.reader_factory import SupportedTypes, get_df_reader
from metadata.utils.logger import utils_logger
from metadata.utils.schema_inference import (
    NO_LIMITS,
    InferenceLimit,
    InferenceLimits,
    InferenceReport,
    InferredStruct,
)

if TYPE_CHECKING:
    from pandas import DataFrame as PandasDataFrame

    from metadata.models.datalake import ConfigSource

logger = utils_logger()

# Explicit type precedence so mixed-type object columns are not mis-typed by lexicographic max().
# dict > list > datetime > numeric > str, matching _data_formats priority.
_TYPE_PRECEDENCE = (
    "dict",
    "list",
    "datetime64[ns]",
    "datetime",
    "timedelta[ns]",
    "float64",
    "float32",
    "float",
    "int64",
    "int32",
    "int",
    "bool",
    "str",
    "bytes",
)


def _resolve_col_type(type_list: list[str]) -> str:
    """Pick the dominant type from type_list.

    Frequency-first: the most common type in the sample wins.
    Ties are broken by _TYPE_PRECEDENCE order.
    This prevents a small number of date-parseable tokens (e.g. the surname "May")
    from overriding a column that is overwhelmingly strings.
    """
    if not type_list:
        return "str"
    counts = Counter(type_list)
    max_count = max(counts.values())
    top_types = {t for t, c in counts.items() if c == max_count}
    for t in _TYPE_PRECEDENCE:
        if t in top_types:
            return t
    return type_list[0]


class _ArrayOfStruct:
    """Marker for a JSON value observed as a list of dicts. Carries the merged struct shape
    so downstream column construction can render it as ARRAY<STRUCT<...>>."""

    __slots__ = ("struct",)

    def __init__(self, struct: InferredStruct):
        self.struct = struct


def fetch_dataframe_generator(
    config_source,
    client,
    file_fqn: DatalakeTableSchemaWrapper,
    session=None,
    **kwargs,
) -> DatalakeColumnWrapper | None:
    """Return the datafgrame generator

    Args:
        config_source: The configuration source for the datalake
        client: The client to use for fetching the data
        file_fqn: The fully qualified name of the file
        fetch_raw_data: Whether to fetch the raw data or not
        **kwargs: Additional arguments to pass to the reader

    Returns:
        DatalakeColumnWrapper: A wrapper containing the dataframes and raw data
    """
    # dispatch to handle fetching of data from multiple file formats (csv, tsv, json, avro and parquet)
    key: str = file_fqn.key
    bucket_name: str = file_fqn.bucket_name
    try:
        file_extension: SupportedTypes | None = file_fqn.file_extension or next(
            supported_type or None for supported_type in SupportedTypes if key.endswith(supported_type.value)
        )
        if file_extension and not key.endswith("/"):
            df_reader = get_df_reader(
                type_=file_extension,
                config_source=config_source,
                client=client,
                separator=file_fqn.separator,
                escapechar=file_fqn.escapechar,
                session=session,
            )
            try:
                return df_reader.read(
                    key=key,
                    bucket_name=bucket_name,
                    file_size=file_fqn.file_size,
                    **kwargs,
                )
            except Exception as err:
                logger.debug(traceback.format_exc())
                logger.error(
                    f"Error fetching file [{bucket_name}/{key}] using "
                    f"[{config_source.__class__.__name__}] due to: [{err}]"
                )
                raise err  # noqa: TRY201
    except Exception as err:
        logger.debug(traceback.format_exc())
        logger.error(
            f"Error fetching file [{bucket_name}/{key}] using [{config_source.__class__.__name__}] due to: [{err}]"
        )
        # Here we need to blow things up. Without the dataframe we cannot move forward
        raise err  # noqa: TRY201


def fetch_dataframe_first_chunk(
    config_source,
    client,
    file_fqn: DatalakeTableSchemaWrapper,
    fetch_raw_data: bool = False,
    session=None,
    **kwargs,
) -> Optional["DataFrame"]:  # noqa: F821
    """
    Method to get only the first chunk of a dataframe for schema inference.
    Avoids loading the entire file into memory.
    """
    key: str = file_fqn.key
    bucket_name: str = file_fqn.bucket_name
    try:
        file_extension: SupportedTypes | None = file_fqn.file_extension or next(
            supported_type or None for supported_type in SupportedTypes if key.endswith(supported_type.value)
        )
        if file_extension and not key.endswith("/"):
            df_reader = get_df_reader(
                type_=file_extension,
                config_source=config_source,
                client=client,
                separator=file_fqn.separator,
                escapechar=file_fqn.escapechar,
                session=session,
            )
            try:
                df_wrapper: DatalakeColumnWrapper = df_reader.read_first_chunk(
                    key=key,
                    bucket_name=bucket_name,
                    file_size=file_fqn.file_size,
                    **kwargs,
                )
                dataframes = df_wrapper.dataframes
                # Handle callable (generator function) - call it to get the iterator
                if callable(dataframes):
                    dataframes = dataframes()
                if fetch_raw_data:
                    return dataframes, df_wrapper.raw_data
                return dataframes  # noqa: TRY300
            except Exception as err:
                logger.debug(traceback.format_exc())
                logger.error(
                    f"Error fetching first chunk of file [{bucket_name}/{key}] using "
                    f"[{config_source.__class__.__name__}] due to: [{err}]"
                )
    except Exception as err:
        logger.debug(traceback.format_exc())
        logger.error(
            f"Error fetching first chunk of file [{bucket_name}/{key}] using "
            f"[{config_source.__class__.__name__}] due to: [{err}]"
        )
        raise err  # noqa: TRY201

    if fetch_raw_data:
        return None, None
    return None


def infer_file_columns(
    config_source: "ConfigSource",
    client: Any,
    file_fqn: DatalakeTableSchemaWrapper,
    session: Any = None,
    *,
    limits: InferenceLimits = NO_LIMITS,
    report: InferenceReport | None = None,
) -> list[Column]:
    """Read the first chunk of an exact file and infer its data columns."""
    chunks, raw_data = fetch_dataframe_first_chunk(  # pyright: ignore[reportGeneralTypeIssues]
        config_source=config_source,
        client=client,
        file_fqn=file_fqn,
        fetch_raw_data=True,
        session=session,
    )
    if not chunks:
        return []
    return DataFrameColumnParser.create(
        next(chunks),
        file_fqn.file_extension,
        raw_data=raw_data,
        limits=limits,
        report=report,
    ).get_columns()


def get_file_format_type(key_name, metadata_entry=None):
    for supported_types in SupportedTypes:
        if key_name.lower().endswith(supported_types.value.lower()):
            return supported_types
        if metadata_entry:
            entry: list = [entry for entry in metadata_entry.entries if key_name == entry.dataPath]
            if entry and supported_types.value == entry[0].structureFormat:
                return supported_types
    return False


# File types whose nested columns are inferred from sampled JSON values (JSON objects,
# JSON Lines records, or JSON strings in delimited cells), the only ones schema
# inference limits apply to.
_SAMPLED_JSON_TYPES = frozenset(
    {
        SupportedTypes.CSV,
        SupportedTypes.CSVGZ,
        SupportedTypes.TSV,
        SupportedTypes.JSON,
        SupportedTypes.JSONGZ,
        SupportedTypes.JSONZIP,
        SupportedTypes.JSONL,
        SupportedTypes.JSONLGZ,
        SupportedTypes.JSONLZIP,
    }
)


# pylint: disable=import-outside-toplevel
class DataFrameColumnParser:
    """A column parser object. This serves as a Creator class for the appropriate column parser object parser
    for datalake types. It allows us to implement different schema parsers for different datalake types without
    implementing many conditionals statements.

    e.g. if we want to implement a column parser for parquet files, we can simply implement a
    ParquetDataFrameColumnParser class and add it as part of the `create` method. The `create` method will then return
    the appropriate parser based on the file type. The `ColumnParser` class has a single entry point `get_columns` which
    will call the `get_columns` method of the appropriate parser.
    """

    def __init__(self, parser):
        """Initialize the column parser object"""
        self.parser = parser

    @classmethod
    def create(
        cls,
        data_frame: "DataFrame",  # noqa: F821
        file_type: SupportedTypes | None = None,
        sample: bool = True,
        shuffle: bool = False,
        raw_data: Any = None,
        limits: InferenceLimits = NO_LIMITS,
        report: InferenceReport | None = None,
    ):
        """Instantiate a column parser object with the appropriate parser

        Args:
            data_frame: the dataframe object
            file_type: the file type of the dataframe. Will be used to determine the appropriate parser.
            sample: whether to sample the dataframe or not if we have a list of dataframes.
                If sample is False, we will concatenate the dataframes, which can be cause OOM error for large dataset.
                (default: True)
            shuffle: whether to shuffle the dataframe list or not if sample is True. (default: False)
            limits: bounds for children inferred from sampled JSON values. Formats with a declared
                structure (Avro, MF4, Parquet, JSON Schema documents, Iceberg/Delta metadata) are not bounded.
            report: collects the columns whose inferred children the limits cut.
        """
        data_frame = cls._get_data_frame(data_frame, sample, shuffle)
        # Avro and MF4 share the generic parser below, but their nested records come from the
        # file's own schema. Documents with no file type come from NoSQL sources.
        if file_type is not None and file_type not in _SAMPLED_JSON_TYPES:
            limits = NO_LIMITS
        if file_type in {
            SupportedTypes.PARQUET,
            SupportedTypes.PARQUET_PQ,
            SupportedTypes.PARQUET_PQT,
            SupportedTypes.PARQUET_PARQ,
            SupportedTypes.PARQUET_SNAPPY,
        }:
            parser = ParquetDataFrameColumnParser(data_frame)
        elif file_type in {
            SupportedTypes.JSON,
            SupportedTypes.JSONGZ,
            SupportedTypes.JSONZIP,
        }:
            parser = JsonDataFrameColumnParser(data_frame, raw_data=raw_data, limits=limits, report=report)
        else:
            parser = GenericDataFrameColumnParser(data_frame, limits=limits, report=report)
        return cls(parser)

    @staticmethod
    def _get_data_frame(
        data_frame: Union[list["DataFrame"], "DataFrame"],  # noqa: F821
        sample: bool,
        shuffle: bool,
    ):
        """Return the dataframe to use for parsing"""

        import pandas as pd

        if not isinstance(data_frame, list):
            return data_frame

        if sample:
            if shuffle:
                random.shuffle(data_frame)
            return data_frame[0]

        return pd.concat(data_frame)

    def get_columns(self):
        """Get the columns from the parser"""
        return self.parser.get_columns()


class GenericDataFrameColumnParser:
    """Given a dataframe object, parse the columns and return a list of Column objects.

    # TODO: We should consider making the function above part of the `GenericDataFrameColumnParser` class
    # though we need to do a thorough overview of where they are used to ensure unnecessary coupling.
    """

    _data_formats = {  # noqa: RUF012
        **dict.fromkeys(["int64", "int", "int32"], DataType.INT),
        "dict": DataType.JSON,
        "list": DataType.ARRAY,
        **dict.fromkeys(["float64", "float32", "float"], DataType.FLOAT),
        "bool": DataType.BOOLEAN,
        **dict.fromkeys(
            ["datetime64[ns]", "datetime"],
            DataType.DATETIME,
        ),
        "timedelta[ns]": DataType.TIME,
        "str": DataType.STRING,
        "bytes": DataType.BYTES,
    }

    def __init__(
        self,
        data_frame: "PandasDataFrame",
        raw_data: Any = None,
        limits: InferenceLimits = NO_LIMITS,
        report: InferenceReport | None = None,
    ):
        self.data_frame = data_frame
        self.raw_data = raw_data
        self.limits = limits
        self.report = report

    def get_columns(self):
        """
        method to process column details
        """
        return self._get_columns(self.data_frame, limits=self.limits, report=self.report)

    @classmethod
    def _get_columns(
        cls,
        data_frame: "PandasDataFrame",
        limits: InferenceLimits = NO_LIMITS,
        report: InferenceReport | None = None,
    ):
        """
        method to process column details.

        Note this was move from a function to a class method to bring it closer to the
        `GenericDataFrameColumnParser` class. Should be rethought as part of the TODO.
        """
        cols = []
        if hasattr(data_frame, "columns"):
            df_columns = list(data_frame.columns)
            for column in df_columns:
                # use String by default
                data_type = DataType.STRING
                try:
                    if hasattr(data_frame[column], "dtypes"):
                        data_type = cls.fetch_col_types(data_frame, column_name=column)

                    parsed_string = {
                        "dataTypeDisplay": data_type.value,
                        "dataType": data_type,
                        "name": truncate_column_name(column),
                        "displayName": column,
                    }
                    if data_type == DataType.ARRAY:
                        parsed_string["arrayDataType"] = DataType.UNKNOWN
                        struct_children = cls._get_array_struct_children(
                            data_frame[column].dropna()[:100], limits=limits, report=report, path=column
                        )
                        if struct_children is not None:
                            parsed_string["arrayDataType"] = DataType.STRUCT
                            parsed_string["children"] = struct_children

                    if data_type == DataType.JSON:
                        parsed_string["children"] = cls.get_children(
                            data_frame[column].dropna()[:100], limits=limits, report=report, path=column
                        )

                    cols.append(Column(**parsed_string))
                except Exception as exc:
                    logger.debug(traceback.format_exc())
                    logger.warning(f"Unexpected exception parsing column [{column}]: {exc}")
        return cols

    @classmethod
    def fetch_col_types(cls, data_frame, column_name):
        """fetch_col_types: Fetch Column Type for the c

        Note this was move from a function to a class method to bring it closer to the
        `GenericDataFrameColumnParser` class. Should be rethought as part of the TODO.

        Args:
            data_frame (DataFrame)
            column_name (string)
        """
        data_type = None  # default to string
        try:
            col_series = data_frame[column_name]
            col_non_null = col_series.dropna()
            if col_series.dtypes.name == "object" and len(col_non_null) > 0:
                try:
                    df_row_val_list = col_non_null.values[:1000]
                    parsed_object_datatype_list = []
                    for df_row_val in df_row_val_list:
                        try:
                            if isinstance(df_row_val, (dict, list)):
                                parsed_object_datatype_list.append(type(df_row_val).__name__.lower())
                            else:
                                parsed_object_datatype_list.append(
                                    type(ast.literal_eval(str(df_row_val))).__name__.lower()
                                )
                        except (ValueError, SyntaxError):
                            # we try to parse the value as a datetime, if it fails, we fallback to string
                            # as literal_eval will fail for string
                            from datetime import datetime

                            from dateutil.parser import ParserError, parse

                            try:
                                dtype_ = "int64"
                                if not str(df_row_val).isnumeric():
                                    # check if the row value is time
                                    try:
                                        datetime.strptime(str(df_row_val), "%H:%M:%S").time()
                                        dtype_ = "timedelta[ns]"
                                    except (ValueError, TypeError):
                                        # check if the row value is date / time / datetime
                                        type(parse(str(df_row_val))).__name__.lower()
                                        dtype_ = "datetime64[ns]"
                                parsed_object_datatype_list.append(dtype_)
                            except (ParserError, TypeError):
                                parsed_object_datatype_list.append("str")
                        except Exception as err:
                            logger.debug(
                                f"Failed to parse datatype for column {column_name}, exc: {err},Falling back to string."
                            )
                            parsed_object_datatype_list.append("str")

                    data_type = _resolve_col_type(parsed_object_datatype_list)

                except (ValueError, SyntaxError) as exc:
                    # Handle any exceptions that may occur
                    logger.debug(
                        f"ValueError/SyntaxError while parsing column '{column_name}' datatype: {exc}. "
                        f"Falling back to string."
                    )
                    data_type = "str"

            data_type = cls._data_formats.get(
                data_type or col_series.dtypes.name,
            )
            if not data_type:
                logger.debug(f"unknown data type {data_frame[column_name].dtypes.name}. resolving to string.")
            data_type = data_type or DataType.STRING
        except Exception as err:
            logger.warning(
                f"Failed to distinguish data type for column {column_name}, Falling back to {data_type}, exc: {err}"
            )
            logger.debug(traceback.format_exc())
        return data_type or DataType.STRING

    @classmethod
    def unique_json_structure(
        cls,
        dicts: list[dict],
        limits: InferenceLimits = NO_LIMITS,
        depth: int = 0,
    ) -> InferredStruct:
        """Given a sample of `n` json objects, return a json object that represents the unique
        structure of all `n` objects. Note that the type of the key will be that of
        the last object seen in the sample.

        Args:
            dicts: list of json objects
            limits: applied while merging, so a dropped key or level is never explored
            depth: levels between the merged object and its top-level column
        """
        result = InferredStruct()
        for dict_ in dicts:
            result.cut_by = result.cut_by or getattr(dict_, "cut_by", None)
            if not limits.allows_children(depth):
                if dict_:
                    result.cut_by = InferenceLimit.DEPTH
                continue
            for key, value in dict_.items():
                if not limits.admit(result, key):
                    continue
                if isinstance(value, dict):
                    nested_json = result.get(key, {})
                    # `isinstance(nested_json, dict)` if for a key we first see a non dict value
                    # but then see a dict value later, we will consider the key to be a dict.
                    result[key] = cls.unique_json_structure(
                        [nested_json if isinstance(nested_json, dict) else {}, value], limits, depth + 1
                    )
                elif isinstance(value, list) and value and all(isinstance(item, dict) for item in value):
                    merged_struct = cls.unique_json_structure(value, limits, depth + 1)
                    existing = result.get(key)
                    existing_struct = existing.struct if isinstance(existing, _ArrayOfStruct) else {}
                    result[key] = _ArrayOfStruct(
                        cls.unique_json_structure([existing_struct, merged_struct], limits, depth + 1)
                    )
                else:
                    result[key] = value
        return result

    @classmethod
    def construct_json_column_children(
        cls,
        json_column: dict,
        report: InferenceReport | None = None,
        path: str = "",
    ) -> list[dict]:
        """Construt a dict representation of a Column object

        Args:
            json_column: unique json structure of a column
            report: collects the columns whose inferred children the limits cut
            path: dotted path of the column that holds `json_column`
        """
        if report is not None:
            report.record(json_column, path)
        children = []
        for key, value in json_column.items():
            child_path = f"{path}.{key}" if path else str(key)
            column = {}
            column["name"] = truncate_column_name(key)
            column["displayName"] = key
            if isinstance(value, _ArrayOfStruct):
                column["dataType"] = DataType.ARRAY.value
                column["dataTypeDisplay"] = DataType.ARRAY.value
                column["arrayDataType"] = DataType.STRUCT
                column["children"] = cls.construct_json_column_children(value.struct, report, child_path)
            else:
                type_ = "dict" if isinstance(value, dict) else type(value).__name__.lower()
                column["dataTypeDisplay"] = cls._data_formats.get(type_, DataType.UNKNOWN).value
                column["dataType"] = cls._data_formats.get(type_, DataType.UNKNOWN).value
                if isinstance(value, dict):
                    column["children"] = cls.construct_json_column_children(value, report, child_path)
            children.append(column)

        return children

    @classmethod
    def get_children(
        cls,
        json_column: Any,
        limits: InferenceLimits = NO_LIMITS,
        report: InferenceReport | None = None,
        path: str = "",
    ) -> list[dict]:
        """Get children of json column.

        Args:
            json_column (pandas.Series): column with 100 sample rows.
                Sample rows will be used to infer children.
            limits: bounds for the inferred children
            report: collects the columns whose inferred children the limits cut
            path: name of the column, used to report it
        """
        from pandas import Series  # pylint: disable=import-outside-toplevel

        json_column = cast(Series, json_column)  # noqa: TC006

        dict_values = []
        for value in json_column.dropna().values:
            if isinstance(value, dict):
                dict_values.append(value)
            elif isinstance(value, str):
                try:
                    parsed = json.loads(value)
                    if isinstance(parsed, dict):
                        dict_values.append(parsed)
                    else:
                        logger.debug(
                            "Skipping non-object JSON value while extracting column children: "
                            f"parsed type is {type(parsed).__name__}"
                        )
                except (TypeError, json.JSONDecodeError) as exc:
                    logger.debug(f"Skipping unparseable string value while extracting column children: {exc}")
            else:
                logger.debug(
                    "Skipping non-string, non-dict value while extracting column children: "
                    f"type is {type(value).__name__}"
                )

        if not dict_values:
            return []

        json_structure = cls.unique_json_structure(dict_values, limits)
        return cls.construct_json_column_children(json_structure, report, path)

    @classmethod
    def _get_array_struct_children(
        cls,
        array_column: Any,
        limits: InferenceLimits = NO_LIMITS,
        report: InferenceReport | None = None,
        path: str = "",
    ) -> list[dict] | None:
        """For an ARRAY column whose elements are dicts, infer the merged struct shape and
        return it as children. Returns None when no element is a non-empty dict, and an
        empty list when the limits cut every child of a struct element.
        """
        flattened = []
        for value in array_column.values.tolist():
            if isinstance(value, str):
                try:
                    value = json.loads(value)  # noqa: PLW2901
                except (TypeError, ValueError):
                    continue
            if isinstance(value, dict):
                flattened.append(value)
            elif isinstance(value, list):
                flattened.extend(item for item in value if isinstance(item, dict))
        if not flattened:
            return None
        merged_struct = cls.unique_json_structure(flattened, limits)
        if not merged_struct and merged_struct.cut_by is None:
            return None
        return cls.construct_json_column_children(merged_struct, report, path)


# pylint: disable=import-outside-toplevel
class ParquetDataFrameColumnParser:
    """Given a dataframe object generated from a parquet file, parse the columns and return a list of Column objects."""

    def __init__(self, data_frame: "DataFrame"):  # noqa: F821
        import pyarrow as pa

        self._data_formats = {
            **dict.fromkeys(
                ["int8", "int16", "int32", "int64", "int", pa.DurationType],
                DataType.INT,
            ),
            **dict.fromkeys(["uint8", "uint16", "uint32", "uint64", "uint"], DataType.UINT),
            pa.StructType: DataType.STRUCT,
            **dict.fromkeys([pa.ListType, pa.LargeListType], DataType.ARRAY),
            **dict.fromkeys(["halffloat", "float32", "float64", "double", "float"], DataType.FLOAT),
            "bool": DataType.BOOLEAN,
            **dict.fromkeys(
                [
                    "datetime64",
                    "timedelta[ns]",
                    "datetime64[ns]",
                    "time32[s]",
                    "time32[ms]",
                    "time64[ns]",
                    "time64[us]",
                    pa.TimestampType,
                    "date64",
                ],
                DataType.DATETIME,
            ),
            "date32[day]": DataType.DATE,
            "string": DataType.STRING,
            **dict.fromkeys(["binary", "large_binary", pa.FixedSizeBinaryType], DataType.BINARY),
            **dict.fromkeys([pa.Decimal128Type, pa.Decimal256Type], DataType.DECIMAL),
        }

        self.data_frame = data_frame
        self._arrow_table = pa.Table.from_pandas(self.data_frame)

    def get_columns(self):
        """
        method to process column details for parquet files
        """
        import pyarrow as pa  # noqa: TC002

        schema: list[pa.Field] = self._arrow_table.schema
        columns = []
        for column in schema:
            parsed_column = {
                "dataTypeDisplay": str(column.type),
                "dataType": self._get_pq_data_type(column),
                "name": truncate_column_name(column.name),
                "displayName": column.name,
            }

            if parsed_column["dataType"] == DataType.ARRAY:
                try:
                    item_field = column.type.value_field
                    parsed_column["arrayDataType"] = self._get_pq_data_type(item_field)
                except AttributeError as exc:
                    # if the value field is not specified, we will set it to UNKNOWN
                    logger.debug(
                        f"Could not extract array item type for column '{column.name}': {exc}. "
                        f"Setting arrayDataType to UNKNOWN."
                    )
                    parsed_column["arrayDataType"] = DataType.UNKNOWN

            if parsed_column["dataType"] == DataType.BINARY:
                try:
                    # Either we an int number or -1
                    data_length = int(type(column.type).byte_width)
                except Exception as exc:
                    # if the byte width is not specified, we will set it to -1
                    # following pyarrow convention
                    data_length = -1
                    logger.debug("Could not extract binary field length due to %s", exc)
                parsed_column["dataLength"] = data_length

            if parsed_column["dataType"] == DataType.STRUCT:
                parsed_column["children"] = self._get_children(column)
            columns.append(Column(**parsed_column))

        return columns

    def _get_children(self, column):
        """For struct types, get the children of the column

        Args:
            column (pa.Field): pa column
        """
        field_idx = column.type.num_fields

        children = []
        for idx in range(field_idx):
            child = column.type.field(idx)
            data_type = self._get_pq_data_type(child)

            child_column = {
                "dataTypeDisplay": str(child.type),
                "dataType": data_type,
                "name": truncate_column_name(child.name),
                "displayName": child.name,
            }
            if data_type == DataType.STRUCT:
                child_column["children"] = self._get_children(child)
            children.append(child_column)

        return children

    def _get_pq_data_type(self, column):
        """Given a column return the type of the column

        Args:
            column (pa.Field): pa column
        """
        import pyarrow as pa

        if isinstance(
            column.type,
            (
                pa.DurationType,
                pa.StructType,
                pa.ListType,
                pa.LargeListType,
                pa.TimestampType,
                pa.Decimal128Type,
                pa.Decimal256Type,
                pa.FixedSizeBinaryType,
            ),
        ):
            # the above type can take many shape
            # (i.e. pa.ListType(pa.StructType([pa.column("a", pa.int64())])), etc,)
            # so we'll use their type to determine the data type
            data_type = self._data_formats.get(type(column.type), DataType.UNKNOWN)
        else:
            # for the other types we need to use their string representation
            # to determine the data type as `type(column.type)` will return
            # a generic `pyarrow.lib.DataType`
            data_type = self._data_formats.get(str(column.type), DataType.UNKNOWN)

        return data_type


# Iceberg/Delta/Spark primitive type names to map explicitly before consulting
# ``ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE``. Spark ``StructType`` JSON serializes
# ``ShortType``/``ByteType`` as ``short``/``byte`` (Iceberg/Delta do not use these names),
# and ``variant`` must map to ``VARIANT`` rather than the shared map's ``JSON``.
_ICEBERG_DELTA_TYPE_OVERLAY: dict[str, str] = {
    "SHORT": "SMALLINT",
    "BYTE": "TINYINT",
    "VARIANT": "VARIANT",
}

# Iceberg ``fixed[L]`` is a fixed-length binary of length L.
_ICEBERG_FIXED_RE = re.compile(r"^fixed\[(\d+)\]$", re.IGNORECASE)


class JsonDataFrameColumnParser(GenericDataFrameColumnParser):
    """Given a dataframe object generated from a json file, parse the columns and return a list of Column objects."""

    def get_columns(self):
        """
        method to process column details for json files
        """
        if self.raw_data:
            try:
                # First, check if this is an Iceberg/Delta Lake metadata file
                data = json.loads(self.raw_data)
                if self._is_iceberg_delta_metadata(data):
                    return self._parse_iceberg_delta_schema(data)
                # Otherwise, try to parse as standard JSON Schema
                return parse_json_schema(schema_text=self.raw_data, cls=Column)
            except Exception as exc:
                logger.warning(f"Unable to parse the json schema: {exc}")
                logger.debug(traceback.format_exc())
        return self._get_columns(self.data_frame, limits=self.limits, report=self.report)

    def _is_iceberg_delta_metadata(self, data: dict) -> bool:
        """
        Check if the JSON data is an Iceberg or Delta Lake metadata file.
        These files have a specific structure with 'schema' containing 'fields'.
        """
        return (
            isinstance(data, dict)
            and "schema" in data
            and isinstance(data["schema"], dict)
            and "fields" in data["schema"]
            and isinstance(data["schema"]["fields"], list)
        )

    def _parse_iceberg_delta_schema(self, data: dict) -> list[Column]:
        """
        Parse Iceberg/Delta Lake metadata file schema to extract columns.
        """
        columns = []
        schema = data.get("schema", {})
        fields = schema.get("fields", [])

        for field in fields:
            try:
                column_name = field.get("name", "")
                column_type = field.get("type", "string")
                attrs = self._iceberg_delta_type_to_om(column_type)

                column = Column(
                    name=truncate_column_name(column_name),
                    displayName=column_name,
                    dataType=attrs["dataType"],
                    dataTypeDisplay=attrs.get("dataTypeDisplay", str(column_type)),
                )
                if attrs.get("arrayDataType") is not None:
                    column.arrayDataType = attrs["arrayDataType"]
                if attrs.get("precision") is not None:
                    column.precision = attrs["precision"]
                if attrs.get("scale") is not None:
                    column.scale = attrs["scale"]
                if attrs.get("dataLength") is not None:
                    column.dataLength = attrs["dataLength"]
                if attrs.get("children") is not None:
                    column.children = attrs["children"]

                columns.append(column)
            except Exception as exc:
                logger.warning(f"Unable to parse field {field}: {exc}")
                logger.debug(traceback.format_exc())

        return columns

    def _iceberg_delta_type_to_om(self, column_type: Any) -> dict[str, Any]:
        """Map an Iceberg/Delta/Spark field ``type`` to OpenMetadata column attributes.

        Primitive string types are routed through ``ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE``
        and ``_FIXED_DECIMAL`` so names that are not exact ``DataType`` enum members
        (``integer``→``INT``, ``timestamptz``/``timestamp_ntz``→``TIMESTAMP``, ``byte``→``TINYINT``,
        ``decimal(10,2)``→``DECIMAL`` with precision/scale) are normalized instead of silently
        falling back to ``STRING``. Dict-shaped complex types (``struct``, ``list``/``array``,
        ``map``) are handled so element/key/value types are preserved rather than discarded.

        Returns a dict with keys: ``dataType`` (DataType), ``dataTypeDisplay`` (str), and
        optionally ``arrayDataType``, ``precision``, ``scale``, ``dataLength``, ``children``.
        """
        type_name = str(column_type.get("type", "string")) if isinstance(column_type, dict) else str(column_type)

        # Complex types expressed as dicts (Iceberg/Spark schema JSON)
        if isinstance(column_type, dict):
            if type_name == "struct":
                children = self._parse_struct_fields(column_type.get("fields", []))
                inner = ", ".join(f"{c.get('displayName', '')}:{c.get('dataTypeDisplay', '')}" for c in children)
                return {
                    "dataType": DataType.STRUCT,
                    "dataTypeDisplay": f"struct<{inner or 'unknown'}>",
                    "children": children,
                }
            if type_name in ("list", "array"):
                element = column_type.get("element") or column_type.get("elementType") or "string"
                element_attrs = self._iceberg_delta_type_to_om(element)
                result: dict[str, Any] = {
                    "dataType": DataType.ARRAY,
                    "dataTypeDisplay": f"array<{element_attrs.get('dataTypeDisplay', element)}>",
                    "arrayDataType": element_attrs["dataType"],
                }
                # Preserve the element's nested detail (struct/map children) on the array
                # so nested collections reach the catalog with complete types.
                if element_attrs.get("children") is not None:
                    result["children"] = element_attrs["children"]
                return result
            if type_name == "map":
                key_type = column_type.get("key") or column_type.get("keyType") or "string"
                value_type = column_type.get("value") or column_type.get("valueType") or "string"
                key_attrs = self._iceberg_delta_type_to_om(key_type)
                value_attrs = self._iceberg_delta_type_to_om(value_type)
                return {
                    "dataType": DataType.MAP,
                    "dataTypeDisplay": f"map<{key_attrs.get('dataTypeDisplay', key_type)},{value_attrs.get('dataTypeDisplay', value_type)}>",
                    "children": [
                        self._complex_child("key", "key", key_attrs, key_type),
                        self._complex_child("value", "value", value_attrs, value_type),
                    ],
                }

        # Primitive / string-typed types
        upper = type_name.upper()

        # decimal(p,s) — preserve precision and scale
        decimal_match = ColumnTypeParser._FIXED_DECIMAL.match(type_name)
        if decimal_match:
            om_name = ColumnTypeParser.get_column_type(decimal_match.group(0)) or "DECIMAL"
            result = {
                "dataType": DataType(om_name),
                "dataTypeDisplay": type_name,
            }
            if decimal_match.group(3) is not None:
                result["precision"] = int(decimal_match.group(3))
            if decimal_match.group(4) is not None:
                result["scale"] = int(decimal_match.group(4))
            return result

        # Iceberg fixed[L] — fixed-length binary
        fixed_match = _ICEBERG_FIXED_RE.match(type_name)
        if fixed_match:
            return {
                "dataType": DataType.FIXED,
                "dataTypeDisplay": type_name,
                "dataLength": int(fixed_match.group(1)),
            }

        # Normalize via the shared source-type map (INTEGER→INT, TIMESTAMPTZ→TIMESTAMP, ...).
        # The Iceberg/Spark overlay is checked first so Spark `byte`→`TINYINT` wins over the
        # generic teradata `byte`→`BINARY` that teradatasqlalchemy may inject at import time.
        om_name = _ICEBERG_DELTA_TYPE_OVERLAY.get(upper)
        if om_name is None:
            om_name = ColumnTypeParser._SOURCE_TYPE_TO_OM_TYPE.get(upper)
        if om_name is not None:
            return {"dataType": DataType(om_name), "dataTypeDisplay": type_name}

        # Last resort: direct enum member (LONG, FIXED, NULL, ...) or STRING
        try:
            return {"dataType": DataType(upper), "dataTypeDisplay": type_name}
        except ValueError:
            logger.debug(
                "Unrecognized Iceberg/Delta/Spark data type '%s'. Defaulting to STRING.",
                type_name,
            )
            return {"dataType": DataType.STRING, "dataTypeDisplay": type_name}

    def _complex_child(
        self,
        name: str,
        display_name: str,
        attrs: dict[str, Any],
        raw_type: Any,
    ) -> dict[str, Any]:
        """Build a child column dict carrying the recursive attributes
        (``arrayDataType``, ``precision``, ``scale``, ``dataLength``, ``children``) so
        nested collections and decimals keep their detail instead of collapsing to
        ``dataType``/``dataTypeDisplay``.
        """
        child = {
            "name": name,
            "displayName": display_name,
            "dataType": attrs["dataType"].value,
            "dataTypeDisplay": attrs.get("dataTypeDisplay", str(raw_type)),
        }
        if attrs.get("arrayDataType") is not None:
            child["arrayDataType"] = attrs["arrayDataType"].value
        if attrs.get("precision") is not None:
            child["precision"] = attrs["precision"]
        if attrs.get("scale") is not None:
            child["scale"] = attrs["scale"]
        if attrs.get("dataLength") is not None:
            child["dataLength"] = attrs["dataLength"]
        if attrs.get("children") is not None:
            child["children"] = attrs["children"]
        return child

    def _parse_struct_fields(self, fields: list) -> list[dict]:
        """
        Parse nested struct fields in Iceberg/Delta Lake metadata.
        """
        children = []
        for field in fields:
            try:
                child_name = field.get("name", "")
                child_type = field.get("type", "string")
                attrs = self._iceberg_delta_type_to_om(child_type)

                child = self._complex_child(truncate_column_name(child_name), child_name, attrs, child_type)

                children.append(child)
            except Exception as exc:
                logger.warning(f"Unable to parse nested field {field}: {exc}")
                logger.debug(traceback.format_exc())

        return children
