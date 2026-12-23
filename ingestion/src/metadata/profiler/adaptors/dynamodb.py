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

from typing import TYPE_CHECKING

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
        if not columns:
            return []

        column_names = dict.fromkeys(model_str(column.name) for column in columns)
        attribute_names = {f"#{index}": name for index, name in enumerate(column_names)}
        projection = ",".join(attribute_names)
        if len(projection.encode("utf-8")) > 4096:
            raise ValueError("DynamoDB projection exceeds the 4096-byte expression limit; select fewer columns")
        table = self.client.Table(table.name.root)
        response = table.scan(
            Limit=limit,
            ProjectionExpression=projection,
            ExpressionAttributeNames=attribute_names,
        )
        return response["Items"]
