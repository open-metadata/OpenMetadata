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

from typing import TYPE_CHECKING, Any

from metadata.generated.schema.entity.data.table import Column, Table
from metadata.ingestion.ometa.utils import model_str
from metadata.profiler.adaptors.nosql_adaptor import NoSQLAdaptor

if TYPE_CHECKING:
    from mypy_boto3_dynamodb.service_resource import DynamoDBServiceResource
else:
    DynamoDBServiceResource = None  # pylint: disable=invalid-name


class DynamoDB(NoSQLAdaptor):
    """A DynamoDB client that serves as an adaptor for profiling data assets on DynamoDB"""

    def __init__(self, client: DynamoDBServiceResource):
        self.client = client

    def item_count(self, table: Table) -> int:
        table = self.client.Table(table.name.root)
        return table.item_count

    def scan(self, table: Table, columns: list[Column], limit: int) -> list[dict[str, any]]:
        table = self.client.Table(table.name.root)
        scan_kwargs: dict[str, Any] = {"Limit": limit}
        if columns:
            attribute_names = {f"#col{index}": model_str(column.name) for index, column in enumerate(columns)}
            projection = ", ".join(attribute_names)
            if len(projection.encode("utf-8")) > 4096:
                # DynamoDB limits expressions to 4 KB; filter wide scans locally.
                requested_names = set(attribute_names.values())
                response = table.scan(**scan_kwargs)
                return [
                    {name: value for name, value in item.items() if name in requested_names}
                    for item in response["Items"]
                ]
            scan_kwargs["ProjectionExpression"] = projection
            scan_kwargs["ExpressionAttributeNames"] = attribute_names
        response = table.scan(**scan_kwargs)
        return response["Items"]
