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
"""Reviewed PowerBI v1-to-v2 observable coverage inventory."""

from ingestion.tests.cli_e2e_v2.contracts.inventory import ContractInventory
from metadata.generated.schema.entity.services.connections.dashboard.powerBIConnection import PowerBIConnection

INVENTORY = ContractInventory(
    family="powerbi",
    required=frozenset(
        {
            "dashboard.metadata",
            "datamodel.metadata",
            "ingest.repeat",
            "filter.dashboard.include-one",
            "filter.dashboard.exclude-one",
            "filter.chart.include",
            "filter.chart.exclude",
            "filter.datamodel.include-one",
            "filter.mix",
            "deletion.dashboards",
            "deletion.datamodels",
            "lineage.datamodel",
            "lineage.prefix-scope",
            "dashboard.tiles",
            "lineage.report-dashboard",
            "ingest.update",
            "error.containment",
        }
    ),
    unsupported={
        "error.containment": (
            "No PowerBI item can be made to fail ingestion on its own: an imported report always reads, "
            "and breaking the shared fixture would break the v1 suite and other users of the tenant."
        ),
    },
    capabilities={
        "dashboard": PowerBIConnection.model_fields["supportsMetadataExtraction"].get_default(
            call_default_factory=True
        ),
    },
)
