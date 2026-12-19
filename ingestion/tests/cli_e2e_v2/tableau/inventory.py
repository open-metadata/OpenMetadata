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
"""Reviewed Tableau v1-to-v2 observable coverage inventory."""

from ingestion.tests.cli_e2e_v2.contracts.inventory import ContractInventory
from metadata.generated.schema.entity.services.connections.dashboard.tableauConnection import TableauConnection

INVENTORY = ContractInventory(
    family="tableau",
    required=frozenset(
        {
            "dashboard.metadata",
            "datamodel.metadata",
            "datamodel.columns",
            "datamodel.sql",
            "filter.datamodel.exclude",
            "tags.source",
            "tags.exclude-flag",
            "ingest.repeat",
            "filter.dashboard.include-one",
            "filter.dashboard.exclude-one",
            "filter.chart.include",
            "filter.chart.exclude",
            "lineage.dashboard",
            "lineage.datamodel",
            "lineage.prefix-scope",
            "deletion.dashboards",
            "deletion.charts",
            "deletion.datamodels",
        }
    ),
    unsupported={
        # Data models, fields, upstream tables and custom SQL come only from Tableau's Metadata
        # API, which indexes published content asynchronously. Two live probes on the CI site
        # published a copy of the template and polled for 15 and 28 minutes without the Metadata
        # API returning it, so a test cannot delete a data model it owns and observe the result
        # within a job. Catalog contracts read the checked, pre-provisioned template instead,
        # which no test may change.
        "deletion.datamodels": (
            "data models exist only once Tableau's Metadata API indexes a workbook, which took over "
            "28 minutes for a freshly published copy; the indexed template is shared and must not be changed"
        ),
    },
    capabilities={
        "dashboard": TableauConnection.model_fields["supportsMetadataExtraction"].get_default(
            call_default_factory=True
        ),
    },
)
