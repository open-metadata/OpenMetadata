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
"""An Iceberg REST catalog for the DuckDB connector to attach, with tables written by DuckDB itself."""

from collections.abc import Iterator

import duckdb
import pytest
import requests
from tenacity import retry, stop_after_delay, wait_fixed
from testcontainers.core.container import DockerContainer

ICEBERG_REST_IMAGE = (
    "apache/iceberg-rest-fixture:1.9.2@sha256:96b708651ed7f8ead8db584bb9270bcc6406025e69ef2c212a866ee76e1862a5"
)
ICEBERG_REST_PORT = 8181
# On Iceberg, DuckDB 1.x has no views and no column comments, and reports every column as nullable.
DUCKDB_2 = int(duckdb.__version__.split(".")[0]) >= 2

LAKE_DDL = [
    "CREATE SCHEMA lake.sales",
    "CREATE SCHEMA lake.empty",
    """
    CREATE TABLE lake.sales.orders (
        order_id BIGINT NOT NULL,
        amount DECIMAL(15, 2),
        placed_at TIMESTAMP WITH TIME ZONE,
        customer STRUCT(id INTEGER, "name" VARCHAR, tags VARCHAR[]),
        note VARCHAR
    )
    """,
    "INSERT INTO lake.sales.orders VALUES (1, 9.99, now(), {'id': 1, 'name': 'ada', 'tags': ['new']}, NULL)",
    "INSERT INTO lake.sales.orders VALUES (2, 5.00, now(), {'id': 2, 'name': 'alan', 'tags': []}, 'gift')",
]
LAKE_DDL_FOR_DUCKDB_2 = [
    "COMMENT ON COLUMN lake.sales.orders.note IS 'Free text'",
    "CREATE VIEW lake.sales.big_orders AS SELECT order_id, amount FROM lake.sales.orders WHERE amount > 5",
]


@retry(stop=stop_after_delay(60), wait=wait_fixed(1), reraise=True)
def _wait_until_ready(endpoint: str) -> None:
    requests.get(f"{endpoint}/v1/config", timeout=5).raise_for_status()


def _write_tables(endpoint: str) -> None:
    with duckdb.connect() as conn:
        conn.execute("INSTALL iceberg")
        conn.execute("LOAD iceberg")
        conn.execute(f"ATTACH '' AS lake (TYPE iceberg, ENDPOINT '{endpoint}', AUTHORIZATION_TYPE 'none')")
        for statement in [*LAKE_DDL, *(LAKE_DDL_FOR_DUCKDB_2 if DUCKDB_2 else [])]:
            conn.execute(statement)


@pytest.fixture(scope="module")
def iceberg_endpoint(tmp_path_factory) -> Iterator[str]:
    """The catalog keeps its warehouse on a folder mounted at the same path here, where DuckDB writes the data files."""
    warehouse = tmp_path_factory.mktemp("warehouse")
    warehouse.chmod(0o777)
    container = (
        DockerContainer(ICEBERG_REST_IMAGE)
        .with_exposed_ports(ICEBERG_REST_PORT)
        .with_volume_mapping(str(warehouse), str(warehouse), "rw")
        .with_env("CATALOG_WAREHOUSE", f"file://{warehouse}")
    )
    with container:
        endpoint = f"http://{container.get_container_host_ip()}:{container.get_exposed_port(ICEBERG_REST_PORT)}"
        _wait_until_ready(endpoint)
        _write_tables(endpoint)
        yield endpoint
