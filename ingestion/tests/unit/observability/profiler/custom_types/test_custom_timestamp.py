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

"""Tests for the CustomTimestamp result conversion."""

from datetime import datetime

import pytest
from sqlalchemy.dialects import mssql, postgresql

from metadata.profiler.orm.types.custom_timestamp import CustomTimestamp


@pytest.mark.parametrize(
    ("rowversion", "expected"),
    [
        ("0000000000000000", 0),
        ("0000000000000001", 1),
        ("0000000000000100", 256),
        ("8000000000000000", 2**63),
    ],
)
def test_mssql_rowversion_is_decoded_as_big_endian(rowversion, expected):
    assert CustomTimestamp().process_result_value(bytes.fromhex(rowversion), mssql.dialect()) == expected


def test_mssql_rowversion_matches_coerced_filter_value():
    timestamp = CustomTimestamp()
    result = timestamp.process_result_value(bytes.fromhex("000000000000002a"), mssql.dialect())

    assert timestamp.python_type("42") == result


@pytest.mark.parametrize("value", [None, datetime(2026, 1, 1)])
def test_mssql_non_bytes_pass_through(value):
    assert CustomTimestamp().process_result_value(value, mssql.dialect()) is value


def test_non_mssql_bytes_pass_through():
    value = bytes.fromhex("0000000000000100")
    assert CustomTimestamp().process_result_value(value, postgresql.dialect()) is value
