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
"""Unit tests for the DynamoDB NoSQL profiler adaptor."""

from unittest.mock import MagicMock, patch
from uuid import uuid4

import boto3
import pytest
from botocore.stub import Stubber

from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.connections.database.dynamoDBConnection import DynamoDBConnection
from metadata.profiler.adaptors.dynamodb import DynamoDB
from metadata.sampler.nosql.sampler import NoSQLSampler
from metadata.sampler.sampler_config import DatabaseSamplerConfig
from metadata.utils.sqa_like_column import SQALikeColumn


@pytest.fixture
def dynamodb_resource():
    return boto3.resource(
        "dynamodb",
        region_name="us-east-1",
        aws_access_key_id="testing",
        aws_secret_access_key="testing",
    )


@pytest.fixture
def table():
    return Table(
        id=uuid4(),
        name="events",
        columns=[Column(name=name, dataType=DataType.STRING) for name in ("id", "order", "profile.name", "secret")],
    )


def test_scan_projects_requested_attributes(dynamodb_resource, table):
    with Stubber(dynamodb_resource.meta.client) as aws:
        aws.add_response(
            "scan",
            {"Items": [{"id": {"S": "1"}, "order": {"S": "first"}, "profile.name": {"S": "Alice"}}]},
            {
                "TableName": "events",
                "Limit": 2,
                "ProjectionExpression": "#col0, #col1, #col2",
                "ExpressionAttributeNames": {"#col0": "id", "#col1": "order", "#col2": "profile.name"},
            },
        )

        assert DynamoDB(dynamodb_resource).scan(table, [*table.columns[:3], table.columns[0]], 2) == [
            {"id": "1", "order": "first", "profile.name": "Alice"}
        ]
        aws.assert_no_pending_responses()


def test_scan_without_columns_does_not_fetch_items(dynamodb_resource, table):
    with Stubber(dynamodb_resource.meta.client):
        assert DynamoDB(dynamodb_resource).scan(table, [], 2) == []


def test_sampler_projects_only_selected_columns(dynamodb_resource, table):
    with patch("metadata.sampler.nosql.sampler.get_ssl_connection", return_value=dynamodb_resource):
        sampler = NoSQLSampler(
            service_connection_config=DynamoDBConnection(awsConfig={"awsRegion": "us-east-1"}),
            ometa_client=MagicMock(),
            entity=table,
            config=DatabaseSamplerConfig(sample_data_count=2),
        )

    with Stubber(dynamodb_resource.meta.client) as aws:
        aws.add_response("describe_table", {"Table": {"ItemCount": 3}}, {"TableName": "events"})
        aws.add_response(
            "scan",
            {"Items": [{"order": {"S": "first"}}]},
            {
                "TableName": "events",
                "Limit": 2,
                "ProjectionExpression": "#col0",
                "ExpressionAttributeNames": {"#col0": "order"},
            },
        )

        sample = sampler.fetch_sample_data([SQALikeColumn(name="order", type=DataType.STRING)])
        assert [column.root for column in sample.columns] == ["order"]
        assert sample.rows == [["first"]]
        aws.assert_no_pending_responses()
