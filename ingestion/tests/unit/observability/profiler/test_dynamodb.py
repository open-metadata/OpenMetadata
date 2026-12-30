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
"""Tests for DynamoDB sampling and projection limits."""

from unittest.mock import Mock, call, patch

import pytest

from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.generated.schema.entity.services.connections.database.dynamoDBConnection import DynamoDBConnection
from metadata.generated.schema.security.credentials.awsCredentials import AWSCredentials
from metadata.generated.schema.type.basic import ProfileSampleType
from metadata.generated.schema.type.samplingConfig import ProfileSampleConfig, SampleConfigType
from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
from metadata.profiler.adaptors.dynamodb import DynamoDB
from metadata.sampler.models import SampleConfig
from metadata.sampler.nosql.sampler import NoSQLSampler
from metadata.sampler.sampler_config import DatabaseSamplerConfig
from metadata.utils.sqa_like_column import SQALikeColumn


@pytest.mark.parametrize("column_count", [1, 700], ids=["projected", "local-filter"])
def test_scan_continues_until_sample_limit(base_table, column_count):
    columns = [Column(name=f"col{i}", dataType=DataType.STRING) for i in range(column_count)]
    client = Mock()
    scan = client.Table.return_value.scan
    projection = {}
    extra = {"id": "unrequested"}
    if column_count == 1:
        projection = {"ProjectionExpression": "#c0", "ExpressionAttributeNames": {"#c0": "col0"}}
        extra = {}
    scan.side_effect = [
        {"Items": [{"col0": "first", **extra}], "LastEvaluatedKey": {"id": "1"}},
        {"Items": [{"col0": "second", **extra}], "LastEvaluatedKey": {"id": "2"}},
    ]

    assert DynamoDB(client).scan(base_table, columns, limit=2) == [{"col0": "first"}, {"col0": "second"}]
    assert scan.call_args_list == [
        call(Limit=2, **projection),
        call(Limit=1, ExclusiveStartKey={"id": "1"}, **projection),
    ]


def test_scan_falls_back_when_substitutions_exceed_limit(base_table):
    # 600 aliases fit in 4 KiB, but their names and keys together exceed 2 MiB.
    names = [f"{i:04d}" + "é" * 1744 for i in range(600)]
    columns = [Column(name=name, dataType=DataType.STRING) for name in names]
    client = Mock()
    scan = client.Table.return_value.scan
    scan.return_value = {"Items": [{names[0]: "value", "id": "1"}, {"id": "2"}]}

    assert DynamoDB(client).scan(base_table, columns, limit=2) == [{names[0]: "value"}, {}]
    scan.assert_called_once_with(Limit=2)


@pytest.mark.parametrize(
    ("profile_sample_type", "profile_sample", "expected_limit"),
    [
        (ProfileSampleType.ROWS, None, 5),
        (ProfileSampleType.ROWS, 2, 2),
        (ProfileSampleType.PERCENTAGE, 25, 2),
        (ProfileSampleType.PERCENTAGE, 5, 1),
    ],
)
def test_sampler_resolves_row_limit(base_table, profile_sample_type, profile_sample, expected_limit):
    client = Mock()
    dynamodb_table = client.Table.return_value
    dynamodb_table.item_count = 10
    dynamodb_table.scan.return_value = {"Items": [{"foo": "value"}]}
    config = DatabaseSamplerConfig(
        sample_data_count=5,
        sample_config=SampleConfig(
            profileSampleConfig=ProfileSampleConfig(
                sampleConfigType=SampleConfigType.STATIC,
                config=StaticSamplingConfig(profileSample=profile_sample, profileSampleType=profile_sample_type),
            )
        ),
    )
    with patch("metadata.sampler.nosql.sampler.get_ssl_connection", return_value=client):
        sampler = NoSQLSampler(
            service_connection_config=DynamoDBConnection(awsConfig=AWSCredentials(awsRegion="us-east-1")),
            ometa_client=Mock(),
            entity=base_table,
            config=config,
        )

    sample = sampler.fetch_sample_data([SQALikeColumn(name="foo", type=DataType.STRING)])

    assert sample.rows == [["value"]]
    dynamodb_table.scan.assert_called_once_with(
        Limit=expected_limit, ProjectionExpression="#c0", ExpressionAttributeNames={"#c0": "foo"}
    )
