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
"""Reviewed dbt-on-Redshift v1-to-v2 observable coverage inventory.

Every behaviour asserted by the v1 `test_cli_dbt_redshift.py` (through
`CliDBTBase.TestSuite`) maps to at least one ID here; see README.md "dbt on Redshift".
"""

from ingestion.tests.cli_e2e_v2.contracts.inventory import ContractInventory
from metadata.generated.schema.entity.services.connections.database.redshiftConnection import RedshiftConnection

INVENTORY = ContractInventory(
    family="dbt_redshift",
    required=frozenset(
        {
            "dbt.data-model",
            "dbt.descriptions",
            "dbt.descriptions.override",
            "dbt.tags",
            "dbt.owners",
            "dbt.tests",
            "dbt.lineage",
        }
    ),
    capabilities={
        "dbt": RedshiftConnection.model_fields["supportsDBTExtraction"].get_default(call_default_factory=True)
    },
)
