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
"""Reviewed Hive v1-to-v2 observable coverage inventory."""

from ingestion.tests.cli_e2e_v2.contracts.inventory import ContractInventory
from metadata.generated.schema.entity.services.connections.database.hiveConnection import HiveConnection

INVENTORY = ContractInventory(
    family="hive",
    required=frozenset(
        {
            "catalog.metadata",
            "ingest.repeat",
            "deletion.tables",
            "classification.tags",
            "lineage.view",
            "filter.schema.include-one",
            "filter.schema.exclude-wins",
            "filter.table.include-one",
            "filter.table.exclude-one",
            "filter.table.mix",
            "filter.table.regex-exclude-wins",
            "filter.table.exclude-wins",
            "profile.metrics",
            "profile.partition.time-unit",
            "profile.views",
            "sample.limit",
            "sample.values.original",
            "sample.values.updated",
            "sample.values.replacement",
        }
    ),
    # Each capability listed here has contracts above that exercise it.
    capabilities={
        contract: HiveConnection.model_fields[flag].get_default(call_default_factory=True)
        for contract, flag in {
            "catalog": "supportsMetadataExtraction",
            "lineage": "supportsViewLineageExtraction",
            "profile": "supportsProfiler",
        }.items()
    },
)
