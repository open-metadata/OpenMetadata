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
"""Owned Glue tables and QuickSight content in the configured AWS account.

QuickSight cannot run in a container, so isolation comes from one run ID per test,
`cli-e2e-v2-quicksight-<uuid>`. Every Glue database, data source, dataset and dashboard the test
creates is named from it, and the E2E role can only create and delete `cli-e2e-v2-*` resources.
Cleanup is registered before each create and deletes exactly what was created, newest first, on
success and on failure. Glue tables point at an empty owned S3 prefix: QuickSight and the Athena
connector read only the catalog, so no data is written.
"""

from __future__ import annotations

import logging
import re
import time
import uuid
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

import boto3

from ..server import Env
from .baseline import DASHBOARDS, DATASETS, TABLES, DashboardSeed, dashboard_definition

if TYPE_CHECKING:
    from collections.abc import Iterator

logger = logging.getLogger(__name__)

ACCOUNT_ENV = "E2E_QUICKSIGHT_AWS_ACCOUNTID"
REGION_ENV = "E2E_QUICKSIGHT_REGION"
# The lineage case ingests the owned Glue tables with the Athena connector, which needs both.
STAGING_DIR_ENV = "E2E_QUICKSIGHT_ATHENA_S3STAGINGDIR"
WORKGROUP_ENV = "E2E_QUICKSIGHT_ATHENA_WORKGROUP"

# ADR:2026-12-17-quicksight-e2e-owns-one-run-per-test
RUN_PREFIX = "cli-e2e-v2-quicksight-"
_OWNED_RUN = re.compile(rf"^{RUN_PREFIX}[0-9a-f]{{32}}$")
_OWNED_ID = re.compile(rf"^{RUN_PREFIX}[0-9a-f]{{32}}(-[a-z0-9]+)*$")
_S3_URI = re.compile(r"^s3://(?P<bucket>[a-z0-9][a-z0-9.\-]{1,61}[a-z0-9])(?:/.*)?$")
_POLL_SECONDS = 2.0
_CREATE_TIMEOUT_SECONDS = 180.0
_DONE = {"CREATION_SUCCESSFUL", "UPDATE_SUCCESSFUL"}
_FAILED = {"CREATION_FAILED", "UPDATE_FAILED", "DELETED"}


def require_owned(identifier: str) -> str:
    if not _OWNED_ID.match(identifier):
        raise ValueError(f"{identifier!r} is not a suite-owned QuickSight or Glue name")
    return identifier


@dataclass(frozen=True)
class QuickSightAccount:
    account_id: str
    region: str
    workgroup: str
    data_bucket: str
    glue: Any = field(repr=False)
    quicksight: Any = field(repr=False)

    def arn(self, kind: str, identifier: str) -> str:
        return f"arn:aws:quicksight:{self.region}:{self.account_id}:{kind}/{identifier}"


def quicksight_account() -> QuickSightAccount:
    """Clients for the configured account and region; proves QuickSight answers before any test runs."""
    account_id = Env(ACCOUNT_ENV).get()
    region = Env(REGION_ENV).get()
    workgroup = Env(WORKGROUP_ENV).get()
    staging = _S3_URI.match(Env(STAGING_DIR_ENV).get())
    if staging is None:
        raise ValueError(f"{STAGING_DIR_ENV} must be an s3:// URI")
    session = boto3.Session(region_name=region)
    account = QuickSightAccount(
        account_id,
        region,
        workgroup,
        staging.group("bucket"),
        session.client("glue"),
        session.client("quicksight"),
    )
    account.quicksight.list_dashboards(AwsAccountId=account_id, MaxResults=1)
    return account


def _wait(describe, status_of, what: str) -> None:
    deadline = time.monotonic() + _CREATE_TIMEOUT_SECONDS
    while True:
        response = describe()
        status = status_of(response)
        if status in _DONE:
            return
        if status in _FAILED or time.monotonic() > deadline:
            raise RuntimeError(f"{what} did not become ready ({status}): {response}")
        time.sleep(_POLL_SECONDS)


