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
Looker general utilities
"""

from collections.abc import Sequence
from functools import singledispatch
from typing import cast

from looker_sdk.sdk.api40.models import LookmlModelExplore, LookmlModelExploreField

from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.ingestion.source.dashboard.looker.models import LookMlField, LookMlView
from metadata.ingestion.source.database.column_helpers import truncate_column_name
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

# Some docs on types https://cloud.google.com/looker/docs/reference/param-dimension-filter-parameter-types
LOOKER_TYPE_MAP = {
    "average": DataType.NUMBER,
    "average_distinct": DataType.NUMBER,
    "bin": DataType.ARRAY,
    "count": DataType.NUMBER,
    "count_distinct": DataType.NUMBER,
    "date": DataType.DATE,
    "date_date": DataType.DATE,
    "date_day_of_month": DataType.NUMBER,
    "date_day_of_week": DataType.STRING,
    "date_day_of_week_index": DataType.NUMBER,
    "date_fiscal_month_num": DataType.NUMBER,
    "date_fiscal_quarter": DataType.STRING,
    "date_fiscal_quarter_of_year": DataType.STRING,
    "date_hour": DataType.TIMESTAMP,
    "date_hour_of_day": DataType.NUMBER,
    "date_month": DataType.DATE,
    "date_month_num": DataType.NUMBER,
    "date_month_name": DataType.STRING,
    "date_quarter": DataType.STRING,
    "date_quarter_of_year": DataType.STRING,
    "date_time": DataType.TIMESTAMP,
    "date_time_of_day": DataType.TIME,
    "date_microsecond": DataType.TIMESTAMP,
    "date_millisecond": DataType.TIMESTAMP,
    "date_minute": DataType.TIMESTAMP,
    "date_raw": DataType.TIMESTAMP,
    "date_second": DataType.TIMESTAMP,
    "date_week": DataType.DATE,
    "date_year": DataType.NUMBER,
    "date_day_of_year": DataType.NUMBER,
    "date_week_of_year": DataType.NUMBER,
    "date_fiscal_year": DataType.STRING,
    "duration_day": DataType.STRING,
    "duration_hour": DataType.STRING,
    "duration_minute": DataType.STRING,
    "duration_month": DataType.STRING,
    "duration_quarter": DataType.STRING,
    "duration_second": DataType.STRING,
    "duration_week": DataType.STRING,
    "duration_year": DataType.STRING,
    "distance": DataType.NUMBER,
    "duration": DataType.NUMBER,
    "int": DataType.NUMBER,
    "list": DataType.ARRAY,
    "location": DataType.UNION,
    "max": DataType.NUMBER,
    "median": DataType.NUMBER,
    "median_distinct": DataType.NUMBER,
    "min": DataType.NUMBER,
    "number": DataType.NUMBER,
    "percent_of_previous": DataType.NUMBER,
    "percent_of_total": DataType.NUMBER,
    "percentile": DataType.NUMBER,
    "percentile_distinct": DataType.NUMBER,
    "running_total": DataType.NUMBER,
    "sum": DataType.NUMBER,
    "sum_distinct": DataType.NUMBER,
    "string": DataType.STRING,
    "tier": DataType.ENUM,
    "time": DataType.TIME,
    "unknown": DataType.UNKNOWN,
    "unquoted": DataType.STRING,
    "yesno": DataType.BOOLEAN,
    "zipcode": DataType.STRING,
}

DEFAULT_TIMEFRAMES = (
    "date",
    "day_of_month",
    "day_of_week",
    "day_of_week_index",
    "day_of_year",
    "hour",
    "hour_of_day",
    "minute",
    "month",
    "month_name",
    "month_num",
    "quarter",
    "quarter_of_year",
    "time",
    "time_of_day",
    "week",
    "week_of_year",
    "year",
)

# Types of the timeframes Looker also offers at an interval, e.g. `hour6` is typed `date_hour6`.
INTERVAL_TIMEFRAME_TYPES = {"date_hour", "date_minute", "date_millisecond"}


def field_references(sql: str | None) -> list[str]:
    """The fields a LookML SQL block references, in order, without duplicates.

    ``${field::date}`` is a typed reference to ``field``. ``${TABLE}`` is the view's own table, not a field.
    """
    references: dict[str, None] = {}
    for chunk in (sql or "").split("${")[1:]:
        reference, closed, _ = chunk.partition("}")
        name = reference.partition("::")[0]
        if closed and name != "TABLE" and name.isidentifier():
            references.setdefault(name, None)
    return list(references)


def get_columns_from_model(model: LookmlModelExplore | LookMlView) -> list[Column]:
    """
    Obtain the column (measures and dimensions) from the models
    """
    columns = []
    all_fields = get_model_fields(model)
    for field in cast(Sequence[LookmlModelExploreField], all_fields):  # noqa: TC006
        type_ = LOOKER_TYPE_MAP.get(field.type, DataType.UNKNOWN)
        interval_base = (field.type or "").rstrip("0123456789")
        if type_ == DataType.UNKNOWN and interval_base != field.type and interval_base in INTERVAL_TIMEFRAME_TYPES:
            type_ = DataType.TIMESTAMP
        columns.append(
            Column(
                name=truncate_column_name(field.name),
                displayName=getattr(field, "label_short", None) or field.label,
                dataType=type_,
                # We cannot get the inner type from the sdk of .lkml
                arrayDataType=DataType.UNKNOWN if type_ == DataType.ARRAY else None,
                dataTypeDisplay=field.type,
                description=field.description,
            )
        )

    return columns


@singledispatch
def get_model_fields(model: LookmlModelExplore | LookMlView) -> list[LookmlModelExploreField | LookMlField]:
    raise NotImplementedError(f"Missing implementation for type {type(model)}")


@get_model_fields.register
def _(model: LookmlModelExplore) -> list[LookmlModelExploreField]:
    return (model.fields.dimensions or []) + (model.fields.measures or [])


@get_model_fields.register
def _(model: LookMlView) -> list[LookMlField]:
    fields = list(model.dimensions or [])
    # OpenMetadata rejects a whole data model with duplicate column names, so declared fields keep theirs.
    taken = {field.name for field in (*fields, *(model.measures or []))}
    extends_a_view = any(model.extends__all or [])
    for group in model.dimension_groups or []:
        if extends_a_view and group.type in (None, "time") and (group.timeframes is None or not group.sql):
            # Its type, timeframes or SQL may be inherited through `extends`, which is not resolved here.
            logger.debug("Skipping dimension group [%s] in view [%s]: may be inherited", group.name, model.name)
            continue
        if group.type not in (None, "time"):
            fields.append(group)
            continue
        for timeframe in dict.fromkeys(group.timeframes or DEFAULT_TIMEFRAMES):
            # Looker addresses the yesno timeframe by the group name without a suffix.
            name = group.name if timeframe == "yesno" else f"{group.name}_{timeframe}"
            if name in taken:
                logger.debug("Skipping [%s] in view [%s]: name already used", name, model.name)
                continue
            taken.add(name)
            label = group.label or group.name.replace("_", " ").title()
            if timeframe != "yesno":
                suffix = timeframe.replace("_", " ").title().replace(" Of ", " of ")
                label = f"{label} {suffix}"
            fields.append(
                group.model_copy(
                    update={
                        "name": name,
                        "label": label,
                        "type": "yesno" if timeframe == "yesno" else f"date_{timeframe}",
                        "sql": group.sql or f"${{TABLE}}.{group.name}",
                    }
                )
            )
    return fields + (model.measures or [])
