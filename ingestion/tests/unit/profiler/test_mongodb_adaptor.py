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
Unit tests for the MongoDB NoSQL profiler adaptor.
"""

import json
from datetime import datetime
from unittest.mock import MagicMock, patch
from uuid import uuid4

import pytest
from bson import Decimal128, ObjectId

from metadata.generated.schema.entity.data.table import (
    Column as EntityColumn,
)
from metadata.generated.schema.entity.data.table import (
    ColumnName,
    ColumnProfile,
    DataType,
    Table,
)
from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import (
    MongoDBConnection,
)
from metadata.generated.schema.type.basic import ProfileSampleType
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.samplingConfig import ProfileSampleConfig, SampleConfigType
from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
from metadata.profiler.adaptors.mongodb import Aggregation, AggregationFunction, MongoDB
from metadata.profiler.metrics.registry import Metrics
from metadata.sampler.models import SampleConfig
from metadata.sampler.nosql.sampler import NoSQLSampler
from metadata.sampler.sampler_config import DatabaseSamplerConfig
from metadata.utils.sqa_like_column import SQALikeColumn


def _make_table() -> Table:
    return Table(
        id=uuid4(),
        name="events",
        databaseSchema=EntityReference(
            id=uuid4(),
            name="analytics",
            type="databaseSchema",
        ),
        columns=[
            EntityColumn(
                name=ColumnName("ref_id"),
                dataType=DataType.INT,
            )
        ],
    )


@pytest.mark.parametrize(
    "names, expected_projection",
    [
        (["ref_id"], {"ref_id": 1, "_id": 0}),
        (["ref_id", "_id"], {"ref_id": 1, "_id": 1}),
        ([], None),
    ],
)
def test_scan_projects_requested_columns(names, expected_projection):
    client = MagicMock()
    columns = [EntityColumn(name=ColumnName(name), dataType=DataType.INT) for name in names]

    MongoDB(client).scan(_make_table(), columns, limit=2)

    client["analytics"]["events"].find.assert_called_once_with({}, projection=expected_projection)


@pytest.mark.parametrize(
    "names, documents, expected",
    [
        (
            ["user.name", "ref_id"],
            [
                {"_id": "1", "user.name": "alice", "ref_id": 1, "extra": "drop"},
                {"_id": "2", "ref_id": 2, "extra": "drop"},
            ],
            [{"user.name": "alice", "ref_id": 1}, {"ref_id": 2}],
        ),
        (
            ["a", "a.b"],
            [{"_id": "1", "a": 10, "a.b": 20, "other": 30}],
            [{"a": 10, "a.b": 20}],
        ),
        (
            ["$schema", "$id"],
            [{"_id": "1", "$schema": "https://example.com", "$id": "doc-1", "extra": "drop"}],
            [{"$schema": "https://example.com", "$id": "doc-1"}],
        ),
    ],
)
def test_scan_falls_back_to_client_side_projection_for_special_column_names(names, documents, expected):
    client = MagicMock()
    collection = client["analytics"]["events"]
    collection.find.return_value.limit.return_value = documents
    columns = [EntityColumn(name=ColumnName(name), dataType=DataType.STRING) for name in names]

    result = MongoDB(client).scan(_make_table(), columns, limit=2)

    assert result == expected
    collection.find.assert_called_once_with({}, projection=None)
    collection.find.return_value.limit.assert_called_once_with(2)


@pytest.mark.parametrize(
    "names, documents, expected",
    [
        (
            ["user.name", "ref_id"],
            [{"_id": "1", "user.name": "alice", "ref_id": 1, "extra": "drop"}],
            [{"user.name": "alice", "ref_id": 1}],
        ),
        (
            ["$schema", "ref_id"],
            [{"_id": "1", "$schema": "v1", "ref_id": 1, "extra": "drop"}],
            [{"$schema": "v1", "ref_id": 1}],
        ),
    ],
)
def test_custom_query_falls_back_to_client_side_projection_for_special_column_names(names, documents, expected):
    client = MagicMock()
    collection = client["analytics"]["events"]
    collection.find.return_value.limit.return_value = documents
    columns = [EntityColumn(name=ColumnName(name), dataType=DataType.STRING) for name in names]

    result = MongoDB(client).query(_make_table(), columns, '{"ref_id": 1}', limit=2)

    assert result == expected
    collection.find.assert_called_once_with({"ref_id": 1}, projection=None)
    collection.find.return_value.limit.assert_called_once_with(2)


@pytest.mark.parametrize(
    "sample_type, sample_size, expected_limit",
    [
        (ProfileSampleType.ROWS, 2, 2),
        (ProfileSampleType.PERCENTAGE, 50, 2),
        (ProfileSampleType.PERCENTAGE, 10, 1),
    ],
)
def test_custom_query_respects_sample_limit(sample_type, sample_size, expected_limit):
    client = MagicMock()
    collection = client["analytics"]["events"]
    records = [{"ref_id": i} for i in range(1, 6)]
    collection.count_documents.return_value = len(records)
    cursor = collection.find.return_value
    cursor.__iter__.return_value = records
    cursor.limit.side_effect = lambda limit: records[:limit]
    config = DatabaseSamplerConfig(
        sample_query='{"ref_id": {"$gte": 1}}',
        sample_config=SampleConfig(
            profileSampleConfig=ProfileSampleConfig(
                sampleConfigType=SampleConfigType.STATIC,
                config=StaticSamplingConfig(profileSample=sample_size, profileSampleType=sample_type),
            ),
        ),
    )

    with patch("metadata.sampler.nosql.sampler.get_ssl_connection", return_value=client):
        sampler = NoSQLSampler(
            service_connection_config=MongoDBConnection(hostPort="localhost:27017"),
            ometa_client=MagicMock(),
            entity=_make_table(),
            config=config,
        )

    result = sampler.fetch_sample_data(sampler.get_columns())

    assert result.rows == [[str(record["ref_id"])] for record in records[:expected_limit]]
    collection.find.assert_called_once_with({"ref_id": {"$gte": 1}}, projection={"ref_id": 1, "_id": 0})
    cursor.limit.assert_called_once_with(expected_limit)


@pytest.mark.parametrize(
    "query",
    [
        '{"$where": "return true"}',
        '{"$and": [{"ref_id": 1}, {"$or": [{"$where": "return true"}]}]}',
        '{"$expr": {"$eq": [1, 1]}}',
        '{"$expr": {"$function": {"body": "function() { return true; }", "args": [], "lang": "js"}}}',
        '{"items": {"$elemMatch": {"$accumulator": {}}}}',
        '{"$lookup": {}}',
        '{"\\u0024where": "return true"}',
    ],
)
def test_custom_query_rejects_unsupported_operators(query):
    client = MagicMock()
    table = _make_table()

    with pytest.raises(ValueError, match="Unsupported MongoDB filter operator"):
        MongoDB(client).query(table, table.columns, query, 2)

    client["analytics"]["events"].find.assert_not_called()


@pytest.mark.parametrize(
    "query_filter",
    [
        {},
        {"ref_id": 1},
        {
            "$and": [
                {"ref_id": {"$gte": 1, "$lt": 5}},
                {
                    "$or": [
                        {"metadata.source": {"$in": ["$where", "web"]}},
                        {"items": {"$elemMatch": {"active": True}}},
                    ]
                },
            ]
        },
        {"name": {"$regex": "^test", "$options": "i"}, "deleted": {"$exists": False}},
    ],
)
def test_custom_query_preserves_supported_filters(query_filter):
    client = MagicMock()
    collection = client["analytics"]["events"]
    records = [{"ref_id": 1}]
    collection.find.return_value.limit.return_value = records
    table = _make_table()

    result = MongoDB(client).query(table, table.columns, json.dumps(query_filter), 2)

    assert result == records
    collection.find.assert_called_once_with(query_filter, projection={"ref_id": 1, "_id": 0})


@pytest.mark.parametrize("query", ["[]", "null", "1", '"text"'])
def test_custom_query_requires_json_object(query):
    client = MagicMock()
    table = _make_table()

    with pytest.raises(ValueError, match="Input should be a valid dictionary"):
        MongoDB(client).query(table, table.columns, query, 2)

    client["analytics"]["events"].find.assert_not_called()


def test_count_uses_empty_document_alongside_field_accumulators():
    client = MagicMock()
    aggregation = Aggregation(
        database="analytics",
        collection="events",
        column="price",
        aggregations=[AggregationFunction.COUNT, AggregationFunction.SUM],
    )

    aggregation.to_executable(client)

    client["analytics"]["events"].aggregate.assert_called_once_with(
        [{"$group": {"_id": None, "count": {"$count": {}}, "sum": {"$sum": "$price"}}}]
    )


def test_get_aggregates_converts_bson_objectid_for_column_profile():
    """BSON ObjectId returned by $max/$min is converted to str so ColumnProfile validates."""
    oid = ObjectId("6ab390a1a18f334597a476ff")
    client = MagicMock()
    client["analytics"]["events"].aggregate.return_value = [
        {"_id": None, "min": 10, "max": oid, "sum": 10, "mean": 10.0}
    ]

    adaptor = MongoDB(client)
    table = _make_table()
    column = SQALikeColumn(name="ref_id", type=DataType.INT)

    agg_functions = [
        metric(column).nosql_fn(adaptor)(table)
        for metric in (
            Metrics.min.value,
            Metrics.max.value,
            Metrics.sum.value,
            Metrics.mean.value,
        )
    ]
    result = adaptor.get_aggregates(table, column, agg_functions)

    assert result == {
        "min": 10,
        "max": "6ab390a1a18f334597a476ff",
        "sum": 10,
        "mean": 10.0,
    }

    profile = ColumnProfile(
        name="ref_id",
        timestamp=1700000000000,
        **result,
    )
    assert profile.min == 10
    assert profile.max == "6ab390a1a18f334597a476ff"
    assert profile.sum == 10.0
    assert profile.mean == 10.0


def test_get_aggregates_normalizes_decimal128_and_datetime():
    """Decimal128 values are converted to float (or None for NaN) and datetime is preserved."""
    now = datetime(2026, 5, 1, 12, 30, 0)
    client = MagicMock()
    client["analytics"]["events"].aggregate.return_value = [
        {
            "_id": None,
            "min": Decimal128("12.50"),
            "max": now,
            "sum": Decimal128("NaN"),
            "mean": None,
        }
    ]

    adaptor = MongoDB(client)
    table = _make_table()
    column = SQALikeColumn(name="amount", type=DataType.DECIMAL)

    result = adaptor.get_aggregates(
        table,
        column,
        [
            AggregationFunction.MIN,
            AggregationFunction.MAX,
            AggregationFunction.SUM,
            AggregationFunction.MEAN,
        ],
    )

    assert result == {
        "min": 12.5,
        "max": now,
        "sum": None,
        "mean": None,
    }

    profile = ColumnProfile(
        name="amount",
        timestamp=1700000000000,
        **result,
    )
    assert profile.min == 12.5
    assert profile.sum is None


def test_get_aggregates_empty_collection_returns_empty_dict():
    """An empty aggregation result returns an empty dict instead of raising IndexError."""
    client = MagicMock()
    client["analytics"]["events"].aggregate.return_value = []

    adaptor = MongoDB(client)
    table = _make_table()
    column = SQALikeColumn(name="ref_id", type=DataType.INT)

    assert adaptor.get_aggregates(table, column, [AggregationFunction.MAX]) == {}


def test_normalize_aggregate_value_decimal128_overflow_to_none():
    """A finite Decimal128 beyond the float64 range normalizes to None, not inf."""
    assert MongoDB._normalize_aggregate_value(Decimal128("1E+400")) is None
    assert MongoDB._normalize_aggregate_value(Decimal128("-1E+400")) is None


def test_normalize_aggregate_value_nonfinite_float_passthrough_to_none():
    """A non-finite Python float (e.g. a stored BSON double inf/nan) normalizes to None."""
    assert MongoDB._normalize_aggregate_value(float("inf")) is None
    assert MongoDB._normalize_aggregate_value(float("-inf")) is None
    assert MongoDB._normalize_aggregate_value(float("nan")) is None


def test_get_aggregates_decimal128_overflow_serializes_to_valid_json():
    """An over-range Decimal128 aggregate does not break the table-profile publish.

    Reproduces issue #36947's failure class: a finite Decimal128 whose magnitude
    exceeds the float64 range used to convert to ``inf``, which ``json.dumps``
    serializes as the non-standard ``Infinity`` token that the OpenMetadata
    server's strict Jackson mapper rejects, dropping the whole collection's
    profile. After the fix the aggregate normalizes to None and the serialized
    ColumnProfile is standard-compliant JSON.
    """

    def raise_on_non_standard(value: str) -> float:
        raise ValueError(f"non-standard JSON token: {value}")

    client = MagicMock()
    client["analytics"]["events"].aggregate.return_value = [
        {
            "_id": None,
            "min": Decimal128("1E+400"),
            "max": Decimal128("-1E+400"),
            "sum": Decimal128("1E+400"),
            "mean": Decimal128("1E+400"),
        }
    ]

    adaptor = MongoDB(client)
    table = _make_table()
    column = SQALikeColumn(name="amount", type=DataType.DECIMAL)

    result = adaptor.get_aggregates(
        table,
        column,
        [
            AggregationFunction.MIN,
            AggregationFunction.MAX,
            AggregationFunction.SUM,
            AggregationFunction.MEAN,
        ],
    )

    assert result == {"min": None, "max": None, "sum": None, "mean": None}

    profile = ColumnProfile(
        name="amount",
        timestamp=1700000000000,
        **result,
    )
    payload = profile.model_dump_json(exclude_unset=True, exclude_none=True)

    assert "Infinity" not in payload
    assert "NaN" not in payload
    parsed = json.loads(payload, parse_constant=raise_on_non_standard)
    assert parsed["name"] == "amount"


def test_get_aggregates_nonfinite_bson_double_serializes_to_valid_json():
    """A non-finite BSON double does not break the table-profile publish.

    A stored ``inf``/``nan`` BSON double returned by ``$min``/``$max`` used to
    pass straight through the float branch; after the fix it normalizes to None.
    """

    def raise_on_non_standard(value: str) -> float:
        raise ValueError(f"non-standard JSON token: {value}")

    client = MagicMock()
    client["analytics"]["events"].aggregate.return_value = [
        {
            "_id": None,
            "min": float("-inf"),
            "max": float("inf"),
            "sum": float("nan"),
            "mean": float("inf"),
        }
    ]

    adaptor = MongoDB(client)
    table = _make_table()
    column = SQALikeColumn(name="amount", type=DataType.FLOAT)

    result = adaptor.get_aggregates(
        table,
        column,
        [
            AggregationFunction.MIN,
            AggregationFunction.MAX,
            AggregationFunction.SUM,
            AggregationFunction.MEAN,
        ],
    )

    assert result == {"min": None, "max": None, "sum": None, "mean": None}

    profile = ColumnProfile(
        name="amount",
        timestamp=1700000000000,
        **result,
    )
    payload = profile.model_dump_json(exclude_unset=True, exclude_none=True)

    assert "Infinity" not in payload
    assert "NaN" not in payload
    json.loads(payload, parse_constant=raise_on_non_standard)
