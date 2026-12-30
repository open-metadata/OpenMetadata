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

"""Regression tests for replaying binary predicates on PostgreSQL."""

from sqlalchemy import Column, Integer, MetaData, Table, create_engine, text
from sqlalchemy.orm import Session

from metadata.data_quality.validations.mixins.failed_row_sampler_mixin import (
    SQARowSamplerMixin,
)
from metadata.profiler.orm.types.custom_hex_byte_string import HexByteString
from metadata.profiler.processor.runner import QueryRunner


def test_failed_row_sampler_binary_inspection_query_matches_sample(postgres_container):
    engine = create_engine(postgres_container.get_connection_url())
    try:
        with engine.begin() as conn:
            conn.execute(text("CREATE TEMP TABLE binary_literal_test (id INTEGER, payload BYTEA)"))
            conn.execute(
                text("INSERT INTO binary_literal_test VALUES (:id, :payload)"),
                [{"id": 1, "payload": b"test"}, {"id": 2, "payload": b"74657374"}],
            )
            dataset = Table(
                "binary_literal_test",
                MetaData(),
                Column("id", Integer),
                Column("payload", HexByteString()),
            )

            class Validator(SQARowSamplerMixin):
                def __init__(self, runner):
                    self.runner = runner

                def filter(self):
                    return {"filters": [(dataset.c.payload, "in", [b"test"])], "or_filter": False}

            with Session(bind=conn) as session:
                validator = Validator(QueryRunner(session, dataset, dataset))
                columns, rows = validator._get_failed_rows_sample()
                inspection_ids = conn.execute(text(validator._inspection_query)).scalars().all()

            assert columns == ["id", "payload"]
            assert [row[0] for row in rows] == inspection_ids == [1]
    finally:
        engine.dispose()
