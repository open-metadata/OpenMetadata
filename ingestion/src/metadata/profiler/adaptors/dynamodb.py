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
from metadata.profiler.adaptors.nosql_adaptor import NoSQLAdaptor

if TYPE_CHECKING:
    from mypy_boto3_dynamodb.service_resource import DynamoDBServiceResource
else:
    DynamoDBServiceResource = None  # pylint: disable=invalid-name


MAX_EXPRESSION_BYTES = 4 * 1024
MAX_SUBSTITUTION_BYTES = 2 * 1024 * 1024


class DynamoDB(NoSQLAdaptor):
    """A DynamoDB client that serves as an adaptor for profiling data assets on DynamoDB"""

    def __init__(self, client: DynamoDBServiceResource):
        self.client = client

    def item_count(self, table: Table) -> int:
        table = self.client.Table(table.name.root)
        return table.item_count

    def scan(self, table: Table, columns: list[Column], limit: int) -> list[dict[str, any]]:
        dynamodb_table = self.client.Table(table.name.root)
        scan_kwargs: dict[str, Any] = {}
        requested_names = None
        if columns:
            unique_names = dict.fromkeys(column.name.root for column in columns)
            attribute_names = {f"#c{i}": name for i, name in enumerate(unique_names)}
            projection = ", ".join(attribute_names)
            if (
                len(projection.encode("utf-8")) > MAX_EXPRESSION_BYTES
                or sum(
                    len(alias.encode("utf-8")) + len(name.encode("utf-8")) for alias, name in attribute_names.items()
                )
                > MAX_SUBSTITUTION_BYTES
            ):
                requested_names = set(attribute_names.values())
            else:
                scan_kwargs["ProjectionExpression"] = projection
                scan_kwargs["ExpressionAttributeNames"] = attribute_names

        items = []
        while len(items) < limit:
            response = dynamodb_table.scan(Limit=limit - len(items), **scan_kwargs)
            if requested_names is None:
                items.extend(response["Items"])
            else:
                items.extend(
                    {name: value for name, value in item.items() if name in requested_names}
                    for item in response["Items"]
                )
            if not (last_key := response.get("LastEvaluatedKey")):
                break
            scan_kwargs["ExclusiveStartKey"] = last_key
        return items
