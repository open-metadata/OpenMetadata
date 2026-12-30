#  Copyright 2024 Collate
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
MongoDB adaptor for the NoSQL profiler.
"""

import json
import math
from datetime import date, datetime, time
from enum import Enum
from typing import TYPE_CHECKING, Any

from pydantic import BaseModel, Field

from metadata.generated.schema.entity.data.table import Column, Table
from metadata.profiler.adaptors.nosql_adaptor import NoSQLAdaptor
from metadata.utils.sqa_like_column import SQALikeColumn

# pylint: disable=invalid-name
if TYPE_CHECKING:
    from pymongo import MongoClient
    from pymongo.command_cursor import CommandCursor
    from pymongo.cursor import Cursor
else:
    MongoClient = None
    CommandCursor = None
    Cursor = None


# Allow declarative find predicates and their options, excluding $where and
# $expr because they can execute server-side JavaScript.
_ALLOWED_FILTER_OPERATORS = frozenset(
    {
        "$all",
        "$and",
        "$bitsAllClear",
        "$bitsAllSet",
        "$bitsAnyClear",
        "$bitsAnySet",
        "$box",
        "$caseSensitive",
        "$center",
        "$centerSphere",
        "$comment",
        "$diacriticSensitive",
        "$elemMatch",
        "$eq",
        "$exists",
        "$geoIntersects",
        "$geoWithin",
        "$geometry",
        "$gt",
        "$gte",
        "$in",
        "$jsonSchema",
        "$language",
        "$lt",
        "$lte",
        "$maxDistance",
        "$minDistance",
        "$mod",
        "$ne",
        "$near",
        "$nearSphere",
        "$nin",
        "$nor",
        "$not",
        "$options",
        "$or",
        "$polygon",
        "$regex",
        "$sampleRate",
        "$search",
        "$size",
        "$text",
        "$type",
    }
)


class AggregationFunction(Enum):
    SUM = "$sum"
    MEAN = "$avg"
    COUNT = "$count"
    MAX = "$max"
    MIN = "$min"


class Executable(BaseModel):
    def to_executable(self, client: MongoClient) -> "CommandCursor | Cursor":
        raise NotImplementedError


class Query(Executable):
    database: str
    collection: str
    columns: list[Column] = Field(default_factory=list)
    filter: dict = Field(default_factory=dict)
    limit: int | None = None

    @property
    def requires_client_side_projection(self) -> bool:
        return any("." in column.name.root or column.name.root.startswith("$") for column in self.columns)

    def to_executable(self, client: MongoClient) -> Cursor:
        db = client[self.database]
        collection = db[self.collection]
        projection = None
        if self.columns and not self.requires_client_side_projection:
            projection = {column.name.root: 1 for column in self.columns}
            projection.setdefault("_id", 0)
        query = collection.find(self.filter, projection=projection)
        if self.limit:
            query = query.limit(self.limit)
        return query


class Aggregation(Executable):
    database: str
    collection: str
    column: str
    aggregations: list[AggregationFunction]

    def to_executable(self, client: MongoClient) -> CommandCursor:
        db = client[self.database]
        collection = db[self.collection]
        accumulators = {
            func.name.lower(): {func.value: {} if func is AggregationFunction.COUNT else f"${self.column}"}
            for func in self.aggregations
        }
        return collection.aggregate([{"$group": {"_id": None, **accumulators}}])


class MongoDB(NoSQLAdaptor):
    """A MongoDB client that serves as an adaptor for profiling data assets on MongoDB"""

    def __init__(self, client: MongoClient):
        self.client = client

    def item_count(self, table: Table) -> int:
        db = self.client[table.databaseSchema.name]
        collection = db[table.name.root]
        return collection.count_documents({})

    def scan(self, table: Table, columns: list[Column], limit: int) -> list[dict[str, any]]:
        return self.execute(
            Query(
                database=table.databaseSchema.name,
                collection=table.name.root,
                columns=columns,
                limit=limit,
            )
        )

    def query(self, table: Table, columns: list[Column], query: any, limit: int) -> list[dict[str, any]]:
        try:
            json_query = json.loads(query, object_hook=self._validate_filter_operators)
        except json.JSONDecodeError:
            raise ValueError("Invalid JSON query")  # noqa: B904
        return self.execute(
            Query(
                database=table.databaseSchema.name,
                collection=table.name.root,
                filter=json_query,
                columns=columns,
                limit=limit,
            )
        )

    @staticmethod
    def _validate_filter_operators(query_filter: dict[str, Any]) -> dict[str, Any]:
        for key in query_filter:
            if key.startswith("$") and key not in _ALLOWED_FILTER_OPERATORS:
                raise ValueError(f"Unsupported MongoDB filter operator: {key}")
        return query_filter

    @staticmethod
    def _normalize_aggregate_value(
        value: Any,
    ) -> int | float | str | datetime | date | time | None:
        """Convert BSON aggregate values without a ColumnProfile representation."""
        if value is None:
            return None
        if hasattr(value, "to_decimal"):
            decimal_value = value.to_decimal()
            if not decimal_value.is_finite():
                return None
            converted = float(decimal_value)
            return converted if math.isfinite(converted) else None
        if isinstance(value, (int, float, str, datetime, date, time)):
            if isinstance(value, float) and not math.isfinite(value):
                return None
            return value
        return str(value)

    def get_aggregates(
        self,
        table: Table,
        column: SQALikeColumn,
        aggregate_functions: list[AggregationFunction],
    ) -> dict[str, int | float | str | datetime | date | time | None]:
        """
        Get the aggregate functions for a column in a table
        Returns:
            Dict[str, Union[int, float]]: A dictionary of the aggregate functions
            Example:
            {
                "sum": 100,
                "avg": 50,
                "count": 2,
                "max": 75,
                "min": 25
            }
        """
        rows = self.execute(
            Aggregation(
                database=table.databaseSchema.name,
                collection=table.name.root,
                column=column.name,
                aggregations=aggregate_functions,
            )
        )
        if not rows:
            return {}
        return {k: self._normalize_aggregate_value(v) for k, v in rows[0].items() if k != "_id"}

    def sum(self, table: Table, column: SQALikeColumn) -> AggregationFunction:
        return AggregationFunction.SUM

    def mean(self, table: Table, column: SQALikeColumn) -> AggregationFunction:
        return AggregationFunction.MEAN

    def max(self, table: Table, column: SQALikeColumn) -> AggregationFunction:
        return AggregationFunction.MAX

    def min(self, table: Table, column: SQALikeColumn) -> AggregationFunction:
        return AggregationFunction.MIN

    def execute(self, query: Executable) -> list[dict[str, any]]:
        records = list(query.to_executable(self.client))
        if isinstance(query, Query) and query.requires_client_side_projection:
            requested_names = {column.name.root for column in query.columns}
            return [{name: value for name, value in record.items() if name in requested_names} for record in records]
        return records
