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
"""
Schema and table names are enumerated from StarRocks, so anyone with CREATE rights
there chooses them, and a backtick-quoted name may itself contain a backtick.
StarRocks, like MySQL, escapes a backtick inside a quoted identifier by doubling it,
so `SHOW FULL COLUMNS` / `SHOW PARTITIONS` quote through the mysql+pymysql dialect
preparer, which does that.
"""

from unittest.mock import MagicMock

from sqlalchemy.dialects.mysql.pymysql import MySQLDialect_pymysql

from metadata.ingestion.source.database.starrocks.metadata import StarRocksSource


def _source_recording(emitted):
    connection = MagicMock()
    connection.__enter__.return_value = connection
    connection.execute.side_effect = lambda clause: (
        emitted.append(str(clause)) or MagicMock(keys=list, __iter__=lambda _: iter(()), first=lambda: None)
    )
    source = MagicMock()
    source.engine.connect.return_value = connection
    # StarRocks connects through mysql+pymysql, whose preparer doubles backticks
    source.engine.dialect = MySQLDialect_pymysql()
    source._quote = lambda identifier: StarRocksSource._quote(source, identifier)
    return source


def test_show_full_columns_doubles_backticks_in_names():
    emitted = []

    StarRocksSource._get_columns(_source_recording(emitted), "t`; DROP TABLE x; --", schema="s`b")

    assert emitted == ["\nSHOW FULL COLUMNS FROM `s``b`.`t``; DROP TABLE x; --`\n"]


def test_show_partitions_doubles_backticks_in_names():
    emitted = []

    StarRocksSource.get_table_partition_details(_source_recording(emitted), "t`x", "s`b", MagicMock())

    assert emitted == ["\nSHOW PARTITIONS FROM `s``b`.`t``x`\n"]


def test_benign_names_get_one_pair_of_backticks():
    emitted = []

    StarRocksSource._get_columns(_source_recording(emitted), "orders", schema="sales")

    assert emitted == ["\nSHOW FULL COLUMNS FROM `sales`.`orders`\n"]
