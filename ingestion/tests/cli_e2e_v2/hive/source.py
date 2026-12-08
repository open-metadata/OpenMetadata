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
"""Disposable HiveServer2 instance and per-test owned Hive databases.

The session owns the container; each test owns a fresh Hive database, which
OpenMetadata files as a schema under its `default` database. The image runs
HiveServer2 with an embedded metastore and no authorization layer, so there is
no least-privilege ingestion user to create: the scoping to owned databases is
enforced by the invocation's exact schema filter instead.
"""

from __future__ import annotations

import logging
import os
import uuid
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass, field
from datetime import date
from typing import TYPE_CHECKING, Any

from sqlalchemy import create_engine, text
from sqlalchemy.engine import URL, Engine
from tenacity import Retrying, retry_if_exception, stop_after_delay, wait_fixed
from testcontainers.core.container import DockerContainer

from .baseline import (
    NATIVE_TABLE,
    NATIVE_VIEW,
    build_hive_baseline,
    create_table_statement,
    hive_literal,
    insert_statement,
)

if TYPE_CHECKING:
    from collections.abc import Iterator

    from ..features.database.source import SqlSourceBaseline

logger = logging.getLogger(__name__)
# The image is published for amd64 and arm64.
HIVE_IMAGE = "apache/hive:4.2.1@sha256:b19bb5bd01f233a3f99d941ebf08acaff68c55911dd5fa42ea03928e51860b91"
HIVE_PORT = 10000
# HiveServer2 accepts any user name without authentication in this image.
HIVE_USER = "hive"
# A cold start initialises the embedded metastore schema before the port answers.
_STARTUP_TIMEOUT_SECONDS = 600


@dataclass(frozen=True)
class HiveInstance:
    container: DockerContainer = field(repr=False)
    engine: Engine = field(repr=False)


def _execute(engine: Engine, statement: str) -> None:
    with engine.connect() as connection:
        connection.execute(text(statement))


def _url(host: str, port: int) -> URL:
    return URL.create("hive", username=HIVE_USER, host=host, port=port, database="default")


def _not_ready(error: BaseException) -> bool:
    # Thrift reports a closed or refused socket as its own exception types.
    return not isinstance(error, (KeyboardInterrupt, AssertionError))


def _wait_for_hive(engine: Engine) -> None:
    def connect():
        with engine.connect() as connection:
            assert connection.execute(text("SELECT 1")).scalar_one() == 1

    Retrying(
        retry=retry_if_exception(_not_ready),
        stop=stop_after_delay(_STARTUP_TIMEOUT_SECONDS),
        wait=wait_fixed(5),
        reraise=True,
    )(connect)


def _restore_environment(previous: dict[str, str | None]) -> None:
    for key, value in previous.items():
        if value is None:
            os.environ.pop(key, None)
        else:
            os.environ[key] = value


@contextmanager
def fresh_hive_instance() -> Iterator[HiveInstance]:
    """Start a private HiveServer2 container."""
    with ExitStack() as cleanup:
        container = DockerContainer(HIVE_IMAGE).with_exposed_ports(HIVE_PORT).with_env("SERVICE_NAME", "hiveserver2")
        cleanup.callback(container.stop)
        try:
            container.start()
            host = container.get_container_host_ip()
            port = int(container.get_exposed_port(HIVE_PORT))
            engine = create_engine(_url(host, port))
            cleanup.callback(engine.dispose)
            _wait_for_hive(engine)
        except Exception:
            if container.get_wrapped_container() is not None:
                stdout, stderr = container.get_logs()
                logger.error("Hive startup failed:\n%s", (stdout + stderr).decode(errors="replace")[-20000:])
            raise
        values = {"E2E_HIVE_HOST_PORT": f"{host}:{port}"}
        cleanup.callback(_restore_environment, {key: os.environ.get(key) for key in values})
        os.environ.update(values)
        logger.info("Owned Hive container=%s image=%s", container.get_wrapped_container().id, HIVE_IMAGE)
        yield HiveInstance(container, engine)


@dataclass
class HiveSource:
    schema: str
    baseline: SqlSourceBaseline
    engine: Engine = field(repr=False)
    # The date the persons' birthdates were anchored to.
    seeded_on: date = field(default_factory=date.today)
    _closed: bool = field(default=False, init=False, repr=False)

    def require_active(self) -> None:
        if self._closed:
            raise ValueError("Hive source has already been closed")

    def _table(self, name: str):
        self.require_active()
        return self.baseline.metadata.tables[f"{self.schema}.{name}"]

    def drop_table(self, name: str) -> None:
        """Drop a declared table in this owned database, with the view built on the native table."""
        self._table(name)
        if name == NATIVE_TABLE:
            _execute(self.engine, f"DROP VIEW IF EXISTS {self.schema}.{NATIVE_VIEW}")
        _execute(self.engine, f"DROP TABLE {self.schema}.`{name}`")

    def set_value(self, table: str, key: int, column: str, value: Any) -> None:
        """Replace one declared column of one row, keyed by the table's first column.

        Plain Hive tables are not transactional and cannot be updated, so the table
        is rewritten from itself with the one value swapped.
        """
        declared = self._table(table)
        names = [item.name for item in declared.columns]
        if column not in names[1:]:
            raise ValueError(f"{table} has no mutable column {column}")
        target = f"{self.schema}.`{table}`"
        with self.engine.connect() as connection:
            found = connection.execute(text(f"SELECT COUNT(*) FROM {target} WHERE `{names[0]}` = {int(key)}")).scalar()
        if found != 1:
            raise ValueError(f"Expected one {table} row for key {key}, found {found}")
        projection = ", ".join(
            f"CASE WHEN `{names[0]}` = {int(key)} THEN {hive_literal(value)} ELSE `{name}` END"
            if name == column
            else f"`{name}`"
            for name in names
        )
        _execute(self.engine, f"INSERT OVERWRITE TABLE {target} SELECT {projection} FROM {target}")

    def execute(self, statement: str) -> None:
        """Run one owned-database statement the scenarios need beyond the declarations."""
        self.require_active()
        _execute(self.engine, statement)


def _seed_source(source: HiveSource) -> None:
    metadata = source.baseline.metadata
    rows = {seed.table_name: seed.rows for seed in source.baseline.seeds}
    for table in metadata.sorted_tables:
        _execute(source.engine, create_table_statement(table))
        if rows.get(table.name):
            _execute(source.engine, insert_statement(table, rows[table.name]))
    for statement in source.baseline.ddl:
        _execute(source.engine, statement)


@contextmanager
def fresh_hive_source(engine: Engine) -> Iterator[HiveSource]:
    """Create one fresh database; remove it on success and on failure."""
    schema = f"e2ehive{uuid.uuid4().hex}"
    seeded_on = date.today()
    source = HiveSource(
        schema=schema, baseline=build_hive_baseline(schema, reference=seeded_on), engine=engine, seeded_on=seeded_on
    )
    try:
        with ExitStack() as cleanup:
            _execute(engine, f"CREATE DATABASE {schema}")
            cleanup.callback(_execute, engine, f"DROP DATABASE IF EXISTS {schema} CASCADE")
            _seed_source(source)
            logger.info("Owned Hive database=%s", schema)
            yield source
    finally:
        source._closed = True