@dataclass
class QuickSightSource:
    account: QuickSightAccount
    run_id: str
    cleanup: ExitStack = field(repr=False)
    dashboards: dict[str, DashboardSeed] = field(default_factory=dict)
    datasets: set[str] = field(default_factory=set)
    _closed: bool = field(default=False, init=False, repr=False)

    def close(self) -> None:
        self._closed = True

    def require_active(self) -> None:
        if self._closed:
            raise ValueError("QuickSight source has already been closed")

    @property
    def database(self) -> str:
        """The owned Glue database, which the Athena connector ingests as a schema."""
        return self.run_id

    @property
    def datasource_id(self) -> str:
        return f"{self.run_id}-source"

    def dataset_id(self, key: str) -> str:
        return f"{self.run_id}-{DATASETS[key].key}"

    def dashboard_id(self, key: str) -> str:
        return f"{self.run_id}-{key}"

    def dashboard_name(self, key: str) -> str:
        """Display names carry the run ID because the dashboard filter matches them, not IDs."""
        return f"{self.run_id} {self.dashboards[key].title}"

    def sheet_id(self, dashboard: str, sheet: str) -> str:
        return f"{self.dashboard_id(dashboard)}-{sheet}"

    def sheet_title(self, dashboard: str, sheet: str) -> str:
        return next(item.title for item in self.dashboards[dashboard].sheets if item.key == sheet)

    def dataset_title(self, key: str) -> str:
        return f"{self.run_id} {DATASETS[key].title}"

    def create_dashboard(self, seed: DashboardSeed) -> None:
        self.require_active()
        if seed.key in self.dashboards:
            raise ValueError(f"dashboard {seed.key} already exists")
        dashboard_id = require_owned(self.dashboard_id(seed.key))
        self.dashboards[seed.key] = seed
        self.cleanup.callback(_delete_dashboard, self.account, dashboard_id)
        qs = self.account.quicksight
        qs.create_dashboard(
            AwsAccountId=self.account.account_id,
            DashboardId=dashboard_id,
            Name=self.dashboard_name(seed.key),
            VersionDescription=seed.description,
            Definition=dashboard_definition(
                seed,
                sheet_id=lambda sheet: require_owned(self.sheet_id(seed.key, sheet.key)),
                dataset_arn=self.account.arn("dataset", self.dataset_id(seed.dataset)),
            ),
        )
        _wait(
            lambda: qs.describe_dashboard(AwsAccountId=self.account.account_id, DashboardId=dashboard_id),
            lambda response: response["Dashboard"]["Version"]["Status"],
            f"dashboard {dashboard_id}",
        )

    def delete_dashboard(self, key: str) -> None:
        """Delete one owned dashboard now; its registered cleanup then finds nothing to do."""
        self.require_active()
        if key not in self.dashboards:
            raise KeyError(key)
        _delete_dashboard(self.account, self.dashboard_id(key))

    def delete_dataset(self, key: str) -> None:
        self.require_active()
        if key not in self.datasets:
            raise KeyError(key)
        _delete_dataset(self.account, self.dataset_id(key))


def _ignore_missing(call, **kwargs) -> None:
    try:
        call(**kwargs)
    except Exception as error:
        code = getattr(error, "response", {}).get("Error", {}).get("Code")
        if code not in {"ResourceNotFoundException", "EntityNotFoundException"}:
            raise


def _delete_dashboard(account: QuickSightAccount, dashboard_id: str) -> None:
    _ignore_missing(
        account.quicksight.delete_dashboard, AwsAccountId=account.account_id, DashboardId=require_owned(dashboard_id)
    )


def _delete_dataset(account: QuickSightAccount, dataset_id: str) -> None:
    _ignore_missing(
        account.quicksight.delete_data_set, AwsAccountId=account.account_id, DataSetId=require_owned(dataset_id)
    )


def _delete_data_source(account: QuickSightAccount, datasource_id: str) -> None:
    _ignore_missing(
        account.quicksight.delete_data_source,
        AwsAccountId=account.account_id,
        DataSourceId=require_owned(datasource_id),
    )


