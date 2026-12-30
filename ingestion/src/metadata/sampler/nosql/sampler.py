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
"""NoSQL Sampler"""

from metadata.generated.schema.entity.data.table import TableData
from metadata.generated.schema.type.basic import ProfileSampleType
from metadata.profiler.adaptors.factory import factory
from metadata.profiler.adaptors.nosql_adaptor import NoSQLAdaptor
from metadata.sampler.sampler_config import DatabaseSamplerConfig
from metadata.sampler.sampler_interface import SamplerInterface
from metadata.utils.constants import SAMPLE_DATA_DEFAULT_COUNT
from metadata.utils.sqa_like_column import SQALikeColumn
from metadata.utils.ssl_manager import get_ssl_connection


class NoSQLSampler(SamplerInterface):
    """NoSQL generic implementation for the sampler"""

    client: NoSQLAdaptor

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        db_config = kwargs.get("config") or DatabaseSamplerConfig()
        self.connection = get_ssl_connection(self.service_connection_config)
        self.sample_query: str | None = db_config.sample_query
        self.client = self.get_client()

    @property
    def raw_dataset(self):
        return self.entity

    def get_client(self):
        return factory.create(
            self.service_connection_config.__class__.__name__,
            client=self.connection,
        )

    def _rdn_sample_from_user_query(self) -> list[dict[str, any]]:
        """
        Get random sample from user query
        """
        limit = self._get_limit()
        if limit is not None and limit > 0:
            # A positive fractional sample must not become an unbounded MongoDB query.
            limit = max(1, int(limit))
        return self.client.query(self.raw_dataset, self.raw_dataset.columns, self.sample_query, limit)  # pyright: ignore[reportAttributeAccessIssue]

    def _fetch_sample_data_from_user_query(self) -> TableData:
        """
        Fetch sample data based on a user query. Assuming the enging has one (example: MongoDB)
        If the engine does not support a custom query, an error will be raised.
        """
        records = self._rdn_sample_from_user_query()
        columns = [SQALikeColumn(name=column.name.root, type=column.dataType) for column in self.raw_dataset.columns]  # pyright: ignore[reportAttributeAccessIssue]
        rows, cols = self.transpose_records(records, columns)
        return TableData(
            rows=[[self._truncate_cell(str(cell)) for cell in row] for row in rows],
            columns=[c.name for c in cols],
        )

    def get_dataset(self, **__):
        """No randomization for NoSQL"""

    def fetch_sample_data(self, columns: list[SQALikeColumn]) -> TableData:
        if self.sample_query:
            return self._fetch_sample_data_from_user_query()
        return self._fetch_sample_data(columns)

    def _fetch_sample_data(self, columns: list[SQALikeColumn]) -> TableData:
        """
        returns sampled ometa dataframes
        """
        limit = self._get_limit()
        selected_names = {column.name for column in columns}
        catalog_columns = self.raw_dataset.columns  # pyright: ignore[reportAttributeAccessIssue]
        scan_columns = [column for column in catalog_columns if column.name.root in selected_names]
        if {column.name.root for column in scan_columns} != selected_names:
            scan_columns = []
        records = self.client.scan(self.raw_dataset, scan_columns, limit)
        rows, cols = self.transpose_records(records, columns)
        return TableData(
            rows=[[self._truncate_cell(str(cell)) for cell in row] for row in rows],
            columns=[col.name for col in cols],
        )

    def _get_limit(self) -> int:
        num_rows = self._row_count if self._row_count is not None else self._get_asset_row_count()
        static = self._resolve_sample_config
        if static and static.profileSampleType == ProfileSampleType.PERCENTAGE:
            limit = num_rows * ((static.profileSample or 100) / 100)
        elif static and static.profileSampleType == ProfileSampleType.ROWS and static.profileSample is not None:
            limit = static.profileSample
        else:
            limit = self.sample_limit
        # A zero limit leaves MongoDB queries unbounded and is invalid for DynamoDB scans.
        return 1 if 0 < limit < 1 else int(limit)

    def _get_asset_row_count(self) -> int:
        """Get the total number of rows in the asset.

        Returns:
            int: The total number of rows in the asset.
        """
        self._row_count = self.client.item_count(self.raw_dataset)  # type: ignore
        if not self._row_count:
            self._row_count = SAMPLE_DATA_DEFAULT_COUNT

        return self._row_count

    @staticmethod
    def transpose_records(
        records: list[dict[str, any]],
        columns: list[SQALikeColumn],
    ) -> tuple[list[list[any]], list[SQALikeColumn]]:
        rows = []
        for record in records:
            row = []
            for column in columns:
                row.append(record.get(column.name))  # noqa: PERF401
            rows.append(row)
        return rows, columns

    def get_columns(self) -> list[SQALikeColumn | None]:
        return [SQALikeColumn(name=c.name.root, type=c.dataType) for c in self.raw_dataset.columns]  # pyright: ignore[reportAttributeAccessIssue]
