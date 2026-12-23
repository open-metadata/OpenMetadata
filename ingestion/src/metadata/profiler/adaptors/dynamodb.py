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
DyanmoDB adaptor for the NoSQL profiler.
"""

from typing import TYPE_CHECKING, TypedDict

from metadata.generated.schema.entity.data.table import Column, Table
from metadata.ingestion.ometa.utils import model_str
from metadata.profiler.adaptors.nosql_adaptor import NoSQLAdaptor

if TYPE_CHECKING:
    from mypy_boto3_dynamodb.service_resource import DynamoDBServiceResource
else:
    DynamoDBServiceResource = None  # pylint: disable=invalid-name


# 841 comma-separated numeric aliases fit within DynamoDB's 4 KiB expression limit.
MAX_PROJECTION_COLUMNS = 841


class Projection(TypedDict):
    ProjectionExpression: str
    ExpressionAttributeNames: dict[str, str]


def _projection(column_names: list[str]) -> Projection:
    attribute_names = {f"#{index}": name for index, name in enumerate(column_names)}
    return {
        "ProjectionExpression": ",".join(attribute_names),
        "ExpressionAttributeNames": attribute_names,
    }


class DynamoDB(NoSQLAdaptor):
    """A DynamoDB client that serves as an adaptor for profiling data assets on DynamoDB"""

    def __init__(self, client: DynamoDBServiceResource):
        self.client = client

    def item_count(self, table: Table) -> int:
        table = self.client.Table(table.name.root)
        return table.item_count

    def scan(self, table: Table, columns: list[Column], limit: int) -> list[dict[str, any]]:
        if not columns:
            return []

        column_names = list(dict.fromkeys(model_str(column.name) for column in columns))
        table = self.client.Table(table.name.root)
        if len(column_names) <= MAX_PROJECTION_COLUMNS:
            return table.scan(Limit=limit, **_projection(column_names))["Items"]

        # Independent scans can return different rows. Read each projection for the same sampled keys.
        keys = table.scan(
            Limit=limit,
            **_projection([key["AttributeName"] for key in table.key_schema]),
        )["Items"]
        projections = [
            _projection(column_names[start : start + MAX_PROJECTION_COLUMNS])
            for start in range(0, len(column_names), MAX_PROJECTION_COLUMNS)
        ]
        items = []
        for key in keys:
            item = {}
            for projection in projections:
                response = table.get_item(Key=key, **projection)
                if "Item" not in response:
                    break  # The sampled item was deleted before all its attributes could be read.
                item.update(response["Item"])
            else:
                items.append(item)
        return items