def _delete_database(account: QuickSightAccount, database: str) -> None:
    if not _OWNED_RUN.match(database):
        raise ValueError(f"{database!r} is not a suite-owned Glue database")
    try:
        tables = [
            table["Name"]
            for page in account.glue.get_paginator("get_tables").paginate(DatabaseName=database)
            for table in page["TableList"]
        ]
    except Exception as error:
        if getattr(error, "response", {}).get("Error", {}).get("Code") == "EntityNotFoundException":
            return
        raise
    for table in tables:
        _ignore_missing(account.glue.delete_table, DatabaseName=database, Name=table)
    _ignore_missing(account.glue.delete_database, Name=database)


def _create_tables(account: QuickSightAccount, source: QuickSightSource) -> None:
    location = f"s3://{account.data_bucket}/cli-e2e-v2/{source.database}"
    account.glue.create_database(DatabaseInput={"Name": source.database, "Parameters": {"owner": "cli-e2e-v2"}})
    for table in TABLES.values():
        account.glue.create_table(
            DatabaseName=source.database,
            TableInput={
                "Name": table.name,
                "TableType": "EXTERNAL_TABLE",
                "Parameters": {"classification": "parquet"},
                "StorageDescriptor": {
                    "Columns": [{"Name": column.name, "Type": column.glue_type} for column in table.columns],
                    "Location": f"{location}/{table.name}/",
                    "InputFormat": "org.apache.hadoop.hive.ql.io.parquet.MapredParquetInputFormat",
                    "OutputFormat": "org.apache.hadoop.hive.ql.io.parquet.MapredParquetOutputFormat",
                    "SerdeInfo": {
                        "SerializationLibrary": "org.apache.hadoop.hive.ql.io.parquet.serde.ParquetHiveSerDe"
                    },
                },
            },
        )


def _create_data_source(account: QuickSightAccount, source: QuickSightSource) -> None:
    qs = account.quicksight
    qs.create_data_source(
        AwsAccountId=account.account_id,
        DataSourceId=source.datasource_id,
        Name=source.datasource_id,
        Type="ATHENA",
        DataSourceParameters={"AthenaParameters": {"WorkGroup": account.workgroup}},
    )
    _wait(
        lambda: qs.describe_data_source(AwsAccountId=account.account_id, DataSourceId=source.datasource_id),
        lambda response: response["DataSource"]["Status"],
        f"data source {source.datasource_id}",
    )


def _create_dataset(account: QuickSightAccount, source: QuickSightSource, key: str) -> None:
    table = TABLES[DATASETS[key].table]
    account.quicksight.create_data_set(
        AwsAccountId=account.account_id,
        DataSetId=source.dataset_id(key),
        Name=source.dataset_title(key),
        ImportMode="DIRECT_QUERY",
        PhysicalTableMap={
            "table": {
                "RelationalTable": {
                    "DataSourceArn": account.arn("datasource", source.datasource_id),
                    "Catalog": "AwsDataCatalog",
                    "Schema": source.database,
                    "Name": table.name,
                    "InputColumns": [{"Name": column.name, "Type": column.quicksight_type} for column in table.columns],
                }
            }
        },
    )
    source.datasets.add(key)


@contextmanager
def fresh_quicksight_source(account: QuickSightAccount) -> Iterator[QuickSightSource]:
    """Create and fill one run's content; remove all of it even when setup fails halfway."""
    run_id = require_owned(f"{RUN_PREFIX}{uuid.uuid4().hex}")
    with ExitStack() as cleanup:
        source = QuickSightSource(account, run_id, cleanup)
        try:
            cleanup.callback(_delete_database, account, source.database)
            _create_tables(account, source)
            cleanup.callback(_delete_data_source, account, require_owned(source.datasource_id))
            _create_data_source(account, source)
            for key in DATASETS:
                cleanup.callback(_delete_dataset, account, require_owned(source.dataset_id(key)))
                _create_dataset(account, source, key)
            for seed in DASHBOARDS.values():
                source.create_dashboard(seed)
            logger.info("Owned QuickSight run=%s", run_id)
            yield source
        finally:
            source.close()
