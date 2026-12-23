#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Unit tests for the DynamoDB NoSQL profiler adaptor."""

from uuid import uuid4

import boto3
import pytest
from botocore.stub import Stubber

from metadata.generated.schema.entity.data.table import Column, ColumnName, DataType, Table
from metadata.profiler.adaptors.dynamodb import DynamoDB


@pytest.fixture
def dynamodb():
    return boto3.resource(
        "dynamodb",
        region_name="us-east-1",
        aws_access_key_id="testing",
        aws_secret_access_key="testing",
    )


def test_scan_projects_requested_columns(dynamodb):
    table = Table(
        id=uuid4(),
        name="events",
        columns=[Column(name=ColumnName(name), dataType=DataType.STRING) for name in ("id", "size", "event.name")],
    )
    with Stubber(dynamodb.meta.client) as stubber:
        stubber.add_response(
            "scan",
            {"Items": [{"size": {"S": "small"}, "event.name": {"S": "created"}}]},
            {
                "TableName": "events",
                "Limit": 5,
                "ProjectionExpression": "#col0, #col1",
                "ExpressionAttributeNames": {"#col0": "size", "#col1": "event.name"},
            },
        )

        assert DynamoDB(dynamodb).scan(table, table.columns[1:], 5) == [{"size": "small", "event.name": "created"}]
        stubber.assert_no_pending_responses()


def test_scan_without_columns_preserves_full_scan(dynamodb):
    table = Table(id=uuid4(), name="events", columns=[])
    with Stubber(dynamodb.meta.client) as stubber:
        stubber.add_response(
            "scan",
            {"Items": [{"id": {"S": "event-1"}}]},
            {"TableName": "events", "Limit": 5},
        )

        assert DynamoDB(dynamodb).scan(table, [], 5) == [{"id": "event-1"}]
        stubber.assert_no_pending_responses()


def test_scan_filters_requested_columns_when_projection_is_too_large(dynamodb):
    table = Table(
        id=uuid4(),
        name="events",
        columns=[Column(name=ColumnName(f"field{i}"), dataType=DataType.STRING) for i in range(468)],
    )
    with Stubber(dynamodb.meta.client) as stubber:
        stubber.add_response(
            "scan",
            {"Items": [{"field0": {"S": "first"}, "field467": {"S": "last"}, "extra": {"S": "ignored"}}]},
            {"TableName": "events", "Limit": 5},
        )

        assert DynamoDB(dynamodb).scan(table, table.columns, 5) == [{"field0": "first", "field467": "last"}]
        stubber.assert_no_pending_responses()
