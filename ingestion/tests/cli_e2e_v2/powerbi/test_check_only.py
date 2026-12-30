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
"""Dashboard tiles and report-to-dashboard lineage, read check-only from the shared source workspace.

The service principal cannot create tiles, so an owned dashboard is always empty. These two tests
ingest the reviewed `Lineage Test 1 Dashboard` and the one report its tile pins, narrowed by anchored
project and dashboard filters and without admin APIs. The session verified both by ID before any test
ran, so a drifted fixture errors at setup rather than failing here.
"""

import pytest

from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)
from metadata.utils.fqn import quote_name

from ..features.dashboard.catalog import dashboard_catalog_query
from ..features.dashboard.lineage import lineage_neighbors_are, lineage_query
from ..runtime import expect
from .baseline import REPORTS_BY_KEY, TILE_DASHBOARD
from .checks import catalog_and_types_match
from .connector import TILE_DASHBOARD_FILTER, check_only_invocation
from .expected import tile_dashboard_expected

_REPORT = REPORTS_BY_KEY[TILE_DASHBOARD.tiles[0].report_key]


@pytest.fixture
def tile_run(cli, powerbi_instance, service_name, om_server_config):
    cli.run(
        check_only_invocation(
            service_name=service_name,
            options=DashboardServiceMetadataPipeline(
                dashboardFilterPattern={"includes": list(TILE_DASHBOARD_FILTER)}, includeDataModels=False
            ),
            server=om_server_config,
        )
    )
    return service_name


@pytest.mark.e2e_contract("dashboard.tiles")
def test_tile_dashboard_catalog(tile_run, om):
    expected, types = tile_dashboard_expected(tile_run, _REPORT.source_id)
    expect.poll(dashboard_catalog_query(om, tile_run)).satisfies(catalog_and_types_match(expected, types))


@pytest.mark.e2e_contract("lineage.report-dashboard")
def test_tile_report_feeds_its_dashboard(tile_run, om):
    def fqn(name: str) -> str:
        return f"{quote_name(tile_run)}.{quote_name(name)}"

    expect.poll(lineage_query(om, Dashboard, fqn(TILE_DASHBOARD.id))).satisfies(
        lineage_neighbors_are(
            upstream=[("dashboard", fqn(_REPORT.source_id))],
            downstream=[("chart", fqn(tile.id)) for tile in TILE_DASHBOARD.tiles],
        )
    )
