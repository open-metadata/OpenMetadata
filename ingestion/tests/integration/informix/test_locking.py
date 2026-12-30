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
"""Reading must not lock the table, and must not be able to write to it.

Nothing here commits, because the connector only reads. On an ANSI-mode database
that combination is what holds a lock on everything read until the connection
closes -- for a profiler run, the whole run. Committed Read removes it.

Autocommit removes it too, and is the obvious fix, which is why the second test
exists: under autocommit a write that reached the server would be committed
rather than rolled back when the connection returns to the pool.
"""

from concurrent.futures import ThreadPoolExecutor

import pytest
from sqlalchemy import text
from tenacity import Retrying, retry_if_exception_type, stop_after_delay, wait_fixed

from metadata.generated.schema.entity.services.connections.database.informixConnection import (
    InformixConnection as InformixConnectionConfig,
)
from metadata.ingestion.source.database.informix.connection import InformixConnection

from .conftest import (  # noqa: TID252
    ANSI_DATABASE,
    INFORMIX_PORT,
    PASSWORD,
    SERVER_NAME,
    USERNAME,
)


def _locks_on(container, database: str) -> int:
    _, output = container.get_wrapped_container().exec_run(
        ["bash", "-lc", f"onstat -k | grep -c '{database}:' || true"]
    )
    return int(output.decode(errors="replace").strip() or 0)


@pytest.fixture
def ansi_engine(informix_container):
    port = informix_container.get_exposed_port(INFORMIX_PORT)
    config = InformixConnectionConfig(
        hostPort=f"localhost:{port}",
        database=ANSI_DATABASE,
        username=USERNAME,
        password=PASSWORD,
        serverName=SERVER_NAME,
    )
    engine = InformixConnection(config).client
    yield engine
    engine.dispose()


def test_an_open_read_holds_no_lock(ansi_engine, informix_container):
    with ansi_engine.connect() as conn:
        conn.execute(text("SELECT id FROM ledger")).fetchall()
        assert _locks_on(informix_container, ANSI_DATABASE) == 0


def test_an_uncommitted_write_is_still_rolled_back(ansi_engine):
    """The safety net autocommit would have removed.

    The connector issues no writes, so this guards the transaction semantics
    rather than any code path we have today.
    """
    with ansi_engine.connect() as conn:
        conn.execute(text("INSERT INTO ledger VALUES (99)"))

    with ansi_engine.connect() as conn:
        assert conn.execute(text("SELECT COUNT(*) FROM ledger WHERE id = 99")).scalar() == 0


def test_a_read_waits_for_a_row_another_session_has_locked(ansi_engine):
    def read_ledger():
        with ansi_engine.connect() as reader:
            return reader.scalars(text("SELECT id FROM ledger")).all()

    waiting_reader = text(
        "SELECT FIRST 1 waiter FROM sysmaster:syslocks WHERE dbsname = :db AND tabname = 'ledger' AND waiter > 0"
    )
    with ThreadPoolExecutor(max_workers=1) as executor, ansi_engine.connect() as writer:
        writer.execute(text("INSERT INTO ledger VALUES (98)"))
        rows = executor.submit(read_ledger)
        for attempt in Retrying(
            retry=retry_if_exception_type(AssertionError), stop=stop_after_delay(10), wait=wait_fixed(0.1), reraise=True
        ):
            with attempt:
                assert writer.execute(waiting_reader, {"db": ANSI_DATABASE}).scalar() is not None
        writer.rollback()
        assert rows.result(timeout=10) == [1]
