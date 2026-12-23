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
"""Reviewed QuickSight v1-to-v2 observable coverage inventory."""

from ingestion.tests.cli_e2e_v2.contracts.inventory import ContractInventory
from metadata.generated.schema.entity.services.connections.dashboard.quickSightConnection import QuickSightConnection

INVENTORY = ContractInventory(
    family="quicksight",
    required=frozenset(
        {
            "dashboard.metadata",
            "datamodel.metadata",
            "datamodel.columns",
            "ingest.repeat",
            "filter.dashboard.include-one",
            "filter.dashboard.exclude-one",
            "filter.chart.include",
            "filter.chart.exclude",
            "filter.mix",
            "lineage.datamodel",
            "lineage.prefix-scope",
            "deletion.dashboards",
            "deletion.charts",
            "deletion.datamodels",
        }
    ),
    unsupported={
        "deletion.charts": (
            "a chart is a dashboard sheet; removing one sheet needs UpdateDashboard and "
            "UpdateDashboardPublishedVersion, which the E2E role does not grant. Charts of a deleted "
            "dashboard are checked under deletion.dashboards"
        ),
    },
    capabilities={
        "dashboard": QuickSightConnection.model_fields["supportsMetadataExtraction"].get_default(
            call_default_factory=True
        ),
    },
)
