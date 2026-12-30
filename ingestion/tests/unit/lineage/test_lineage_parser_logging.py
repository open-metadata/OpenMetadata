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
"""LineageParser diagnostics carry the query hash, never the query's text."""

import logging

import pytest

from metadata.ingestion.lineage.masker import exception_frames
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.utils.logger import METADATA_LOGGER, ingestion_logger, utils_logger

SECRETS = ("hunter2-secret", "8675309", "4242.17")


@pytest.fixture()
def debug_logs(caplog):
    with (
        caplog.at_level(logging.DEBUG),
        caplog.at_level(logging.DEBUG, logger=ingestion_logger().name),
        caplog.at_level(logging.DEBUG, logger=utils_logger().name),
    ):
        yield caplog


def _metadata_log_text(caplog):
    return "\n".join(record.getMessage() for record in caplog.records if record.name.startswith(METADATA_LOGGER))


@pytest.mark.parametrize(
    "query, dialect",
    [
        ("select * from s.orders where token = 'hunter2-secret' and id = 8675309 and amount > 4242.17", Dialect.MYSQL),
        ("selec ((( from s.orders where token = 'hunter2-secret' and id = 8675309 and amount > 4242.17", Dialect.ANSI),
        (
            "select o.id from s.orders o join s.items i on o.id = i.order_id"
            " where o.token = 'hunter2-secret' and i.n = 8675309 and i.amount > 4242.17",
            Dialect.POSTGRES,
        ),
    ],
)
def test_lineage_parser_logs_no_query_text(debug_logs, query, dialect):
    parser = LineageParser(query, dialect)
    _ = parser.involved_tables, parser.column_lineage, parser.table_joins
    assert f"[{LineageParser.get_query_hash(query)}" in _metadata_log_text(debug_logs)
    for secret in SECRETS:
        assert secret not in _metadata_log_text(debug_logs)
        assert secret not in (parser.query_parsing_failure_reason or "")


def _fail_quoting_the_query():
    message = "near " + SECRETS[0]
    raise ValueError(message)


def test_exception_frames_keep_the_type_and_location_but_not_the_message():
    try:
        _fail_quoting_the_query()
    except ValueError as exc:
        frames = exception_frames(exc)
    assert frames.startswith("ValueError\n")
    assert "_fail_quoting_the_query" in frames
    assert "hunter2-secret" not in frames
