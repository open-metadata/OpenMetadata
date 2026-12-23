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
Custom types' registry for easy access
without having an import mess
"""

import math
from enum import Enum

import sqlalchemy
from sqlalchemy import Boolean, Date, DateTime, Integer, Numeric, Time
from sqlalchemy.sql.sqltypes import Concatenable, LargeBinary, Text

from metadata.generated.schema.entity.data.table import DataType
from metadata.ingestion.source import sqa_types
from metadata.profiler.orm.types.bigquery_json import BigQueryJSON
from metadata.profiler.orm.types.custom_array import CustomArray
from metadata.profiler.orm.types.custom_datetimerange import CustomDateTimeRange
from metadata.profiler.orm.types.custom_geometry import CustomGeometry
from metadata.profiler.orm.types.custom_hex_byte_string import HexByteString
from metadata.profiler.orm.types.custom_image import CustomImage
from metadata.profiler.orm.types.custom_ip import CustomIP
from metadata.profiler.orm.types.custom_largeint import CustomLargeInt
from metadata.profiler.orm.types.custom_time import CustomTime
from metadata.profiler.orm.types.custom_timestamp import CustomTimestamp
from metadata.profiler.orm.types.redshift_super import RedshiftSuper
from metadata.profiler.orm.types.undetermined_type import UndeterminedType
from metadata.profiler.orm.types.uuid import UUIDString
from metadata.profiler.registry import TypeRegistry


class CustomTypes(TypeRegistry):
    BYTES = HexByteString
    UUID = UUIDString
    BYTEA = HexByteString
    ARRAY = CustomArray
    TIMESTAMP = CustomTimestamp
    IMAGE = CustomImage
    IP = CustomIP
    SQADATETIMERANGE = CustomDateTimeRange
    UNDETERMINED = UndeterminedType
    TIME = CustomTime
    GEOMETRY = CustomGeometry
    LARGEINT = CustomLargeInt


class PythonDialects(Enum):
    """
    Map the service types from DatabaseServiceType
    to the dialect scheme name used for ingesting
    and profiling data.

    Keep this alphabetically ordered
    """

    # pylint: disable=invalid-name

    Athena = "awsathena"
    AzureSQL = "azuresql"
    BigQuery = "bigquery"
    ClickHouse = "clickhouse"
    Clickzetta = "clickzetta"
    Cockroach = "cockroachdb"
    Databend = "databend"
    Databricks = "databricks"
    Db2 = "db2"
    Doris = "pydoris"
    StarRocks = "starrocks"
    Druid = "druid"
    DuckDB = "duckdb"
    DynamoDB = "dynamoDB"
    Exasol = "exasol"
    Glue = "glue"
    Hana = "hana"
    Hive = "hive"
    Impala = "impala"
    Impala4 = "impala4"
    IbmDbSa = "ibm_db_sa"
    Ibmi = "ibmi"
    Informix = "informix"
    MariaDB = "mariadb"
    MSSQL = "mssql"
    MySQL = "mysql"
    Oracle = "oracle"
    PinotDB = "pinot"
    Postgres = "postgresql"
    Presto = "presto"
    Redshift = "redshift"
    SingleStore = "singlestore"
    SQLite = "sqlite"
    Snowflake = "snowflake"
    Teradata = "teradatasql"
    Timescale = "timescale"
    Trino = "trino"
    UnityCatalog = "unitycatalog"
    Vertica = "vertica"


class EnumAdapter(type):
    """A hack to use the Dialects string values can be accesses
    without using the value attribute.

    Example:
        Dialets.MySQL == "mysql"

    Instead of:
        Dialects.MySQL.value == "mysql"

    We use this functionality when registring sqlalchemy custom functions. But we should
    avoid using this pattern as it can be confusing.
    """

    def __getattr__(cls, item):
        return PythonDialects[item].value


class Dialects(metaclass=EnumAdapter):
    pass


# Sometimes we want to skip certain types for computing metrics.
# If the type is NULL, then we won't run the metric execution
# in the profiler.
# Note that not mapped types are set to NULL by default.
NOT_COMPUTE = {
    sqlalchemy.types.NullType.__name__,
    sqlalchemy.ARRAY.__name__,
    sqlalchemy.JSON.__name__,
    BigQueryJSON.__name__,
    RedshiftSuper.__name__,
    sqa_types.SQAMap.__name__,
    sqa_types.SQAStruct.__name__,
    sqa_types.SQASet.__name__,
    sqa_types.SQAUnion.__name__,
    sqa_types.SQASGeography.__name__,
    DataType.GEOMETRY.value,
    DataType.ARRAY.value,
    DataType.JSON.value,
    CustomTypes.ARRAY.value.__name__,
    CustomTypes.SQADATETIMERANGE.value.__name__,
    CustomTypes.GEOMETRY.value.__name__,
    DataType.XML.value,
    CustomTypes.UNDETERMINED.value.__name__,
}
FLOAT_SET = {sqlalchemy.types.DECIMAL, sqlalchemy.types.FLOAT}

QUANTIFIABLE_SET = {
    DataType.INT.value,
    DataType.BIGINT.value,
    DataType.LARGEINT.value,
    DataType.SMALLINT.value,
    DataType.NUMERIC.value,
    DataType.NUMBER.value,
    DataType.DECIMAL.value,
    DataType.FLOAT.value,
    DataType.TINYINT.value,
    DataType.DOUBLE.value,
    DataType.LONG.value,
}

CONCATENABLE_SET = {DataType.STRING.value, DataType.TEXT.value}


# Now, let's define some helper methods to identify
# the nature of an SQLAlchemy type
def is_integer(_type) -> bool:
    """
    Check if sqlalchemy _type is derived from Integer
    """
    return issubclass(_type.__class__, Integer)


def is_numeric(_type) -> bool:
    """
    Check if sqlalchemy _type is derived from Numeric
    """
    return issubclass(_type.__class__, Numeric)


def is_date_time(_type) -> bool:
    """
    Check if sqlalchemy _type is derived from Date, Time or DateTime Type
    """
    if isinstance(_type, DataType):
        return _type.value in {
            DataType.DATETIME.value,
            DataType.TIME.value,
            DataType.DATE.value,
        }
    return (
        issubclass(_type.__class__, Date)
        or issubclass(_type.__class__, Time)
        or issubclass(_type.__class__, DateTime)
        or issubclass(_type.__class__, CustomTimestamp)
    )


def is_boolean(_type) -> bool:
    """
    Check if _type is a boolean, as a sqlalchemy type or an OpenMetadata DataType
    """
    return _type == DataType.BOOLEAN if isinstance(_type, DataType) else isinstance(_type, Boolean)


def is_quantifiable(_type) -> bool:
    """
    Check if sqlalchemy _type is either integer or numeric
    """
    if isinstance(_type, DataType):
        return _type.value in QUANTIFIABLE_SET
    return is_numeric(_type) or is_integer(_type) or getattr(_type, "quantifiable", False)


def is_concatenable(_type) -> bool:
    """
    Check if sqlalchemy _type is derived from Concatenable
    e.g., strings or text
    """
    if isinstance(_type, DataType):
        return _type.value in CONCATENABLE_SET
    return issubclass(_type.__class__, Concatenable)


def is_value_non_numeric(value) -> bool:
    try:
        if isinstance(value, float) and (math.isnan(value) or math.isinf(value)):  # noqa: SIM103
            return True
        return False  # noqa: TRY300
    except Exception:
        return False


def is_enum(_type) -> bool:
    if isinstance(_type, DataType):
        return _type.value == DataType.ENUM.value
    return issubclass(_type.__class__, Enum)


def is_blob(_type) -> bool:
    """Check if the type is a binary large object (BLOB/CLOB).
    On Informix, these types cannot be used in most SQL expressions
    (COUNT, DISTINCT, GROUP BY, CASE WHEN, etc.), so all profiler
    metrics are skipped for blob columns via InformixProfilerInterface."""
    if isinstance(_type, DataType):
        return _type.value in {
            DataType.BYTES.value,
            DataType.BYTEA.value,
            DataType.TEXT.value,
            DataType.BLOB.value,
            DataType.LONGBLOB.value,
            DataType.MEDIUMBLOB.value,
            DataType.BINARY.value,
            DataType.VARBINARY.value,
            DataType.CLOB.value,
        }
    return isinstance(_type, (HexByteString, LargeBinary, Text))
