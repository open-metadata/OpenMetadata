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

from decimal import Decimal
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
                "ProjectionExpression": "#0,#1,#2",
                "ExpressionAttributeNames": {"#0": "id", "#1": "order", "#2": "profile.name"},
            },
        )

        assert DynamoDB(dynamodb_resource).scan(table, [*table.columns[:3], table.columns[0]], 2) == [
            {"id": "1", "order": "first", "profile.name": "Alice"}
        ]
        aws.assert_no_pending_responses()


@pytest.mark.parametrize("column_count", [468, 841])
def test_scan_wide_projection(dynamodb_resource, table, column_count):
    columns = [Column(name=f"attribute_{index}", dataType=DataType.STRING) for index in range(column_count)]
    attribute_names = {f"#{index}": column.name.root for index, column in enumerate(columns)}
    projection = ",".join(attribute_names)
    assert len(projection.encode("utf-8")) <= 4096
    item = {column.name.root: "value" for column in columns}

    with Stubber(dynamodb_resource.meta.client) as aws:
        aws.add_response(
            "scan",
            {"Items": [{name: {"S": value} for name, value in item.items()}]},
            {
                "TableName": "events",
                "Limit": 2,
                "ProjectionExpression": projection,
                "ExpressionAttributeNames": attribute_names,
            },
        )
        assert DynamoDB(dynamodb_resource).scan(table, columns, 2) == [item]
        aws.assert_no_pending_responses()


def test_sampler_projects_oversized_column_selection(dynamodb_resource, table):
    table.columns = [Column(name=f"attribute_{index}", dataType=DataType.STRING) for index in range(842)]
    with patch("metadata.sampler.nosql.sampler.get_ssl_connection", return_value=dynamodb_resource):
        sampler = NoSQLSampler(
            service_connection_config=DynamoDBConnection(awsConfig={"awsRegion": "us-east-1"}),
            ometa_client=MagicMock(),
            entity=table,
            config=DatabaseSamplerConfig(sample_data_count=2),
        )

    keys = [{"partition": {"S": "shared"}, "sort": {"N": str(index)}} for index in (2, 1)]
    key_schema = [
        {"AttributeName": "partition", "KeyType": "HASH"},
        {"AttributeName": "sort", "KeyType": "RANGE"},
    ]
    with Stubber(dynamodb_resource.meta.client) as aws:
        aws.add_response("describe_table", {"Table": {"ItemCount": 3}}, {"TableName": "events"})
        aws.add_response("describe_table", {"Table": {"KeySchema": key_schema}}, {"TableName": "events"})
        aws.add_response(
            "scan",
            {"Items": keys},
            {
                "TableName": "events",
                "Limit": 2,
                "ProjectionExpression": "#0,#1",
                "ExpressionAttributeNames": {"#0": "partition", "#1": "sort"},
            },
        )
        for key in keys:
            row_id = key["sort"]["N"]
            for group in (table.columns[:841], table.columns[841:]):
                names = {f"#{index}": column.name.root for index, column in enumerate(group)}
                projection = ",".join(names)
                assert len(projection.encode("utf-8")) <= 4096
                aws.add_response(
                    "get_item",
                    {"Item": {name: {"S": f"{row_id}:{name}"} for name in names.values()}},
                    {
                        "TableName": "events",
                        "Key": {"partition": "shared", "sort": Decimal(row_id)},
                        "ProjectionExpression": projection,
                        "ExpressionAttributeNames": names,
                    },
                )

        sample = sampler.fetch_sample_data(sampler.get_columns())
        assert [column.root for column in sample.columns] == [column.name.root for column in table.columns]
        assert sample.rows == [[f"{index}:{column.name.root}" for column in table.columns] for index in (2, 1)]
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
                "ProjectionExpression": "#0",
                "ExpressionAttributeNames": {"#0": "order"},
            },
        )

        sample = sampler.fetch_sample_data([SQALikeColumn(name="order", type=DataType.STRING)])
        assert [column.root for column in sample.columns] == ["order"]
        assert sample.rows == [["first"]]
        aws.assert_no_pending_responses()
