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
"""Microsoft Purview curated-metadata migration source."""

from collections import Counter
from collections.abc import Iterable, Iterator
from typing import TYPE_CHECKING, Any, cast

from metadata.generated.schema.entity.services.connections.metadata.purviewConnection import PurviewConnection
from metadata.generated.schema.metadataIngestion.workflow import Source as WorkflowSource
from metadata.ingestion.api.models import Either, Entity
from metadata.ingestion.api.steps import InvalidSourceException, Source
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import close_on_failure, create_connection, run_test_connection
from metadata.ingestion.source.metadata.purview.asset_mapper import (
    AssetMatch,
    AssetMatcher,
)
from metadata.ingestion.source.metadata.purview.assets import AssetCuration
from metadata.ingestion.source.metadata.purview.critical_data_elements import CriticalDataElementMigration
from metadata.ingestion.source.metadata.purview.data_quality import DataQualityMigration
from metadata.ingestion.source.metadata.purview.domains import DomainMigration
from metadata.ingestion.source.metadata.purview.glossaries import GlossaryMigration
from metadata.ingestion.source.metadata.purview.identity import IdentityResolver
from metadata.ingestion.source.metadata.purview.lineage import LineageMigration
from metadata.ingestion.source.metadata.purview.utils import (
    AttributeType,
    business_attribute_types,
    process_type_names,
)
from metadata.ingestion.source.metadata.purview.writer import MAX_CACHED_TABLES
from metadata.utils.logger import ingestion_logger
from metadata.utils.lru_cache import LRUCache

if TYPE_CHECKING:
    from metadata.generated.schema.type.entityReference import EntityReference

logger = ingestion_logger()


class PurviewSource(
    DomainMigration,
    GlossaryMigration,
    CriticalDataElementMigration,
    AssetCuration,
    LineageMigration,
    DataQualityMigration,
    Source,
):
    """Migrates business metadata without provisioning identities or physical assets.

    Each Purview area is its own module; this class wires them together and fixes the order they
    run in, since later steps reference what earlier ones created.
    """

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata) -> None:
        super().__init__()
        self.config = config
        self.metadata = metadata
        self.service_connection = cast("PurviewConnection", cast("Any", config.serviceConnection).root.config)
        self._connection = create_connection(self.service_connection)
        self.purview_client = cast("Any", self._connection).client
        self.connection_obj = self.purview_client
        self.purview_client.report_invalid = self._invalid_record
        self.asset_matcher = AssetMatcher(
            metadata, self.service_connection.assetMappings or [], self.service_connection.targetServices
        )
        self.identity_resolver = IdentityResolver(
            metadata=metadata,
            identity_limit=self.service_connection.identityLimit or 100000,
            warning=self.status.warning,
        )
        self._init_run_state()
        with close_on_failure(self._connection):
            self.test_connection()

    def _init_run_state(self) -> None:
        """Everything one run learns as it goes: migrated FQNs, created definitions and the report."""
        self.domain_fqns: dict[str, str] = {}
        self.domain_refs: dict[str, EntityReference] = {}
        self.unified_term_fqns: dict[str, str] = {}
        self.classic_term_fqns: dict[str, str] = {}
        self._defined_properties: dict[tuple[str, str], str] = {}
        self._defined_tags: set[str] = set()
        self._failed_tags: set[str] = set()
        self._created_governance: set[str] = set()
        self._claimed_fqns: dict[str, str] = {}
        self._unavailable: set[str] = set()
        self._unmapped_roles: set[str] = set()
        self._attribute_types: dict[str, AttributeType] = {}
        self._process_types: tuple[set[str], set[str]] | None = None
        self.classic_matches: dict[str, AssetMatch] = {}
        self._product_assets: list[tuple[str, str, str, AssetMatch]] = []
        self._columns: LRUCache[list[Any]] = LRUCache(MAX_CACHED_TABLES)
        self.report: Counter[str] = Counter()

    @classmethod
    def create(
        cls, config_dict: dict[str, Any], metadata: OpenMetadata, pipeline_name: str | None = None
    ) -> "PurviewSource":
        config = WorkflowSource.model_validate(config_dict)
        connection = config.serviceConnection.root.config if config.serviceConnection else None
        if not isinstance(connection, PurviewConnection):
            raise InvalidSourceException(f"Expected PurviewConnection, got {connection}")
        return cls(config, metadata)

    def prepare(self) -> None:
        pass

    def test_connection(self) -> None:
        run_test_connection(self.metadata, cast("Any", self._connection))

    def close(self) -> None:
        if self._connection is not None:
            self._connection.close()
            self._connection = None

    def _iter(self) -> Iterable[Either[Entity]]:
        unified = self.service_connection.enableUnifiedCatalog
        classic = self.service_connection.enableClassicCatalog
        glossaries = self._includes("includeGlossaries")
        if unified:
            yield from self._guarded("Unified domains", self._migrate_unified_domains)
            if glossaries:
                yield from self._guarded("Unified glossary", self._migrate_unified_terms)
            yield from self._plane("Critical data elements", self._migrate_critical_data_elements)
            yield from self._guarded("Unified data products", self._migrate_data_products)
        if classic:
            yield from self._plane("Data Map type definitions", self._load_type_definitions)
            if glossaries:
                yield from self._guarded("Classic glossaries", self._migrate_classic_glossaries)
            yield from self._guarded("Classic asset curation", self._enrich_classic_assets)
            if self._includes("includeLineage"):
                yield from self._plane("Data Map lineage", self._migrate_classic_lineage)
        if unified:
            yield from self._guarded("Unified asset curation", self._enrich_unified_assets)
            yield from self._plane("Data quality", self._migrate_quality_rules)
            yield from self._guarded("Unsupported Unified Catalog objects", self._report_unsupported)
        logger.info("Purview migration summary: %s", dict(self.report))

    def _load_type_definitions(self) -> Iterator[Either]:
        typedefs = self.purview_client.get_typedefs()
        self._attribute_types = business_attribute_types(typedefs)
        self._process_types = process_type_names(typedefs)
        return
        yield

    def _report_unsupported(self) -> Iterator[Either]:
        for item in self.purview_client.iter_unsupported("objectives"):
            self._discovered("unsupported_objects")
            self.status.warning(
                f"objectives:{item.get('id', 'unknown')}",
                "No native OpenMetadata target is configured; the object was inventoried but not migrated",
            )
        return
        yield
