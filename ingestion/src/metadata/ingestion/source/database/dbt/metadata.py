#  pylint: disable=too-many-lines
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
# pyright: reportCallIssue=false, reportAttributeAccessIssue=false
"""
DBT source methods.
"""

import contextlib
import re
import traceback
from collections.abc import Iterable
from copy import deepcopy
from datetime import datetime
from functools import cached_property
from typing import Any

from dateutil.relativedelta import relativedelta

from metadata.data_quality.processor.test_case_runner import resolve_column_path
from metadata.domain.table_reference import TableReference
from metadata.entity_resolution.table_binding import TableLookup
from metadata.entity_resolution.table_search import get_database_service_type, get_table_binding_resolution
from metadata.generated.schema.api.data.createMetric import CreateMetricRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.api.tests.createTestCase import CreateTestCaseRequest
from metadata.generated.schema.api.tests.createTestDefinition import (
    CreateTestDefinitionRequest,
)
from metadata.generated.schema.configuration.assetCertificationSettings import AssetCertificationSettings
from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm
from metadata.generated.schema.entity.data.metric import (
    Language,
    Metric,
    MetricDimension,
    MetricExpression,
    MetricFilter,
    MetricGranularity,
    MetricMeasure,
    UnitOfMeasurement,
)
from metadata.generated.schema.entity.data.table import (
    Column,
    DataModel,
    ModelType,
    Table,
)
from metadata.generated.schema.entity.domains.dataProduct import DataProduct
from metadata.generated.schema.entity.services.databaseService import DatabaseServiceType
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.settings.settings import SettingType
from metadata.generated.schema.tests.basic import (
    TestCaseResult,
    TestCaseStatus,
    TestResultValue,
)
from metadata.generated.schema.tests.testCase import TestCase
from metadata.generated.schema.tests.testDefinition import (
    EntityType,
    TestDefinition,
    TestPlatform,
)
from metadata.generated.schema.type.assetCertification import AssetCertification
from metadata.generated.schema.type.basic import (
    EntityExtension,
    FullyQualifiedEntityName,
    SqlQuery,
    Timestamp,
    Uuid,
)
from metadata.generated.schema.type.entityLineage import (
    ColumnLineage,
    EntitiesEdge,
    LineageDetails,
)
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.tagLabel import TagLabel, TagSource
from metadata.ingestion.api.models import Either
from metadata.ingestion.lineage.models import ConnectionTypeDialectMapper
from metadata.ingestion.lineage.sql_lineage import get_column_fqn, get_lineage_by_query
from metadata.ingestion.models.custom_basemodel_validation import revert_separators
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.ometa_lineage import (
    LineageRequest,
    OMetaDeleteLineageBySource,
    OMetaLineageRequest,
)
from metadata.ingestion.models.patch_request import PatchedEntity, PatchRequest
from metadata.ingestion.models.table_metadata import ColumnDescription
from metadata.ingestion.ometa.client import APIError
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.column_type_parser import ColumnTypeParser
from metadata.ingestion.source.database.database_service import DataModelLink
from metadata.ingestion.source.database.dbt.constants import (
    DBT_RUN_RESULT_DATE_FORMAT,
    REQUIRED_CATALOG_KEYS,
    REQUIRED_EXPOSURE_KEYS,
    REQUIRED_MANIFEST_KEYS,
    DbtCommonEnum,
    DbtTestFailureEnum,
    DbtTestSuccessEnum,
    ExposureTypeMap,
    SkipResourceTypeEnum,
)
from metadata.ingestion.source.database.dbt.dbt_service import (
    DbtFiles,
    DbtObjects,
    DbtServiceSource,
)
from metadata.ingestion.source.database.dbt.dbt_utils import (
    build_upstream_name_map,
    build_upstream_node,
    check_ephemeral_node,
    create_test_case_parameter_definitions,
    create_test_case_parameter_values,
    find_dependent_metric_names,
    find_domain_by_name,
    find_semantic_models_for_metric,
    find_semantic_models_transitive,
    format_domain_reference,
    format_validation_error_message,
    generate_entity_link,
    get_corrected_name,
    get_data_model_path,
    get_dbt_compiled_query,
    get_dbt_model_name,
    get_dbt_raw_query,
    get_dbt_test_case_fqn,
    get_dbt_test_definition_name,
    get_dbt_test_description,
    get_dbt_test_entity_link,
    get_dbt_test_primary_table_fqn,
    get_manifest_column_name,
    get_snapshot_effective_schema_and_database,
    get_source_physical_name,
    is_compiled_only_result,
    is_dbt_sql_node,
    map_dbt_metric_type,
    order_metrics_by_dependency,
    validate_custom_property_value,
)
from metadata.ingestion.source.database.dbt.models import DbtMeta
from metadata.ingestion.source.database.dbt.schema_metadata import DbtSchemaMetadata
from metadata.utils import fqn
from metadata.utils.elasticsearch import get_entity_from_es_result
from metadata.utils.entity_link import get_table_fqn
from metadata.utils.filters import filter_by_tag
from metadata.utils.logger import ingestion_logger
from metadata.utils.lru_cache import LRU_CACHE_SIZE, LRUCache
from metadata.utils.tag_utils import get_ometa_tag_and_classification, get_tag_label, get_tag_labels
from metadata.utils.time_utils import datetime_to_timestamp

logger = ingestion_logger()

RESOLVED_TABLES_CACHE_SIZE = LRU_CACHE_SIZE
DEFAULT_CERTIFICATION_CLASSIFICATION = "Certification"


class InvalidServiceException(Exception):  # noqa: N818
    """
    The service passed in config is not found
    """


class DbtSource(DbtServiceSource):
    """
    Class defines method to extract metadata from DBT
    """

    schema_metadata: DbtSchemaMetadata | None = None

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__()
        self.config = config
        self.source_config = self.config.sourceConfig.config
        self.metadata = metadata
        self.tag_classification_name = (
            self.source_config.dbtClassificationName if self.source_config.dbtClassificationName else "dbtTags"
        )
        self.omd_custom_properties = {}
        self.omd_metric_custom_properties = {}
        self.extracted_custom_properties = {}
        self.extracted_domains = {}
        self.extracted_data_products = {}
        # Upstream nodes already reported as unresolved, so a dbt project whose source
        # database was never ingested reports each missing upstream once instead of once
        # per referencing model. Bounded by the number of distinct upstream nodes in the
        # project and reset per project in yield_data_models.
        self.reported_unresolved_upstreams: set[str] = set()
        # Tables found so far, keyed by how the manifest names them. A table is met once as
        # its own model and again for every model and test that depends on it. Reset per
        # project in yield_data_models.
        self.resolved_tables: LRUCache[Table] = LRUCache(RESOLVED_TABLES_CACHE_SIZE)
        self.schema_source_tables: dict[str, Table | None] = {}
        self._load_omd_custom_properties()

    @cached_property
    def catalog_mapping(self) -> dict[str, str]:
        # Trino lowercases catalog names, so the manifest may not keep the case the user typed
        return {
            catalog.casefold(): database
            for catalog, database in (self.source_config.catalogMapping or {}).items()
            if catalog and database
        }

    @cached_property
    def lineage_connection_type(self) -> str:
        # The server returns a service connection only to bots and to users who can edit the
        # service, so a run with a personal token may have none; serviceType names the same dialect
        connection_config = self.config.serviceConnection.root.config if self.config.serviceConnection else None
        if connection_config is not None and connection_config.type is not None:
            return str(connection_config.type.value)
        service_name = self.config.serviceName
        if not service_name:
            return ""
        # Table binding may already have resolved this service. Its cached names are lowercase,
        # whereas the dialect mapper expects the canonical enum spelling (for example BigQuery).
        # The shared lookup handles API and transport failures; cache its miss for this dbt source
        # too, so a failed lookup does not repeat for every model's SQL lineage.
        service_type = get_database_service_type(self.metadata, service_name)
        return next((item.value for item in DatabaseServiceType if item.value.lower() == service_type), "")

    def _map_catalogs_in_sql(self, sql: str) -> str:
        """
        Swap each mapped catalog in the three-part table names of compiled SQL for the database
        it is ingested under, so query lineage looks the tables up where they really are.
        See ADR:2026-10-14-dbt-catalog-mapping-resolves-engine-database-names.
        """
        if not self.catalog_mapping:
            return sql
        # one pass over all catalogs, so a mapped database that is also a key is not mapped again
        catalogs = "|".join(re.escape(catalog) for catalog in sorted(self.catalog_mapping, key=len, reverse=True))
        return re.sub(
            rf'(?<![\w."`])("?)({catalogs})\1(?=\s*\.\s*(?:"[^"]+"|[\w$]+)\s*\.)',
            lambda match: f'"{self.catalog_mapping[match.group(2).casefold()]}"',
            sql,
            flags=re.IGNORECASE,
        )

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        return cls(config, metadata)

    def test_connection(self) -> None:
        """
        DBT does not need to connect to any source to process information
        """

    def prepare(self):
        """
        By default for DBT nothing is required to be prepared
        """

    def _load_omd_custom_properties(self):
        """
        Loads custom properties definitions for the entity types dbt writes them to
        """
        self.omd_custom_properties = self._fetch_custom_property_definitions("table")
        self.omd_metric_custom_properties = self._fetch_custom_property_definitions("metric")

    def _fetch_custom_property_definitions(self, entity_type: str) -> dict[str, Any]:
        definitions: dict[str, Any] = {}
        try:
            response = self.metadata.client.get(f"/metadata/types/name/{entity_type}?fields=customProperties")

            for prop in (response or {}).get("customProperties") or []:
                definitions[prop["name"]] = prop

            logger.debug("Loaded %d custom properties for %s", len(definitions), entity_type)
        except Exception as exc:
            logger.warning("Error loading custom properties for %s: %s", entity_type, exc)
        return definitions

    def get_dbt_domain(self, manifest_node: Any) -> EntityReference | None:
        """
        Extracts domain from meta.openmetadata.domain and returns EntityReference
        """
        try:
            if not manifest_node or not hasattr(manifest_node, "meta") or not manifest_node.meta:
                return None

            dbt_meta_info = DbtMeta(**manifest_node.meta)
            if dbt_meta_info.openmetadata and dbt_meta_info.openmetadata.domain:
                domain_name = dbt_meta_info.openmetadata.domain
                domain_entity = find_domain_by_name(self.metadata, domain_name)

                if domain_entity:
                    domain_ref_data = format_domain_reference(domain_entity)
                    if domain_ref_data:
                        entity_ref = EntityReference(**domain_ref_data)
                        return entity_ref  # noqa: RET504
                else:
                    logger.warning(f"Domain '{domain_name}' not found in OpenMetadata")

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Unable to ingest domain from DBT due to: {exc}")

        return None

    @cached_property
    def certification_classification(self) -> str:
        """The classification whose tags the server reads as a certification badge"""
        try:
            settings = self.metadata.get_settings_by_name(SettingType.assetCertificationSettings)
            if settings and isinstance(settings.config_value, AssetCertificationSettings):
                return settings.config_value.allowedClassification
        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(
                "Unable to read the certification settings, assuming %r: %s",
                DEFAULT_CERTIFICATION_CLASSIFICATION,
                exc,
            )
        return DEFAULT_CERTIFICATION_CLASSIFICATION

    @staticmethod
    def _declared_certification(manifest_node: Any) -> str | None:
        meta = getattr(manifest_node, "meta", None)
        openmetadata = meta.get("openmetadata") if isinstance(meta, dict) else None
        declared = openmetadata.get("certification") if isinstance(openmetadata, dict) else None
        return str(declared) if declared else None

    def get_dbt_certification(self, declared: str, table_fqn: str) -> AssetCertification | None:
        """
        Looks meta.openmetadata.certification up as the fully qualified tag name it is written as.
        The server checks that its classification is the one configured for certification, and
        stamps appliedDate and expiryDate from its validity period; the dates sent here only
        satisfy the schema. See ADR:2026-12-09-dbt-meta-certification-sets-the-table-certification.
        """
        tag_label = None
        try:
            parts = fqn.split(declared)
            if len(parts) >= 2:
                tag_label = get_tag_label(
                    metadata=self.metadata,
                    tag_name=fqn.FQN_SEPARATOR.join(parts[1:]),
                    classification_name=parts[0],
                )
        except Exception:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
        if not tag_label:
            self.status.warning(
                table_fqn,
                f"Skipped the dbt certification {declared!r}: no tag has this fully qualified name",
            )
            return None
        applied_date = datetime.now()
        return AssetCertification(
            tagLabel=tag_label,
            appliedDate=Timestamp(datetime_to_timestamp(applied_date, milliseconds=True)),
            expiryDate=Timestamp(datetime_to_timestamp(applied_date + relativedelta(months=3), milliseconds=True)),
        )

    def _apply_dbt_certification(
        self, table_entity: Table, declared: str, *, database_name: str | None, schema_name: str | None
    ) -> None:
        table_fqn = model_str(table_entity.fullyQualifiedName)
        if not self._is_only_table_with_its_name(table_entity, database_name=database_name, schema_name=schema_name):
            self.status.warning(
                table_fqn,
                f"Skipped the dbt certification {declared!r}: the dbt reference matches more than one table, "
                "or the lookup that checks it failed",
            )
            return
        certification = self.get_dbt_certification(declared, table_fqn)
        if not certification:
            return
        current = table_entity.certification
        if current and model_str(current.tagLabel.tagFQN) == model_str(certification.tagLabel.tagFQN):
            return
        certified = deepcopy(table_entity)
        certified.certification = certification
        self.metadata.patch(entity=Table, source=table_entity, destination=certified)

    def _is_only_table_with_its_name(
        self, table_entity: Table, *, database_name: str | None, schema_name: str | None
    ) -> bool:
        """
        Whether the dbt reference names this table and no other. A reference with its database and
        schema that resolved in the configured service is unique by its FQN. One missing either part
        is searched with a wildcard, and one resolved in any service (catalogMapping) through
        FIRST_MATCH, which keeps a single result, so neither lookup reports ambiguity. This check is
        scoped to the certification on purpose: a badge on the wrong table states a trust the table
        has not earned. The rest of the dbt metadata still attaches to the first match.
        """
        service, database, schema, table_name = fqn.split(model_str(table_entity.fullyQualifiedName))
        in_configured_service = service == self.config.serviceName
        if in_configured_service and database_name and schema_name:
            return True
        matches = self.metadata.es_search_from_fqn(
            entity_type=Table,
            fqn_search_string=fqn.build_es_fqn_search_string(
                database if database_name else None,
                schema if schema_name else None,
                service if in_configured_service else None,
                table_name.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?"),
            ),
            size=2,
        )
        return len([match for match in matches or () if match is not None]) == 1

    def _is_certification_tag(self, tag: TagLabel) -> bool:
        return (
            tag.source == TagSource.Classification
            and fqn.split(model_str(tag.tagFQN))[0] == self.certification_classification
        )

    def get_dbt_owner(self, manifest_node: Any, catalog_node: Any | None) -> EntityReferenceList | None:  # noqa: C901
        """
        Returns dbt owner with priority:
        1. manifest_node.meta.openmetadata.owner (OpenMetadata docs format - HIGHEST PRIORITY)
        2. manifest_node.meta.owner (old format)
        3. catalog_node.metadata.owner (standard DBT location - LOWEST PRIORITY)
        """
        try:
            dbt_owner = None

            # PRIORITY 1: Check manifest node meta.openmetadata.owner
            if manifest_node and manifest_node.meta:
                openmetadata = manifest_node.meta.get("openmetadata", {})
                if openmetadata:
                    openmetadata_owner = openmetadata.get("owner")
                    if openmetadata_owner:
                        dbt_owner = openmetadata_owner

            # PRIORITY 2: Check old format meta.owner
            if not dbt_owner:  # noqa: SIM102
                if manifest_node and manifest_node.meta:
                    old_owner = manifest_node.meta.get(DbtCommonEnum.OWNER.value)
                    if old_owner:
                        dbt_owner = old_owner

            # PRIORITY 3: Check catalog node
            if not dbt_owner:  # noqa: SIM102
                if catalog_node:
                    try:
                        catalog_owner = catalog_node.metadata.owner
                        if catalog_owner:
                            dbt_owner = catalog_owner
                    except Exception as catalog_exc:
                        logger.debug(f"Error accessing catalog_node.metadata.owner: {catalog_exc}")

            if dbt_owner and isinstance(dbt_owner, str):
                owner_ref = self.metadata.get_reference_by_name(
                    name=dbt_owner, is_owner=True
                ) or self.metadata.get_reference_by_email(email=dbt_owner)
                if owner_ref:
                    return owner_ref
                logger.warning(f"Unable to ingest owner from DBT since no user or team was found with name {dbt_owner}")
            elif dbt_owner and isinstance(dbt_owner, list):
                owner_list = EntityReferenceList(root=[])
                for owner_name in dbt_owner:
                    owner_ref = self.metadata.get_reference_by_name(
                        name=owner_name, is_owner=True
                    ) or self.metadata.get_reference_by_email(email=owner_name)
                    if owner_ref:
                        owner_list.root.extend(owner_ref.root)
                    else:
                        logger.warning(
                            f"Unable to ingest owner from DBT since no user or team was found with name {owner_name}"
                        )
                if owner_list.root:
                    return owner_list
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Unable to ingest owner from DBT due to: {exc}")
        return None

    def check_columns(self, catalog_node):
        for catalog_key, catalog_column in catalog_node.get("columns").items():
            if all(required_catalog_key in catalog_column for required_catalog_key in REQUIRED_CATALOG_KEYS):
                logger.debug(f"Successfully Validated DBT Column: {catalog_key}")
            else:
                logger.warning(
                    f"Error validating DBT Column: {catalog_key}\n"
                    f"Please check if following keys exist for the column node: {REQUIRED_CATALOG_KEYS}"
                )

    def validate_dbt_files(self, dbt_files: DbtFiles):
        """
        Method to validate DBT files
        """
        # Validate the Manifest File
        logger.debug("Validating Manifest File")

        if self.source_config.dbtConfigSource and dbt_files.dbt_manifest:
            manifest_entities = {
                **dbt_files.dbt_manifest[DbtCommonEnum.NODES.value],
                **dbt_files.dbt_manifest[DbtCommonEnum.SOURCES.value],
                **dbt_files.dbt_manifest.get(DbtCommonEnum.EXPOSURES.value, {}),
            }
            catalog_entities = None
            if dbt_files.dbt_catalog:
                catalog_entities = {
                    **dbt_files.dbt_catalog[DbtCommonEnum.NODES.value],
                    **dbt_files.dbt_catalog[DbtCommonEnum.SOURCES.value],
                }
            for key, manifest_node in manifest_entities.items():
                if manifest_node[DbtCommonEnum.RESOURCETYPE.value] in [item.value for item in SkipResourceTypeEnum]:
                    continue

                if manifest_node[DbtCommonEnum.RESOURCETYPE.value] == DbtCommonEnum.EXPOSURE.value:
                    if all(required_key in manifest_node for required_key in REQUIRED_EXPOSURE_KEYS):
                        logger.debug(f"Successfully Validated DBT Node: {key}")
                    else:
                        logger.warning(
                            f"Error validating DBT Node: {key}\n"
                            f"Please check if following keys exist for the node: {REQUIRED_EXPOSURE_KEYS}"
                        )

                    continue

                # Validate if all the required keys are present in the manifest nodes
                if all(required_key in manifest_node for required_key in REQUIRED_MANIFEST_KEYS):
                    logger.debug(f"Successfully Validated DBT Node: {key}")
                else:
                    logger.warning(
                        f"Error validating DBT Node: {key}\n"
                        f"Please check if following keys exist for the node: {REQUIRED_MANIFEST_KEYS}"
                    )

                # Validate the catalog file if it is passed
                if catalog_entities:
                    catalog_node = catalog_entities.get(key)
                    if catalog_node and "columns" in catalog_node:
                        self.check_columns(catalog_node=catalog_node)
                    else:
                        logger.warning(f"Unable to find the node or columns in the catalog file for dbt node: {key}")

    def filter_tags(self, tags: list[str]) -> list[str]:
        """
        Filter tags based on tag filter pattern if configured
        """
        if self.source_config.tagFilterPattern:
            return [tag for tag in tags if not filter_by_tag(self.source_config.tagFilterPattern, tag)]
        return tags

    def process_dbt_domain(self, data_model_link: DataModelLink):
        """
        Method to process DBT domain using existing patch_domain method
        """
        table_entity: Table = data_model_link.table_entity

        if not table_entity:
            return

        table_fqn = table_entity.fullyQualifiedName.root
        logger.debug(f"Processing DBT domain for: {table_fqn}")

        try:
            domain_name = self.extracted_domains.get(table_fqn)

            if not domain_name:
                logger.debug(f"No domain found for table {table_fqn}")
                return

            domain_entity = find_domain_by_name(self.metadata, domain_name)

            if not domain_entity:
                logger.warning(f"Domain '{domain_name}' not found in OpenMetadata for table {table_fqn}")
                return

            domain_ref_data = format_domain_reference(domain_entity)
            if not domain_ref_data:
                logger.warning(f"Failed to format domain reference for '{domain_name}'")
                return

            domain_ref = EntityReference(**domain_ref_data)

            # Create an EntityReferenceList with the domain reference
            domain_list = EntityReferenceList(root=[domain_ref])

            # Use the existing patch_domain method
            updated_entity = self.metadata.patch_domain(entity=Table, source=table_entity, domains=domain_list)

            if updated_entity:
                logger.info(f"Successfully updated domain for table {table_fqn}")
            else:
                logger.debug(f"Domain already set for table {table_fqn}, skipping update")

        except Exception as exc:  # pylint: disable=broad-except
            logger.warning(f"Failed to update dbt domain for {table_fqn}: {exc}")
            logger.debug(traceback.format_exc())

    def process_dbt_data_products(self, data_model_link: DataModelLink):
        """
        Attach the table to every Data Product listed in
        meta.openmetadata.dataProducts. Products are resolved through the
        OpenMetadata API; unknown products are reported as warnings and never
        created implicitly. Re-running is idempotent because the assets/add
        endpoint only adds the relationship when it is missing.
        """
        table_entity: Table = data_model_link.table_entity

        if not table_entity:
            return

        table_fqn = model_str(table_entity.fullyQualifiedName)
        product_names = self.extracted_data_products.get(table_fqn)

        if not product_names:
            return

        asset_ref = EntityReference(id=table_entity.id, type="table")

        for product_name in product_names:
            try:
                data_product = self.metadata.get_by_name(entity=DataProduct, fqn=product_name)

                if not data_product:
                    logger.warning(
                        "Data Product '%s' not found in OpenMetadata for table %s; skipping assignment",
                        product_name,
                        table_fqn,
                    )
                    continue

                self.metadata.add_assets_to_data_product(model_str(data_product.fullyQualifiedName), [asset_ref])
                logger.info("Added table %s to Data Product '%s'", table_fqn, product_name)

            except Exception as exc:  # pylint: disable=broad-except
                logger.warning(
                    "Failed to assign Data Product '%s' to %s: %s. If this is a domain validation "
                    "error, ensure the table's domain matches the Data Product's domain.",
                    product_name,
                    table_fqn,
                    exc,
                )
                logger.debug(traceback.format_exc())

    def process_dbt_custom_properties(self, data_model_link: DataModelLink):
        """
        Method to process DBT custom properties using new patch_custom_properties method
        """
        table_entity: Table = data_model_link.table_entity

        if not table_entity:
            return

        table_fqn = table_entity.fullyQualifiedName.root
        logger.debug(f"Processing DBT custom properties for: {table_fqn}")

        try:
            custom_properties = self.extracted_custom_properties.get(table_fqn, {})

            if not custom_properties:
                logger.debug(f"No custom_properties found for table {table_fqn}")
                return

            logger.info(f"Processing {len(custom_properties)} custom_properties for table {table_fqn}")

            # Validate and convert custom properties
            valid_custom_properties = self._validate_custom_properties(table_entity, custom_properties)

            if not valid_custom_properties:
                logger.warning(f"No valid custom properties found for table {table_fqn}")
                return

            # Use the new patch_custom_properties method
            updated_entity = self.metadata.patch_custom_properties(
                entity=Table,
                entity_id=table_entity.id,
                custom_properties=valid_custom_properties,
                force=False,  # Merge with existing properties
            )

            if updated_entity:
                logger.info(f"Successfully updated custom properties for table {table_fqn}")
            else:
                logger.warning(f"Failed to update custom properties for table {table_fqn}")

        except Exception as exc:
            logger.warning(f"Failed to process custom properties for {table_fqn}: {exc}")
            logger.debug(traceback.format_exc())

    def _validate_custom_properties(
        self,
        table_entity: Table,
        custom_properties: dict[str, Any],
    ) -> dict[str, Any] | None:
        """
        Validates and converts a table's custom properties against the table definitions
        """
        return self._validate_custom_properties_against(
            definitions=self.omd_custom_properties,
            custom_properties=custom_properties,
            entity_label=f"Table {model_str(table_entity.fullyQualifiedName)}",
        )

    def _validate_custom_properties_against(
        self,
        definitions: dict[str, Any],
        custom_properties: dict[str, Any],
        entity_label: str,
    ) -> dict[str, Any] | None:
        """
        Validates and converts custom properties with comprehensive type checking.

        This method performs three-layer validation:
        1. Property existence check - Is the property defined in OpenMetadata?
        2. Type compatibility check - Does the value type match the expected type?
        3. Format validation - Does the value meet format requirements?

        Args:
            definitions: Custom property definitions registered for the target entity type
            custom_properties: Dictionary of custom property names to values from DBT
            entity_label: Entity being processed, used in the validation log messages

        Returns:
            Dictionary of validated and converted custom properties, or None if no valid properties
        """
        valid_custom_properties = {}
        validation_errors = []

        logger.debug("Validating %d custom properties for %s", len(custom_properties), entity_label)

        for field_name, field_value in custom_properties.items():
            # Step 1: Check if property exists in OpenMetadata
            if field_name not in definitions:
                error_msg = (
                    f"Custom property '{field_name}' not found in OpenMetadata. "
                    f"Please create it in the OpenMetadata UI before ingesting."
                )
                logger.warning("%s: %s", entity_label, error_msg)
                validation_errors.append(f"{field_name}: Property not defined")
                continue

            custom_property = definitions[field_name]
            property_type = custom_property["propertyType"]["name"]

            # Extract property configuration (format, enum values, etc.)
            property_config = custom_property.get("customPropertyConfig", {}).get("config")

            # Step 2: Validate and convert value (single pass)
            # This validates type compatibility, format constraints, and converts to backend format
            # For enum types, validation also filters out invalid values
            # For entity references, fetches and converts entities from OpenMetadata
            is_valid, error_detail, converted_value = validate_custom_property_value(
                property_name=field_name,
                property_type=property_type,
                property_config=property_config,
                value=field_value,
                metadata=self.metadata,
            )

            if not is_valid:
                # Format detailed error message
                error_msg = format_validation_error_message(
                    field_name=field_name,
                    property_type=property_type,
                    value=field_value,
                    error_detail=error_detail,
                )
                logger.warning("%s: %s", entity_label, error_msg)
                validation_errors.append(f"{field_name}: {error_detail}")
                continue

            # Check if conversion failed (converted_value is None)
            if converted_value is None:
                error_msg = (
                    f"Failed to convert custom property '{field_name}' (type: {property_type}, value: {field_value})"
                )
                logger.warning("%s: %s", entity_label, error_msg)
                validation_errors.append(f"{field_name}: Conversion failed")
                continue

            # Log if enum values were filtered
            if property_type == "enum" and converted_value != field_value:
                logger.debug(
                    "%s: Filtered enum property '%s' from %s to %s",
                    entity_label,
                    field_name,
                    field_value,
                    converted_value,
                )

            # Successfully validated and converted
            valid_custom_properties[field_name] = converted_value
            logger.debug(
                "✓ Validated custom property '%s' for %s: %s → %s (type: %s)",
                field_name,
                entity_label,
                field_value,
                converted_value,
                property_type,
            )

        # Log validation summary
        if validation_errors:
            logger.warning(
                "Custom property validation errors for %s:\n%s",
                entity_label,
                "\n".join(f"  • {err}" for err in validation_errors),
            )

        if valid_custom_properties:
            logger.debug(
                "Successfully validated %d/%d custom properties for %s",
                len(valid_custom_properties),
                len(custom_properties),
                entity_label,
            )
        else:
            logger.warning(
                "No valid custom properties found for %s (attempted: %d)",
                entity_label,
                len(custom_properties),
            )

        return valid_custom_properties if valid_custom_properties else None

    def yield_dbt_tags(self, dbt_objects: DbtObjects) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        Create and yield tags from DBT
        """
        if self.source_config.dbtConfigSource and dbt_objects.dbt_manifest and self.source_config.includeTags:
            manifest_entities = {
                **dbt_objects.dbt_manifest.nodes,
                **dbt_objects.dbt_manifest.sources,
            }
            logger.debug("Processing DBT Tags")
            dbt_tags_list = []
            for key, manifest_node in manifest_entities.items():
                try:
                    if manifest_node.resource_type in [item.value for item in SkipResourceTypeEnum]:
                        continue

                    # Add the tags from the model
                    model_tags = manifest_node.tags
                    if model_tags:
                        dbt_tags_list.extend(self.filter_tags(model_tags))

                    # snapshot nodes may have columns=None (columns are inferred at runtime)
                    for _, column in (manifest_node.columns or {}).items():  # noqa: PERF102
                        column_tags = column.tags
                        if column_tags:
                            dbt_tags_list.extend(self.filter_tags(column_tags))
                except Exception as exc:
                    yield Either(
                        left=StackTraceError(
                            name=key,
                            error=f"Unable to process DBT tags for node: f{key} - {exc}",
                            stackTrace=traceback.format_exc(),
                        )
                    )
            try:
                # Deduplicate tags before building FQNs
                dbt_tags_list = list(set(dbt_tags_list)) if dbt_tags_list else []

                # Create all the tags added
                dbt_tag_labels = [
                    fqn.build(
                        self.metadata,
                        Tag,
                        classification_name=self.tag_classification_name,
                        tag_name=tag_name,
                    )
                    for tag_name in dbt_tags_list
                ]
                yield from get_ometa_tag_and_classification(
                    tags=[fqn.split(tag_label)[1] for tag_label in dbt_tag_labels],
                    classification_name=self.tag_classification_name,
                    tag_description="dbt Tags",
                    classification_description="dbt classification",
                )
            except Exception as exc:
                yield Either(
                    left=StackTraceError(
                        name="Tags and Classification",
                        error=f"Unexpected exception creating DBT tags: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    @staticmethod
    def _get_latest_result(dbt_objects: DbtObjects, key: str):
        """
        When multiple run_results files are present (e.g. split by domain),
        the same unique_id may appear in more than one file.  Return the
        result with the most recent ``execute`` completed_at timestamp so
        that OpenMetadata always reflects the latest test state.

        Compile-only entries are only considered when nothing else matched: a
        ``dbt docs generate`` artifact produced after a ``dbt test`` one carries
        the newer timestamp, and preferring it would discard the real result
        before add_dbt_test_result() could ingest it (issue #29824).
        """
        matches = [
            item for run_result in dbt_objects.dbt_run_results for item in run_result.results if item.unique_id == key
        ]
        if not matches:
            return None
        matches = [item for item in matches if not is_compiled_only_result(item)] or matches
        if len(matches) == 1:
            return matches[0]

        def _execute_completed_at(result):
            for timing in result.timing or []:
                if timing.name == "execute" and timing.completed_at:
                    completed = timing.completed_at
                    if isinstance(completed, str):
                        try:
                            return datetime.strptime(completed, DBT_RUN_RESULT_DATE_FORMAT)
                        except ValueError:
                            dot = completed.rfind(".")
                            if dot != -1:
                                completed = completed[: dot + 7] + "Z"
                            try:
                                return datetime.strptime(completed, DBT_RUN_RESULT_DATE_FORMAT)
                            except ValueError:
                                return None
                    return completed
            return None

        timestamped = [(r, _execute_completed_at(r)) for r in matches]
        with_ts = [(r, ts) for r, ts in timestamped if ts is not None]
        if with_ts:
            return max(with_ts, key=lambda pair: pair[1])[0]
        return matches[0]

    def add_dbt_tests(self, key: str, manifest_node, manifest_entities, dbt_objects: DbtObjects) -> None:
        """
        Method to append dbt test cases for later processing
        """
        upstream_nodes = self.parse_upstream_nodes_with_names(manifest_entities, manifest_node)
        self.context.get().dbt_tests[key] = {DbtCommonEnum.MANIFEST_NODE.value: manifest_node}
        self.context.get().dbt_tests[key][DbtCommonEnum.UPSTREAM.value] = [node.fqn for node in upstream_nodes]
        self.context.get().dbt_tests[key][DbtCommonEnum.UPSTREAM_BY_NAME.value] = build_upstream_name_map(
            upstream_nodes
        )
        self.context.get().dbt_tests[key][DbtCommonEnum.RESULTS.value] = self._get_latest_result(dbt_objects, key)

    def add_dbt_exposure(self, key: str, manifest_node, manifest_entities):
        exposure_entity = self.parse_exposure_node(manifest_node)

        if exposure_entity:
            self.context.get().exposures[key] = {
                DbtCommonEnum.EXPOSURE: exposure_entity,
                DbtCommonEnum.MANIFEST_NODE: manifest_node,
            }

            self.context.get().exposures[key][DbtCommonEnum.UPSTREAM] = self.parse_upstream_nodes(
                manifest_entities, manifest_node
            )

    def add_dbt_sources(self, key: str, manifest_node, dbt_objects: DbtObjects) -> None:
        """
        Method to append dbt test cases based on sources file for later processing
        In dbt manifest sources node name is table/view name (not test name like with test nodes)
        So in order for the test creation to be named precisely I am amending manifest node name within it's deepcopy
        """
        manifest_node_new = deepcopy(manifest_node)
        manifest_node_new.name = manifest_node_new.name + "_freshness"

        freshness_test_result = next(
            (item for item in dbt_objects.dbt_sources.results if item.unique_id == key),
            None,
        )
        if not freshness_test_result:
            return

        # A freshness check tests the source table itself. Sources are graph roots with no
        # depends_on, so resolving upstreams the way a dbt test node does always yields an
        # empty list and leaves the test case with no table to attach to.
        table_entity = self._resolve_table(
            get_corrected_name(manifest_node.database),
            get_corrected_name(manifest_node.schema_),
            get_source_physical_name(manifest_node),
            literal_table_name=True,
        )
        if not table_entity:
            logger.warning(f"Table entity not found for dbt source {key}, skipping its freshness test")
            return

        # searchAcrossDatabases lets the lookup resolve under a different service, so the
        # test case has to follow the entity that was actually found, not the FQN we guessed
        source_fqn = model_str(table_entity.fullyQualifiedName)

        self.context.get().dbt_tests[key + "_freshness"] = {DbtCommonEnum.MANIFEST_NODE.value: manifest_node_new}
        self.context.get().dbt_tests[key + "_freshness"][DbtCommonEnum.UPSTREAM.value] = [source_fqn]
        self.context.get().dbt_tests[key + "_freshness"][DbtCommonEnum.UPSTREAM_BY_NAME.value] = (
            build_upstream_name_map([build_upstream_node(manifest_node, source_fqn)])
        )
        self.context.get().dbt_tests[key + "_freshness"][DbtCommonEnum.RESULTS.value] = freshness_test_result
        # sources.json results share the dbt_tests collection with run_results.json
        # results but are a different artifact shape, so tag them at the producer
        # instead of sniffing the parsed object downstream
        self.context.get().dbt_tests[key + "_freshness"][DbtCommonEnum.IS_FRESHNESS.value] = True

    def _build_table_fqn(
        self,
        database_name: str | None,
        schema_name: str | None,
        table_name: str,
        *,
        literal_table_name: bool = False,
    ) -> str | None:
        return fqn.build(
            self.metadata,
            entity_type=Table,
            service_name=self.config.serviceName,
            database_name=(database_name or "*") if literal_table_name else database_name,
            schema_name=(schema_name or "*") if literal_table_name else schema_name,
            table_name=table_name,
            skip_es_search=literal_table_name,
        )

    def _search_table(self, fqn_search_string: str | None, *, literal_table_name: bool = False) -> Table | None:
        if not fqn_search_string:
            return None
        parts = fqn.split(fqn_search_string)
        if len(parts) != 4:
            return None
        table_name = parts[3]
        if literal_table_name:
            # A source identifier can contain search metacharacters; choosing the first
            # wildcard match would attach its metadata and lineage to an arbitrary table.
            table_name = table_name.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?")
        # Tags need to be fetched to include the certification
        entities = get_table_binding_resolution(self.metadata, parts[0]).resolve(
            TableReference(parts[1], parts[2], table_name),
            service_name=parts[0],
            fields=("sourceHash", "certification"),
            lookup=TableLookup.FIRST_MATCH,
        )
        if len(entities) > 1:
            self.status.warning(fqn_search_string, "Ambiguous dbt metadata attachment; resolved multiple tables")
        return entities[0] if len(entities) == 1 else None

    def _get_table_entity_in_mapped_database(self, table_fqn: str, *, literal_table_name: bool = False) -> Table | None:
        """
        The manifest names a node's database the way the dbt adapter sees it: dbt-trino
        writes the Trino catalog, while the BigQuery connector ingests the same table under
        the GCP project id. catalogMapping states the ingested name, and the table is looked
        up under it in the configured service first, then in any service, since the mapped
        database usually belongs to a different service than the engine dbt ran on.
        See ADR:2026-10-14-dbt-catalog-mapping-resolves-engine-database-names.
        """
        _, database_name, schema_name, table_name = fqn.split(table_fqn)
        mapped_database = self.catalog_mapping.get(database_name.casefold()) if database_name else None
        if not mapped_database:
            return None
        for service_name in (self.config.serviceName, "*"):
            table_entity = self._search_table(
                fqn.build(
                    self.metadata,
                    entity_type=Table,
                    service_name=service_name,
                    database_name=mapped_database,
                    schema_name=schema_name,
                    table_name=fqn.unquote_name(table_name) if literal_table_name else table_name,
                    skip_es_search=True,
                ),
                literal_table_name=literal_table_name,
            )
            if table_entity:
                return table_entity
        logger.warning(
            "Table '%s.%s' not found under the database '%s' that catalogMapping sets for '%s', "
            "falling back to the database in the dbt manifest",
            schema_name,
            table_name,
            mapped_database,
            database_name,
        )
        return None

    def _get_table_entity(self, table_fqn, *, literal_table_name: bool = False) -> Table | None:
        try:
            table_entity = self._get_table_entity_in_mapped_database(
                table_fqn, literal_table_name=literal_table_name
            ) or self._search_table(table_fqn, literal_table_name=literal_table_name)
            if table_entity:
                logger.debug(f"Using Table Entity: {table_entity.fullyQualifiedName.root}with id {table_entity.id}")
                return table_entity

            if self.source_config.searchAcrossDatabases:
                logger.warning(
                    f"Table {table_fqn} not found under service: {self.config.serviceName}."
                    "Trying to find table across services"
                )
                _, database_name, schema_name, table_name = fqn.split(table_fqn)
                table_fqn = fqn.build(
                    self.metadata,
                    entity_type=Table,
                    service_name="*",
                    database_name=database_name,
                    schema_name=schema_name,
                    table_name=fqn.unquote_name(table_name) if literal_table_name else table_name,
                    skip_es_search=literal_table_name,
                )
                table_entity = self._search_table(table_fqn, literal_table_name=literal_table_name)
                if table_entity:
                    return table_entity

            logger.warning(
                f"Unable to find the table '{table_fqn}' in OpenMetadata. "
                "Please check if the table exists and is ingested in OpenMetadata. "
                "Also, ensure the name, database, and schema of the manifest node"
                "match the table present in OpenMetadata."
            )
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to get table entity '{table_fqn}' from OpenMetadata: {exc}")

        return None

    def _resolve_table(
        self,
        database_name: str | None,
        schema_name: str | None,
        table_name: str,
        *,
        literal_table_name: bool = False,
    ) -> Table | None:
        key = (database_name, schema_name, table_name, literal_table_name)
        if key in self.resolved_tables:
            return self.resolved_tables.get(key)
        table_fqn = self._build_table_fqn(
            database_name=database_name,
            schema_name=schema_name,
            table_name=table_name,
            literal_table_name=literal_table_name,
        )
        table_entity = (
            self._get_table_entity(table_fqn=table_fqn, literal_table_name=literal_table_name) if table_fqn else None
        )
        # Misses are not kept: _get_table_entity returns None for a failed lookup as well.
        if table_entity:
            self.resolved_tables.put(key, table_entity)
        return table_entity

    def _iter(self) -> Iterable[Either]:
        if self.source_config.includeSchemaMetadata:
            self.schema_metadata = DbtSchemaMetadata(self)
        try:
            yield from super()._iter()
        finally:
            self.schema_metadata = None
            self.schema_source_tables.clear()

    def collect_dbt_schema_metadata(self, dbt_objects: DbtObjects) -> None:
        if self.schema_metadata and dbt_objects.dbt_manifest:
            self.schema_metadata.collect(dbt_objects.dbt_manifest.sources, self.schema_source_tables)
            self.schema_source_tables.clear()

    def apply_dbt_schema_metadata(self) -> None:
        if self.schema_metadata:
            self.schema_metadata.apply()

    # pylint: disable=too-many-locals, too-many-branches
    def yield_data_models(self, dbt_objects: DbtObjects) -> Iterable[Either[DataModelLink]]:  # noqa: C901
        """
        Yield the data models
        """
        self.reported_unresolved_upstreams.clear()
        self.resolved_tables.clear()
        self.wildcard_expansions.clear()
        if self.source_config.dbtConfigSource and dbt_objects.dbt_manifest:
            logger.debug("Parsing DBT Data Models")
            manifest_entities = {
                **dbt_objects.dbt_manifest.sources,
                **dbt_objects.dbt_manifest.nodes,
                **dbt_objects.dbt_manifest.exposures,
            }
            catalog_entities = None
            if dbt_objects.dbt_catalog:
                catalog_entities = {
                    **dbt_objects.dbt_catalog.sources,
                    **dbt_objects.dbt_catalog.nodes,
                }
            self.context.get().data_model_links = []
            self.context.get().exposures = {}
            self.context.get().dbt_tests = {}
            self.context.get().dbt_metrics = {}
            self.context.get().table_domains = {}
            self.context.get().table_custom_properties = {}
            self.context.get().run_results_generate_time = None
            self.context.get().sources_generate_time = None

            # Since we'll be processing multiple run_results for a single project
            # we'll only consider the first run_results generated_at time
            if dbt_objects.dbt_run_results and dbt_objects.dbt_run_results[0].metadata.generated_at:
                self.context.get().run_results_generate_time = dbt_objects.dbt_run_results[0].metadata.generated_at
            if dbt_objects.dbt_sources and dbt_objects.dbt_sources.metadata.generated_at:
                self.context.get().sources_generate_time = dbt_objects.dbt_sources.metadata.generated_at
            dbt_project_name = getattr(dbt_objects.dbt_manifest.metadata, "project_name", None)
            for key, manifest_node in manifest_entities.items():
                try:
                    resource_type = getattr(
                        manifest_node.resource_type,
                        "value",
                        manifest_node.resource_type,
                    )
                    # If the run_results file is passed then only DBT tests will be processed
                    if dbt_objects.dbt_run_results and resource_type == SkipResourceTypeEnum.TEST.value:
                        # Test nodes will be processed further in the topology
                        self.add_dbt_tests(
                            key,
                            manifest_node=manifest_node,
                            manifest_entities=manifest_entities,
                            dbt_objects=dbt_objects,
                        )
                        continue

                    if dbt_objects.dbt_sources and resource_type == DbtCommonEnum.SOURCE.value:
                        self.add_dbt_sources(
                            key,
                            manifest_node=manifest_node,
                            dbt_objects=dbt_objects,
                        )

                    if resource_type == DbtCommonEnum.EXPOSURE.value:
                        self.add_dbt_exposure(key, manifest_node, manifest_entities)
                        continue

                    # Skip the ephemeral nodes since it is not materialized
                    if check_ephemeral_node(manifest_node):
                        logger.debug(f"Skipping ephemeral DBT node: {key}.")
                        continue

                    # Skip the analysis and test nodes
                    if resource_type in [item.value for item in SkipResourceTypeEnum]:
                        logger.debug(f"Skipping DBT node: {key}.")
                        continue

                    model_name = (
                        get_source_physical_name(manifest_node)
                        if resource_type == DbtCommonEnum.SOURCE.value
                        else get_dbt_model_name(manifest_node)
                    )

                    # snapshots can redirect output to a different schema/database via config.target_schema/target_database
                    if resource_type == "snapshot":
                        location = get_snapshot_effective_schema_and_database(manifest_node)
                        node_schema = location.schema_
                        node_database = location.database
                    else:
                        node_schema = manifest_node.schema_
                        node_database = manifest_node.database

                    # Filter the dbt models based on filter patterns using effective schema/database
                    filter_model = self.is_filtered(
                        database_name=get_corrected_name(node_database),
                        schema_name=get_corrected_name(node_schema),
                        table_name=model_name,
                    )
                    if filter_model.is_filtered:
                        self.status.filter(filter_model.model_fqn, filter_model.message)
                        continue

                    logger.debug(f"Processing DBT node: {model_name}")

                    catalog_node = None
                    if catalog_entities:
                        catalog_node = catalog_entities.get(key)

                    dbt_table_tags_list = []
                    if manifest_node.tags:
                        manifest_node.tags = self.filter_tags(manifest_node.tags)
                        dbt_table_tags_list = (
                            get_tag_labels(
                                metadata=self.metadata,
                                tags=manifest_node.tags,
                                classification_name=self.tag_classification_name,
                                include_tags=self.source_config.includeTags,
                            )
                            or []
                        )
                    dbt_compiled_query = get_dbt_compiled_query(manifest_node)
                    dbt_raw_query = get_dbt_raw_query(manifest_node)

                    table_entity = self._resolve_table(
                        get_corrected_name(node_database),
                        get_corrected_name(node_schema),
                        model_name,
                        literal_table_name=resource_type == DbtCommonEnum.SOURCE.value,
                    )
                    if (
                        self.schema_metadata
                        and resource_type == DbtCommonEnum.SOURCE.value
                        and key in dbt_objects.dbt_manifest.sources
                        and getattr(manifest_node, "source_meta", None)
                    ):
                        self.schema_source_tables[key] = table_entity

                    if table_entity:
                        logger.debug(
                            f"Using Table Entity for datamodel: {table_entity.fullyQualifiedName.root}"
                            f"with id {table_entity.id}"
                        )
                        declared_certification = self._declared_certification(manifest_node)
                        if declared_certification:
                            self._apply_dbt_certification(
                                table_entity,
                                declared_certification,
                                database_name=get_corrected_name(node_database),
                                schema_name=get_corrected_name(node_schema),
                            )

                        # catalogMapping and searchAcrossDatabases can resolve the table under another
                        # database or service, and the domain, data products and custom properties
                        # read from meta are applied by the FQN of the table that was found
                        table_fqn = model_str(table_entity.fullyQualifiedName)
                        if manifest_node.meta:
                            dbt_table_tags_list.extend(self.process_dbt_meta(manifest_node.meta, table_fqn) or [])
                        if declared_certification:
                            # The data model write re-applies these tags after the certification
                            # patch, and the server reads any tag of the certification classification
                            # as the badge: a Bronze would compete with the declared Gold, a repeated
                            # Gold would be stored again without the patched expiry, and a skipped
                            # declaration would let an ordinary tag become the badge instead
                            dbt_table_tags_list = [
                                tag for tag in dbt_table_tags_list if not self._is_certification_tag(tag)
                            ]

                        upstream_nodes = self.parse_upstream_nodes_with_names(
                            manifest_entities, manifest_node, expand_wildcard_sources=True
                        )
                        data_model_link = DataModelLink(
                            table_entity=table_entity,
                            upstream_table_ids={node.fqn: node.table_id for node in upstream_nodes if node.table_id},
                            parse_query_lineage=is_dbt_sql_node(manifest_node),
                            # Sources and seeds never list parents, and dbt Mesh injects another
                            # project's public models with no parents, so only this project's
                            # models and snapshots qualify.
                            # ADR:2026-11-09-dbt-override-lineage-deletes-when-the-manifest-declares-no-parent
                            declared_no_upstream=resource_type in ("model", "snapshot")
                            and (
                                dbt_project_name is None
                                or getattr(manifest_node, "package_name", None) == dbt_project_name
                            )
                            and not getattr(getattr(manifest_node, "depends_on", None), "nodes", None),
                            datamodel=DataModel(
                                modelType=ModelType.DBT,
                                resourceType=resource_type,
                                description=manifest_node.description if manifest_node.description else None,
                                path=get_data_model_path(manifest_node=manifest_node),
                                rawSql=SqlQuery(dbt_raw_query) if dbt_raw_query else None,
                                sql=SqlQuery(dbt_compiled_query) if dbt_compiled_query else None,
                                columns=self.parse_data_model_columns(manifest_node, catalog_node),
                                upstream=[node.fqn for node in upstream_nodes],
                                owners=self.get_dbt_owner(
                                    manifest_node=manifest_node,
                                    catalog_node=catalog_node,
                                ),
                                tags=dbt_table_tags_list or [],
                                dbtSourceProject=dbt_project_name,
                            ),
                        )

                        domain_ref = self.get_dbt_domain(manifest_node)
                        if domain_ref:
                            self.context.get().table_domains[table_fqn] = domain_ref

                        yield Either(right=data_model_link)
                        self.context.get().data_model_links.append(data_model_link)

                except Exception as exc:
                    yield Either(
                        left=StackTraceError(
                            name=key,
                            error=f"Unexpected exception parsing DBT node due to {exc}",
                            stackTrace=traceback.format_exc(),
                        )
                    )

            self._collect_dbt_metrics(dbt_objects)

    def _collect_dbt_metrics(self, dbt_objects: DbtObjects):
        if not getattr(self.source_config, "includeMetrics", False):
            return
        manifest = dbt_objects.dbt_manifest
        metrics = getattr(manifest, "metrics", None) or {}
        semantic_models = getattr(manifest, "semantic_models", None) or {}
        if not metrics:
            return
        logger.debug(f"Found {len(metrics)} dbt metrics to process")
        for key in order_metrics_by_dependency(metrics):
            self.context.get().dbt_metrics[key] = {
                "metric_node": metrics[key],
                "semantic_models": semantic_models,
                "all_metrics": metrics,
            }

    def parse_upstream_nodes(self, manifest_entities, dbt_node):
        """
        Method to fetch the upstream nodes
        """
        return [node.fqn for node in self.parse_upstream_nodes_with_names(manifest_entities, dbt_node)]

    def parse_upstream_nodes_with_names(self, manifest_entities, dbt_node, *, expand_wildcard_sources: bool = False):
        """
        Method to fetch the upstream nodes as UpstreamNode entries.

        The dbt names are kept alongside the FQN because the FQN is built from the model
        alias, while dbt ``ref()`` expressions carry the model name.

        ``expand_wildcard_sources`` keeps a wildcard source (BigQuery ``events_*``) as an upstream,
        so lineage reaches every table it reads; tests and exposures attach to one table and
        leave it out.
        """
        upstream_nodes = []
        if (
            hasattr(dbt_node, "depends_on")
            and hasattr(dbt_node.depends_on, "nodes")
            and dbt_node.depends_on
            and dbt_node.depends_on.nodes
        ):
            for node in dbt_node.depends_on.nodes:
                try:
                    parent_node = manifest_entities[node]
                    parent_resource_type = getattr(
                        parent_node.resource_type,
                        "value",
                        parent_node.resource_type,
                    )
                    table_name = (
                        get_source_physical_name(parent_node)
                        if parent_resource_type == DbtCommonEnum.SOURCE.value
                        else get_dbt_model_name(parent_node)
                    )
                    if parent_resource_type == "snapshot":
                        parent_location = get_snapshot_effective_schema_and_database(parent_node)
                        parent_database = parent_location.database
                        parent_schema = parent_location.schema_
                    else:
                        parent_database = parent_node.database
                        parent_schema = parent_node.schema_

                    filter_model = self.is_filtered(
                        database_name=get_corrected_name(parent_database),
                        schema_name=get_corrected_name(parent_schema),
                        table_name=table_name,
                    )
                    if filter_model.is_filtered:
                        continue

                    # check if the node is an ephemeral node
                    # Recursively store the upstream of the ephemeral node in the upstream list
                    if check_ephemeral_node(parent_node):
                        upstream_nodes.extend(
                            self.parse_upstream_nodes_with_names(
                                manifest_entities, parent_node, expand_wildcard_sources=expand_wildcard_sources
                            )
                        )
                    elif (
                        expand_wildcard_sources
                        and parent_resource_type == DbtCommonEnum.SOURCE.value
                        and table_name.endswith("*")
                        and get_table_binding_resolution(
                            self.metadata, self.config.serviceName
                        ).supports_wildcard_tables
                        and (
                            wildcard_fqn := self._build_table_fqn(
                                get_corrected_name(parent_database),
                                get_corrected_name(parent_schema),
                                table_name,
                                literal_table_name=True,
                            )
                        )
                    ):
                        # A wildcard table reads every table it matches, and no table is named with a `*`;
                        # create_dbt_lineage expands it into one edge per match.
                        # ADR:2026-11-03-bigquery-daily-shards-use-stable-logical-tables
                        upstream_nodes.append(build_upstream_node(parent_node, wildcard_fqn))
                    else:
                        # check if the parent table exists in OM before adding it to the upstream list
                        table_entity = self._resolve_table(
                            get_corrected_name(parent_database),
                            get_corrected_name(parent_schema),
                            table_name,
                            literal_table_name=parent_resource_type == DbtCommonEnum.SOURCE.value,
                        )
                        # catalogMapping and searchAcrossDatabases can resolve the parent under another
                        # database or service, so lineage and tests follow the table that was found
                        if table_entity:
                            upstream_nodes.append(
                                build_upstream_node(
                                    parent_node,
                                    model_str(table_entity.fullyQualifiedName),
                                    table_entity.id.root,
                                )
                            )
                except Exception as exc:  # pylint: disable=broad-except
                    logger.debug(traceback.format_exc())
                    logger.warning(f"Failed to parse the DBT node {node} to get upstream nodes: {exc}")
                    continue

        return upstream_nodes

    def parse_data_model_columns(self, manifest_node: Any, catalog_node: Any) -> list[Column]:
        """
        Method to parse the DBT columns
        """
        columns = []
        # snapshot nodes default columns to None; treat as empty to avoid AttributeError
        manifest_columns = manifest_node.columns or {}
        for key, manifest_column in manifest_columns.items():
            try:
                logger.debug(f"Processing DBT column: {key}")
                # If catalog file is passed, pass the column information from catalog file
                catalog_column = None
                if catalog_node and catalog_node.columns:
                    catalog_column = catalog_node.columns.get(key)
                column_name = catalog_column.name if catalog_column else manifest_column.name
                column_description = None
                if catalog_column and catalog_column.comment:
                    column_description = catalog_column.comment

                dbt_column_tag_list = []
                manifest_column.tags = self.filter_tags(manifest_column.tags)
                dbt_column_tag_list.extend(
                    get_tag_labels(
                        metadata=self.metadata,
                        tags=manifest_column.tags,
                        classification_name=self.tag_classification_name,
                        include_tags=self.source_config.includeTags,
                    )
                    or []
                )

                if manifest_column.meta:
                    dbt_column_meta = DbtMeta(**manifest_column.meta)
                    logger.debug(f"Processing DBT column glossary: {key}")
                    if dbt_column_meta.openmetadata and dbt_column_meta.openmetadata.glossary:
                        dbt_column_tag_list.extend(
                            get_tag_labels(
                                metadata=self.metadata,
                                tags=dbt_column_meta.openmetadata.glossary,
                                include_tags=self.source_config.includeTags,
                                tag_type=GlossaryTerm,
                            )
                            or []
                        )

                    if (
                        self.source_config.includeTags
                        and dbt_column_meta.openmetadata
                        and dbt_column_meta.openmetadata.tags
                    ):
                        for tag_fqn in dbt_column_meta.openmetadata.tags:
                            if not tag_fqn:
                                continue
                            try:
                                tag_parts = fqn.split(tag_fqn)
                            except Exception as exc:  # pylint: disable=broad-except
                                logger.debug(traceback.format_exc())
                                logger.warning(f"Failed to parse tag FQN {tag_fqn!r} for column {column_name}: {exc}")
                                continue
                            if len(tag_parts) >= 2:
                                classification_name = tag_parts[0]
                                tag_name = fqn.FQN_SEPARATOR.join(tag_parts[1:])
                                dbt_column_tag_list.extend(
                                    get_tag_labels(
                                        metadata=self.metadata,
                                        tags=[tag_name],
                                        classification_name=classification_name,
                                        include_tags=self.source_config.includeTags,
                                    )
                                    or []
                                )

                columns.append(
                    Column(
                        name=column_name,
                        # If the catalog description is present, use it, else use the manifest description.
                        # dbt writes "" for a declared column it has no description for.
                        description=column_description or manifest_column.description or None,
                        dataType=ColumnTypeParser.get_column_type(
                            catalog_column.type if catalog_column else manifest_column.data_type
                        ),
                        dataLength=1,
                        ordinalPosition=catalog_column.index if catalog_column else None,
                        tags=dbt_column_tag_list or [],
                    )
                )
                logger.debug(f"Successfully processed DBT column: {key}")
            except Exception as exc:  # pylint: disable=broad-except
                logger.debug(traceback.format_exc())
                logger.warning(f"Failed to parse DBT column {column_name}: {exc}")

        return columns

    def parse_exposure_node(self, exposure_spec) -> Any | None:
        """
        Parses the exposure node verifying if it's type is supported and if provided label matches FQN of
        Open Metadata entity. Returns entity object if both conditions are met.

        The implementation assumes that value of meta.open_metadata_fqn provided in DBT exposures object matches
        to FQN of OpenMetadata entity.

        ```yaml
        exposures:
          - name: orders_dashboard
            label: orders
            meta:
              open_metadata_fqn: sample_looker.orders  # OpenMetadata entity FullyQualifiedName
            type: dashboard
            maturity: high
            url: http://localhost:808/looker/dashboard/8/
            description: >
              Exemplary OM Looker Dashboard.

            depends_on:
              - ref('fact_sales')
        ```
        """
        exposure_type = exposure_spec.type.value
        entity_type = ExposureTypeMap.get(exposure_type, {}).get("entity_type")

        if not entity_type:
            logger.warning(f"Exposure type [{exposure_spec.type.value}] not supported.")

            return None

        try:
            entity_fqn = exposure_spec.meta["open_metadata_fqn"]
        except KeyError:
            logger.warning(f"meta.open_metadata_fqn not found in [{exposure_spec.name}] exposure spec.")
            return None

        entity = self.metadata.get_by_name(fqn=entity_fqn, entity=entity_type)

        if not entity:
            logger.warning(f"Entity [{entity_fqn}] of [{exposure_type}] type not found in Open Metadata.")

            return None

        return entity

    @cached_property
    def wildcard_expansions(self) -> LRUCache[tuple[Table, ...] | None]:
        """A run's wildcard expansions, shared by the lineage stages of every model reading them."""
        return LRUCache(RESOLVED_TABLES_CACHE_SIZE)

    @staticmethod
    def _wildcard_upstreams(data_model_link: DataModelLink) -> list[str]:
        """
        Upstreams kept as a wildcard to expand. A source whose identifier really contains a `*` on an
        engine without wildcard tables resolved to its table, so it carries an id and is not one.
        """
        return [
            upstream
            for upstream in data_model_link.datamodel.upstream or []
            if upstream not in data_model_link.upstream_table_ids
            and len(parts := fqn.split(upstream)) == 4
            and "*" in parts[3]
        ]

    def _overrides_lineage(self, data_model_link: DataModelLink) -> bool:
        """
        Whether this run may replace a model's dbt lineage. Not while a wildcard upstream's match is
        incomplete: replacing would delete the edges it could not confirm, so the run only adds edges.
        """
        return bool(self.source_config.overrideLineage) and all(
            self._wildcard_upstream_tables(upstream) is not None
            for upstream in self._wildcard_upstreams(data_model_link)
        )

    def _wildcard_upstream_tables(self, upstream: str) -> tuple[Table, ...] | None:
        """Every table a wildcard upstream reads, or None when the match is incomplete; once per run."""
        try:
            return self.wildcard_expansions.get(upstream)
        except KeyError:
            pass
        tables: tuple[Table, ...] | None
        try:
            tables = self._resolve_wildcard_upstream(fqn.split(upstream))
            if not tables:
                self.status.warning(
                    upstream,
                    f"dbt lineage edge dropped: no table in OpenMetadata matches the wildcard source '{upstream}'",
                )
        except Exception as exc:
            logger.debug(traceback.format_exc())
            tables = None
            self.status.warning(
                upstream, f"dbt lineage incomplete for wildcard source '{upstream}'; preserving prior lineage: {exc}"
            )
        self.wildcard_expansions.put(upstream, tables)
        return tables

    def _resolve_wildcard_upstream(self, parts: list[str]) -> tuple[Table, ...]:
        """
        Every table a wildcard upstream reads, looked up in the order every other dbt node uses: the
        catalogMapping database in the configured service, then in any service
        (ADR:2026-10-14-dbt-catalog-mapping-resolves-engine-database-names), then the manifest
        database, in any service too when searchAcrossDatabases is set.
        """
        service_name, database, schema, table_name = parts
        database = None if database == "*" else database
        mapped_database = self.catalog_mapping.get(database.casefold()) if database else None
        lookups: list[tuple[str, str | None]] = (
            [(service_name, mapped_database), ("*", mapped_database)] if mapped_database else []
        )
        lookups.append((service_name, database))
        if self.source_config.searchAcrossDatabases:
            lookups.append(("*", database))
        resolution = get_table_binding_resolution(self.metadata, service_name)
        matches: tuple[Table, ...] = ()
        for lookup_service, lookup_database in lookups:
            matches = resolution.resolve(
                TableReference(lookup_database, schema, table_name),
                service_name=lookup_service,
                lookup=TableLookup.SEARCH,
            )
            services = sorted({fqn.split(model_str(table.fullyQualifiedName))[0] for table in matches})
            if len(services) > 1:
                raise ValueError(f"its tables are ingested under several services {services}")
            if matches:
                break
        return matches

    def create_dbt_lineage(self, data_model_link: DataModelLink) -> Iterable[Either[AddLineageRequest]]:
        """
        Method to process DBT lineage from upstream nodes
        """
        to_entity: Table = data_model_link.table_entity
        logger.debug(f"Processing DBT lineage for: {to_entity.fullyQualifiedName.root}")

        # A wildcard upstream links only the tables its expansion finds; any other lookup would take
        # whichever single table the pattern hits first
        wildcard_targets = {
            upstream: self._wildcard_upstream_tables(upstream) for upstream in self._wildcard_upstreams(data_model_link)
        }
        override_lineage = self._overrides_lineage(data_model_link)

        resolved = data_model_link.upstream_table_ids
        for upstream_node in data_model_link.datamodel.upstream or []:
            try:
                if upstream_node in wildcard_targets:
                    for upstream_table in wildcard_targets[upstream_node] or ():
                        yield Either(
                            right=OMetaLineageRequest(
                                lineage_request=AddLineageRequest(
                                    edge=EntitiesEdge(
                                        fromEntity=EntityReference(id=upstream_table.id, type="table"),
                                        toEntity=EntityReference(id=to_entity.id, type="table"),
                                        lineageDetails=LineageDetails(
                                            source=LineageSource.DbtLineage,
                                            sqlQuery=SqlQuery(data_model_link.datamodel.sql.root)
                                            if data_model_link.datamodel.sql
                                            else None,
                                        ),
                                    )
                                ),
                                override_lineage=override_lineage,
                            )
                        )
                    continue
                from_id = resolved.get(upstream_node)
                if from_id is None:
                    from_entity = self._get_table_entity(table_fqn=upstream_node)
                    from_id = from_entity.id.root if from_entity else None
                if from_id and to_entity:
                    lineage_request = AddLineageRequest(
                        edge=EntitiesEdge(
                            fromEntity=EntityReference(
                                id=Uuid(from_id),
                                type="table",
                            ),
                            toEntity=EntityReference(
                                id=Uuid(to_entity.id.root),
                                type="table",
                            ),
                            lineageDetails=LineageDetails(
                                source=LineageSource.DbtLineage,
                                sqlQuery=SqlQuery(data_model_link.datamodel.sql.root)
                                if data_model_link.datamodel.sql
                                else None,
                            ),
                        )
                    )
                    yield Either(
                        right=OMetaLineageRequest(
                            lineage_request=lineage_request,
                            override_lineage=override_lineage,
                        )
                    )
                elif upstream_node not in self.reported_unresolved_upstreams:
                    self.reported_unresolved_upstreams.add(upstream_node)
                    self.status.warning(
                        upstream_node,
                        f"dbt lineage edge dropped: upstream table '{upstream_node}' was not "
                        f"returned by OpenMetadata, so no edge was created to "
                        f"'{model_str(to_entity.fullyQualifiedName)}'. Either the table has not been "
                        "ingested or the lookup itself failed - check the logs above for a "
                        "search or API error. Further models referencing this upstream are not "
                        "reported again.",
                    )

            except Exception as exc:  # pylint: disable=broad-except
                logger.debug(traceback.format_exc())
                logger.warning(f"Failed to parse the node {upstream_node} to capture lineage: {exc}")

        if self.source_config.overrideLineage and data_model_link.declared_no_upstream:
            yield Either(
                right=OMetaDeleteLineageBySource(
                    entity=EntityReference(id=to_entity.id, type="table"),
                    source=LineageSource.DbtLineage,
                )
            )

    def _query_lineage_services(self, model_service: str, data_model_link: DataModelLink) -> list[str]:
        """
        The services the SQL's tables are looked up in: the model's own, then each one an upstream was
        found in. catalogMapping and searchAcrossDatabases can resolve an upstream under another service,
        and a wildcard upstream keeps the configured service's FQN while its tables can be elsewhere.
        See ADR:2026-10-14-dbt-catalog-mapping-resolves-engine-database-names.
        """
        wildcard_upstreams = set(self._wildcard_upstreams(data_model_link))
        services = [model_service]
        for upstream in data_model_link.datamodel.upstream or []:
            services.append(fqn.split(upstream)[0])
            if upstream in wildcard_upstreams:
                services.extend(
                    fqn.split(model_str(table.fullyQualifiedName))[0]
                    for table in self._wildcard_upstream_tables(upstream) or ()
                )
        return list(dict.fromkeys(services))

    def create_dbt_query_lineage(self, data_model_link: DataModelLink) -> Iterable[Either[LineageRequest]]:
        """
        Method to process DBT lineage from queries
        """
        if data_model_link.datamodel.sql and not data_model_link.parse_query_lineage:
            logger.debug(
                "Skipping query lineage for %s: its dbt code is not SQL, so its lineage comes from the dbt"
                " dependencies only",
                model_str(data_model_link.table_entity.fullyQualifiedName),
            )
            return
        if data_model_link.datamodel.sql:
            to_entity: Table = data_model_link.table_entity
            logger.debug(f"Processing DBT Query lineage for: {to_entity.fullyQualifiedName.root}")

            try:
                source_elements = fqn.split(to_entity.fullyQualifiedName.root)
                # remove service name from fqn to make it parseable in format db.schema.table
                query_fqn = fqn._build(  # pylint: disable=protected-access
                    *source_elements[-3:]
                )
                query_fqn = ".".join([f'"{i}"' for i in query_fqn.split(".")])
                query = f"create table {query_fqn} as {self._map_catalogs_in_sql(data_model_link.datamodel.sql.root)}"
                dialect = ConnectionTypeDialectMapper.dialect_of(self.lineage_connection_type)
                lineages = get_lineage_by_query(
                    self.metadata,
                    query=query,
                    service_names=self._query_lineage_services(source_elements[0], data_model_link),
                    database_name=source_elements[1],
                    schema_name=source_elements[2],
                    dialect=dialect,
                    timeout_seconds=self.source_config.parsingTimeoutLimit,
                    lineage_source=LineageSource.DbtLineage,
                    view_entity=to_entity,
                )
                override_lineage = self._overrides_lineage(data_model_link)
                for lineage in lineages or []:
                    if lineage.right is not None:
                        yield Either(
                            right=OMetaLineageRequest(
                                lineage_request=lineage.right,
                                override_lineage=override_lineage,
                            )
                        )
                    else:
                        yield lineage

            except Exception as exc:  # pylint: disable=broad-except
                yield Either(
                    left=StackTraceError(
                        name=data_model_link.datamodel.sql.root,
                        error=(
                            f"Failed to parse the query {data_model_link.datamodel.sql.root} to capture lineage: {exc}"
                        ),
                        stackTrace=traceback.format_exc(),
                    )
                )

    def create_dbt_exposures_lineage(self, exposure_spec: dict) -> Iterable[Either[AddLineageRequest]]:
        """
        Method to process dbt exposure lineage
        """
        to_entity = exposure_spec[DbtCommonEnum.EXPOSURE]
        upstream = exposure_spec[DbtCommonEnum.UPSTREAM]
        manifest_node = exposure_spec[DbtCommonEnum.MANIFEST_NODE]

        for upstream_node in upstream:
            try:
                from_es_result = self.metadata.es_search_from_fqn(
                    entity_type=Table,
                    fqn_search_string=upstream_node,
                )
                from_entity: Table | list[Table] | None = get_entity_from_es_result(
                    entity_list=from_es_result, fetch_multiple_entities=False
                )
                if from_entity and to_entity:
                    lineage_request = AddLineageRequest(
                        edge=EntitiesEdge(
                            fromEntity=EntityReference(
                                id=Uuid(from_entity.id.root),
                                type="table",
                            ),
                            toEntity=EntityReference(
                                id=Uuid(to_entity.id.root),
                                type=ExposureTypeMap[manifest_node.type.value]["entity_type_name"],
                            ),
                            lineageDetails=LineageDetails(source=LineageSource.DbtLineage),
                        )
                    )
                    yield Either(
                        right=OMetaLineageRequest(
                            lineage_request=lineage_request,
                            override_lineage=self.source_config.overrideLineage,
                        )
                    )
                elif upstream_node not in self.reported_unresolved_upstreams:
                    self.reported_unresolved_upstreams.add(upstream_node)
                    self.status.warning(
                        upstream_node,
                        f"dbt exposure lineage edge dropped: upstream table '{upstream_node}' was "
                        f"not returned by OpenMetadata, so no edge was created to exposure "
                        f"'{manifest_node.name}'. Either the table has not been ingested or the "
                        "lookup itself failed - check the logs above for a search or API error. "
                        "Further nodes referencing this upstream are not reported again.",
                    )

            except Exception as exc:  # pylint: disable=broad-except
                logger.debug(traceback.format_exc())
                logger.warning(f"Failed to parse the node {upstream_node} to capture lineage: {exc}")

    def yield_dbt_metrics(self, metric_entry: dict) -> Iterable[Either[CreateMetricRequest]]:
        metric_node = metric_entry["metric_node"]
        semantic_models = metric_entry["semantic_models"]
        all_metrics = metric_entry.get("all_metrics") or {}
        try:
            metric_name = metric_node.name
            dbt_type = getattr(metric_node.type, "value", str(metric_node.type))
            metric_type = map_dbt_metric_type(dbt_type)

            description = getattr(metric_node, "description", None) or ""
            label = getattr(metric_node, "label", None)

            type_params = getattr(metric_node, "type_params", None)
            metric_expression, related_metrics = self._build_expression_and_related(dbt_type, type_params, all_metrics)

            dimensions = self._extract_dimensions(metric_node, semantic_models, all_metrics)
            measures = self._extract_measures(metric_node, semantic_models, all_metrics)
            filters = self._extract_filters(metric_node)

            granularity = None
            time_gran = getattr(metric_node, "time_granularity", None)
            if time_gran:
                gran_value = getattr(time_gran, "value", str(time_gran)).upper()
                with contextlib.suppress(ValueError):
                    granularity = MetricGranularity(gran_value)

            tags = self._extract_metric_tags(metric_node)

            # Governance metadata lives in the node-level meta (dbt copies config.meta: onto
            # manifest_node.meta while parsing). Tables already ingest owners/domain/tier/
            # glossary/custom properties from there; metrics must too.
            dbt_meta = None
            raw_meta = getattr(metric_node, "meta", None)
            if raw_meta:
                dbt_meta = DbtMeta(**raw_meta)
                # Tier/glossary/tags flow through the tag channel; owner/domain/custom
                # properties/unit of measurement are read directly below. process_dbt_meta also
                # records table-level domain and custom-property side effects, so only feed it
                # meta that needs the tag channel.
                om_meta = raw_meta.get("openmetadata") if isinstance(raw_meta, dict) else None
                if isinstance(om_meta, dict) and any(om_meta.get(k) for k in ("tier", "glossary", "tags")):
                    tag_meta = {"openmetadata": {k: om_meta[k] for k in ("tier", "glossary", "tags") if om_meta.get(k)}}
                    tags = (tags or []) + (self.process_dbt_meta(tag_meta, metric_name) or [])

            owners = self.get_dbt_owner(metric_node, None)
            domain_ref = self.get_dbt_domain(metric_node)
            unit_of_measurement = None
            custom_unit = None
            if dbt_meta and dbt_meta.openmetadata and dbt_meta.openmetadata.unit:
                unit_value = dbt_meta.openmetadata.unit.upper()
                if unit_value in set(UnitOfMeasurement.__members__) and unit_value != UnitOfMeasurement.OTHER.value:
                    unit_of_measurement = UnitOfMeasurement(unit_value)
                else:
                    # MetricRepository.validateCustomUnitOfMeasurement nulls customUnitOfMeasurement
                    # unless unitOfMeasurement is OTHER, and rejects OTHER without one - so a
                    # free-form dbt unit only survives when both are sent together.
                    unit_of_measurement = UnitOfMeasurement.OTHER
                    custom_unit = dbt_meta.openmetadata.unit
            extension = None
            if dbt_meta and dbt_meta.openmetadata and dbt_meta.openmetadata.customProperties:
                # EntityRepository.validateExtension rejects the whole create request when a field
                # is not registered for the metric type, which would cost the metric itself and the
                # rest of its governance metadata - so drop unknown fields like the table path does.
                valid_properties = self._validate_custom_properties_against(
                    definitions=self.omd_metric_custom_properties,
                    custom_properties=dict(dbt_meta.openmetadata.customProperties),
                    entity_label=f"Metric {metric_name}",
                )
                extension = EntityExtension(root=valid_properties) if valid_properties else None
            create_metric = CreateMetricRequest(
                name=metric_name,
                displayName=label or metric_name,
                description=description,
                metricType=metric_type,
                metricExpression=metric_expression,
                granularity=granularity,
                relatedMetrics=related_metrics,
                dimensions=dimensions or None,
                measures=measures or None,
                filters=filters or None,
                tags=tags or None,
                owners=owners,
                domains=[domain_ref.fullyQualifiedName] if domain_ref and domain_ref.fullyQualifiedName else None,
                unitOfMeasurement=unit_of_measurement,
                customUnitOfMeasurement=custom_unit,
                extension=extension,
            )

            yield Either(right=create_metric)

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=getattr(metric_node, "name", "unknown_metric"),
                    error=f"Failed to process dbt metric: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _build_expression_and_related(self, dbt_type, type_params, all_metrics):
        builders = {
            "simple": self._simple_metric_expression,
            "derived": self._derived_metric_expr_and_related,
            "ratio": self._ratio_metric_expr_and_related,
            "cumulative": self._cumulative_metric_expression,
            "conversion": self._conversion_metric_expression,
        }
        metric_expression = None
        related_metrics = None
        builder = builders.get(dbt_type)
        if builder and type_params:
            metric_expression, related_metrics = builder(type_params)
        if related_metrics:
            related_metrics = self._filter_known_metrics(related_metrics, all_metrics)
        return metric_expression, related_metrics

    @staticmethod
    def _metric_aggregation(type_params: Any) -> str | None:
        """Return the aggregation function name from the dbt 1.12+ inline spec.

        In the measure-less spec the aggregation lives on
        ``type_params.metric_aggregation_params.agg``. The manifest parser keeps that
        block as an extra attribute, so it may arrive as a dict or an object. Returns
        ``None`` for the pre-1.12 spec, where the measure itself carries the aggregation.
        """
        params = getattr(type_params, "metric_aggregation_params", None)
        if params is None:
            return None
        agg = params.get("agg") if isinstance(params, dict) else getattr(params, "agg", None)
        return getattr(agg, "value", agg) if agg else None

    @staticmethod
    def _is_simple_metric(metric_node: Any) -> bool:
        """True when the metric is a dbt ``simple`` metric.

        Only simple metrics own a measure, so only they get a synthesised measure from
        the 1.12 inline fields. Derived/ratio/cumulative/conversion carry their formula in
        type_params but do not represent a measure.
        """
        metric_type = getattr(metric_node, "type", None)
        dbt_type = getattr(metric_type, "value", str(metric_type)) if metric_type else None
        return dbt_type == "simple"

    @staticmethod
    def _simple_metric_expression(type_params):
        expression = None
        measure_ref = getattr(type_params, "measure", None)
        measure_name = getattr(measure_ref, "name", None) if measure_ref else None
        if measure_name:
            expression = MetricExpression(language=Language.SQL, code=measure_name)
        else:
            # dbt 1.12+ inline spec: measure ref is absent; use type_params.expr directly
            expr = getattr(type_params, "expr", None)
            if expr:
                expression = MetricExpression(language=Language.SQL, code=expr)
        return expression, None

    @staticmethod
    def _derived_metric_expr_and_related(type_params):
        expression = None
        expr = getattr(type_params, "expr", None)
        if expr:
            expression = MetricExpression(language=Language.SQL, code=expr)
        sub_metrics = getattr(type_params, "metrics", None) or []
        related = [getattr(m, "name", str(m)) for m in sub_metrics] or None
        return expression, related

    @staticmethod
    def _ratio_metric_expr_and_related(type_params):
        expression = None
        numerator = getattr(type_params, "numerator", None)
        denominator = getattr(type_params, "denominator", None)
        num_name = getattr(numerator, "name", str(numerator)) if numerator else ""
        den_name = getattr(denominator, "name", str(denominator)) if denominator else ""
        related = [name for name in (num_name, den_name) if name] or None
        if num_name and den_name:
            expression = MetricExpression(language=Language.SQL, code=f"{num_name} / {den_name}")
        return expression, related

    @staticmethod
    def _cumulative_window_str(type_params):
        window_str = ""
        cum_params = getattr(type_params, "cumulative_type_params", None)
        window = getattr(cum_params, "window", None) if cum_params else None
        if window:
            count = getattr(window, "count", "")
            gran = getattr(window, "granularity", None)
            gran_val = getattr(gran, "value", str(gran)) if gran else ""
            window_str = f" over {count} {gran_val}" if count else ""
        return window_str

    @staticmethod
    def _cumulative_metric_expression(type_params):
        expression = None
        measure_ref = getattr(type_params, "measure", None)
        measure_name = getattr(measure_ref, "name", None) if measure_ref else None
        if not measure_name:
            # dbt 1.12+ inline spec: the measure is gone; a cumulative metric now wraps
            # another metric referenced on cumulative_type_params.metric.
            cum_params = getattr(type_params, "cumulative_type_params", None)
            metric_ref = getattr(cum_params, "metric", None) if cum_params else None
            if isinstance(metric_ref, dict):
                measure_name = metric_ref.get("name")
            else:
                measure_name = getattr(metric_ref, "name", None) if metric_ref else None
        if measure_name:
            window_str = DbtSource._cumulative_window_str(type_params)
            expression = MetricExpression(language=Language.SQL, code=f"cumulative({measure_name}{window_str})")
        return expression, None

    @staticmethod
    def _conversion_metric_expression(type_params):
        expression = None
        conv = getattr(type_params, "conversion_type_params", None)
        if conv:
            base = getattr(conv, "base_measure", None)
            conversion = getattr(conv, "conversion_measure", None)
            base_name = getattr(base, "name", "") if base else ""
            conv_name = getattr(conversion, "name", "") if conversion else ""
            entity = getattr(conv, "entity", "")
            expression = MetricExpression(
                language=Language.SQL,
                code=f"conversion({base_name} -> {conv_name}, entity={entity})",
            )
        return expression, None

    @staticmethod
    def _filter_known_metrics(related_metrics, all_metrics):
        known = {name for node in all_metrics.values() if (name := getattr(node, "name", None))}
        return [name for name in related_metrics if name in known] or None

    def _extract_dimensions(self, metric_node, semantic_models, all_metrics=None) -> list[MetricDimension]:
        result = []
        models = (
            find_semantic_models_transitive(metric_node, semantic_models, all_metrics)
            if all_metrics
            else find_semantic_models_for_metric(metric_node, semantic_models)
        )
        seen = set()
        for sm in models:
            for dim in getattr(sm, "dimensions", None) or []:
                if dim.name in seen:
                    continue
                seen.add(dim.name)
                dim_type = getattr(dim.type, "value", str(dim.type)).upper() if dim.type else None
                result.append(
                    MetricDimension(
                        name=dim.name,
                        type=dim_type,
                        description=getattr(dim, "description", None),
                        expression=getattr(dim, "expr", None),
                    )
                )
        return result

    def _extract_measures(self, metric_node, semantic_models, all_metrics=None) -> list[MetricMeasure]:
        result = []
        models = (
            find_semantic_models_transitive(metric_node, semantic_models, all_metrics)
            if all_metrics
            else find_semantic_models_for_metric(metric_node, semantic_models)
        )
        seen = set()
        for sm in models:
            for measure in getattr(sm, "measures", None) or []:
                if measure.name in seen:
                    continue
                seen.add(measure.name)
                agg_value = getattr(measure.agg, "value", str(measure.agg)) if measure.agg else None
                result.append(
                    MetricMeasure(
                        name=measure.name,
                        aggregation=agg_value,
                        description=getattr(measure, "description", None),
                        expression=getattr(measure, "expr", None),
                    )
                )
        # dbt 1.12+ inline spec: a simple metric no longer references a measure; its
        # aggregation is defined directly on the metric. When the semantic model yields no
        # measures, synthesise one from type_params.expr + metric_aggregation_params so the
        # measure matches the metadata the pre-1.12 spec produced. Restricted to simple
        # metrics: derived/ratio/etc. also carry type_params.expr (their formula), and that
        # belongs only in the metric expression, not as a fabricated measure.
        if not result and self._is_simple_metric(metric_node):
            type_params = getattr(metric_node, "type_params", None)
            expr = getattr(type_params, "expr", None) if type_params else None
            aggregation = self._metric_aggregation(type_params) if type_params else None
            if expr or aggregation:
                result.append(
                    MetricMeasure(
                        name=getattr(metric_node, "name", ""),
                        aggregation=aggregation,
                        description=None,
                        expression=expr,
                    )
                )
        return result

    def _extract_filters(self, metric_node) -> list[MetricFilter]:
        result = []
        filter_obj = getattr(metric_node, "filter", None)
        if filter_obj:
            where_filters = getattr(filter_obj, "where_filters", None) or []
            for wf in where_filters:
                sql_template = getattr(wf, "where_sql_template", None)
                if sql_template:
                    result.append(MetricFilter(where=sql_template))
        return result

    def _extract_metric_tags(self, metric_node) -> list:
        tags = getattr(metric_node, "tags", None) or []
        if not tags:
            return []
        return (
            get_tag_labels(
                metadata=self.metadata,
                tags=tags,
                classification_name=self.tag_classification_name,
                include_tags=bool(self.source_config.includeTags),
            )
            or []
        )

    def create_dbt_metric_lineage(self, metric_entry: dict) -> Iterable[Either[AddLineageRequest]]:
        metric_node = metric_entry["metric_node"]
        semantic_models = metric_entry["semantic_models"]
        all_metrics = metric_entry.get("all_metrics") or {}

        metric_name = metric_node.name
        metric_entity = self.metadata.get_by_name(
            entity=Metric,
            fqn=metric_name,
        )
        if not metric_entity:
            logger.debug(f"Metric entity '{metric_name}' not found, skipping lineage")
            return

        # Table → Metric lineage (from semantic models). Resolve transitively so
        # derived/ratio/conversion metrics that inherit semantic models through parent
        # metrics also get source-table and column lineage, matching dimension/measure extraction.
        models = (
            find_semantic_models_transitive(metric_node, semantic_models, all_metrics)
            if all_metrics
            else find_semantic_models_for_metric(metric_node, semantic_models)
        )
        for sm in models:
            node_relation = getattr(sm, "node_relation", None)
            if not node_relation:
                continue
            try:
                table_fqn = fqn.build(
                    self.metadata,
                    entity_type=Table,
                    service_name=self.config.serviceName,
                    database_name=getattr(node_relation, "database", None),
                    schema_name=node_relation.schema_name,
                    table_name=node_relation.alias,
                )
                from_entity = self._get_table_entity(table_fqn)
                if not from_entity:
                    continue
                columns_lineage = self._build_table_metric_column_lineage(metric_entity, from_entity, sm)
                yield Either(
                    right=OMetaLineageRequest(
                        lineage_request=AddLineageRequest(
                            edge=EntitiesEdge(
                                fromEntity=EntityReference(
                                    id=Uuid(from_entity.id.root),
                                    type="table",
                                ),
                                toEntity=EntityReference(
                                    id=Uuid(metric_entity.id.root),
                                    type="metric",
                                ),
                                lineageDetails=LineageDetails(
                                    source=LineageSource.DbtLineage,
                                    columnsLineage=columns_lineage or None,
                                ),
                            )
                        ),
                        override_lineage=self.source_config.overrideLineage,
                    )
                )
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(
                    f"Failed to create table lineage for metric '{metric_name}' from semantic model '{sm.name}': {exc}"
                )

        # Metric → Metric lineage (for derived/ratio/conversion metrics)
        for parent_name in find_dependent_metric_names(metric_node):
            try:
                parent_entity = self.metadata.get_by_name(entity=Metric, fqn=parent_name)
                if not parent_entity:
                    continue
                columns_lineage = self._build_metric_metric_column_lineage(parent_entity, metric_entity)
                yield Either(
                    right=OMetaLineageRequest(
                        lineage_request=AddLineageRequest(
                            edge=EntitiesEdge(
                                fromEntity=EntityReference(
                                    id=Uuid(parent_entity.id.root),
                                    type="metric",
                                ),
                                toEntity=EntityReference(
                                    id=Uuid(metric_entity.id.root),
                                    type="metric",
                                ),
                                lineageDetails=LineageDetails(
                                    source=LineageSource.DbtLineage,
                                    columnsLineage=columns_lineage or None,
                                ),
                            )
                        ),
                        override_lineage=self.source_config.overrideLineage,
                    )
                )
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(
                    f"Failed to create metric lineage for '{metric_name}' from parent metric '{parent_name}': {exc}"
                )

    _SIMPLE_IDENTIFIER_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")

    def _candidate_source_column(self, child) -> str | None:
        expr = getattr(child, "expr", None)
        if expr and self._SIMPLE_IDENTIFIER_RE.match(expr.strip()):
            return expr.strip()
        return getattr(child, "name", None)

    @staticmethod
    def _find_metric_child_fqn(metric_entity: Metric, children_attr: str, name: str) -> str | None:
        children = getattr(metric_entity, children_attr, None) or []
        for child in children:
            if child.name == name and child.fullyQualifiedName is not None:
                return child.fullyQualifiedName.root
        return None

    def _build_table_metric_column_lineage(
        self,
        metric_entity: Metric,
        from_table_entity: Table,
        semantic_model,
    ) -> list[ColumnLineage]:
        """Column-level lineage from a source table to a metric's dimensions/measures.

        Matches each dimension/measure by `expr` when it's a simple column identifier,
        otherwise falls back to the child's name.
        """
        columns_lineage: list[ColumnLineage] = []
        pairs = (
            ("dimensions", "dimensions"),
            ("measures", "measures"),
        )
        for sm_attr, metric_attr in pairs:
            for child in getattr(semantic_model, sm_attr, None) or []:
                candidate = self._candidate_source_column(child)
                if not candidate:
                    continue
                source_col_fqn = get_column_fqn(from_table_entity, candidate)
                if not source_col_fqn:
                    continue
                metric_child_fqn = self._find_metric_child_fqn(metric_entity, metric_attr, child.name)
                if not metric_child_fqn:
                    continue
                columns_lineage.append(
                    ColumnLineage(
                        fromColumns=[source_col_fqn],
                        toColumn=metric_child_fqn,
                    )
                )
        return columns_lineage

    def _build_metric_metric_column_lineage(self, parent_entity: Metric, child_entity: Metric) -> list[ColumnLineage]:
        """Column-level lineage between metrics by name-matching their children.

        A derived metric inherits dimensions/measures from its parents; whenever a
        child metric has a dimension or measure of the same name as its parent, we
        emit a ColumnLineage connecting the two.
        """
        columns_lineage: list[ColumnLineage] = []
        for attr in ("dimensions", "measures"):
            parent_children = {
                c.name: c for c in (getattr(parent_entity, attr, None) or []) if c.fullyQualifiedName is not None
            }
            for child in getattr(child_entity, attr, None) or []:
                parent_child = parent_children.get(child.name)
                if not parent_child or child.fullyQualifiedName is None:
                    continue
                columns_lineage.append(
                    ColumnLineage(
                        fromColumns=[parent_child.fullyQualifiedName.root],
                        toColumn=child.fullyQualifiedName.root,
                    )
                )
        return columns_lineage

    def process_dbt_meta(self, manifest_meta, table_fqn):
        """
        Method to process DBT meta for Tags and GlossaryTerms
        """
        dbt_table_tags_list = []
        try:
            dbt_meta_info = DbtMeta(**manifest_meta)
            if dbt_meta_info.openmetadata and dbt_meta_info.openmetadata.glossary:
                dbt_table_tags_list.extend(
                    get_tag_labels(
                        metadata=self.metadata,
                        tags=dbt_meta_info.openmetadata.glossary,
                        include_tags=True,
                        tag_type=GlossaryTerm,
                    )
                    or []
                )

            if dbt_meta_info.openmetadata and dbt_meta_info.openmetadata.tier:
                tier_fqn = dbt_meta_info.openmetadata.tier
                dbt_table_tags_list.extend(
                    get_tag_labels(
                        metadata=self.metadata,
                        tags=[tier_fqn.split(fqn.FQN_SEPARATOR)[-1]],
                        classification_name=tier_fqn.split(fqn.FQN_SEPARATOR)[0],
                        include_tags=True,
                    )
                    or []
                )

            if dbt_meta_info.openmetadata and dbt_meta_info.openmetadata.customProperties:
                # Store custom properties mapped to table FQN
                self.extracted_custom_properties[table_fqn] = dbt_meta_info.openmetadata.customProperties

            if dbt_meta_info.openmetadata and dbt_meta_info.openmetadata.domain:
                self.extracted_domains[table_fqn] = dbt_meta_info.openmetadata.domain

            if dbt_meta_info.openmetadata and dbt_meta_info.openmetadata.dataProducts:
                self.extracted_data_products[table_fqn] = dbt_meta_info.openmetadata.dataProducts

            if self.source_config.includeTags and dbt_meta_info.openmetadata and dbt_meta_info.openmetadata.tags:
                for tag_fqn in dbt_meta_info.openmetadata.tags:
                    if not tag_fqn:
                        continue
                    try:
                        tag_parts = fqn.split(tag_fqn)
                    except Exception as exc:  # pylint: disable=broad-except
                        logger.debug(traceback.format_exc())
                        logger.warning(f"Failed to parse tag FQN {tag_fqn!r} for table {table_fqn}: {exc}")
                        continue
                    if len(tag_parts) >= 2:
                        classification_name = tag_parts[0]
                        tag_name = fqn.FQN_SEPARATOR.join(tag_parts[1:])
                        dbt_table_tags_list.extend(
                            get_tag_labels(
                                metadata=self.metadata,
                                tags=[tag_name],
                                classification_name=classification_name,
                                include_tags=self.source_config.includeTags,
                            )
                            or []
                        )

        except Exception as exc:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to process meta dbt Tags and GlossaryTerms: {exc}")

        return dbt_table_tags_list or []

    def process_dbt_descriptions(self, data_model_link: DataModelLink):
        """
        Method to process DBT descriptions using patch APIs
        """
        table_entity: Table = data_model_link.table_entity
        logger.debug(f"Processing DBT Descriptions for: {table_entity.fullyQualifiedName.root}")
        if table_entity:
            try:
                service_name, database_name, schema_name, table_name = fqn.split(table_entity.fullyQualifiedName.root)
                data_model = data_model_link.datamodel
                force_override = False
                if data_model.resourceType != DbtCommonEnum.SOURCE.value and self.source_config.dbtUpdateDescriptions:
                    force_override = True

                # Patch table descriptions from DBT
                if data_model.description:
                    self.metadata.patch_description(
                        entity=Table,
                        source=table_entity,
                        description=data_model.description.root,
                        force=force_override,
                    )

                # Patch column descriptions from DBT
                column_descriptions = []
                for column in data_model.columns:
                    # Markdown is a root model and always truthy, so test its text: an empty
                    # description would otherwise be stored on an undescribed column as "".
                    if column.description and column.description.root:
                        column_descriptions.append(  # noqa: PERF401
                            ColumnDescription(
                                column_fqn=fqn.build(
                                    self.metadata,
                                    entity_type=Column,
                                    service_name=service_name,
                                    database_name=database_name,
                                    schema_name=schema_name,
                                    table_name=table_name,
                                    column_name=column.name.root,
                                ),
                                description=column.description,
                            )
                        )
                self.metadata.patch_column_descriptions(
                    table=table_entity,
                    column_descriptions=column_descriptions,
                    force=force_override,
                )
            except Exception as exc:  # pylint: disable=broad-except
                logger.debug(traceback.format_exc())
                logger.warning(
                    f"Failed to parse the node {table_entity.fullyQualifiedName.root} to update dbt description: {exc}"
                )

    def process_dbt_owners(self, data_model_link: DataModelLink) -> Iterable[Either[PatchedEntity]]:
        """
        Method to process DBT owners
        """
        table_entity: Table = data_model_link.table_entity
        if table_entity:
            logger.debug(f"Processing DBT owners for: {table_entity.fullyQualifiedName.root}")
            try:
                data_model = data_model_link.datamodel
                if data_model.resourceType != DbtCommonEnum.SOURCE.value and self.source_config.dbtUpdateOwners:
                    logger.debug(f"Overwriting owners with DBT owners: {table_entity.fullyQualifiedName.root}")
                    if data_model.owners:
                        new_entity = deepcopy(table_entity)
                        new_entity.owners = data_model.owners
                        yield Either(
                            right=PatchRequest(
                                original_entity=table_entity,
                                new_entity=new_entity,
                                override_metadata=True,
                            )
                        )

            except Exception as exc:  # pylint: disable=broad-except
                yield Either(
                    left=StackTraceError(
                        name=str(table_entity.fullyQualifiedName.root),
                        error=f"Failed to parse the node"
                        f"{table_entity.fullyQualifiedName.root} to update dbt owner: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    def create_dbt_tests_definition(self, dbt_test: dict) -> Iterable[Either[CreateTestDefinitionRequest]]:
        """
        A Method to add DBT test definitions
        """
        try:
            manifest_node = dbt_test.get(DbtCommonEnum.MANIFEST_NODE.value)
            if manifest_node:
                logger.debug(f"Processing DBT Tests Definition for node: {manifest_node.name}")
                entity_type = EntityType.COLUMN if get_manifest_column_name(manifest_node) else EntityType.TABLE
                test_definition_name = get_dbt_test_definition_name(manifest_node, entity_type)
                check_test_definition_exists = self.metadata.get_by_name(
                    fqn=fqn.quote_name(test_definition_name),
                    entity=TestDefinition,
                )
                # A TestDefinition is shared by every dbt test of the same type AND
                # entityType (e.g. column-scoped "unique" tests share one, table-scoped
                # "unique" tests share a different one - same type, incompatible
                # entityLink shapes), so its description is only set on creation and
                # never patched from an individual node.
                if not check_test_definition_exists:
                    yield Either(
                        right=CreateTestDefinitionRequest(
                            name=test_definition_name,
                            description=get_dbt_test_description(manifest_node),
                            entityType=entity_type,
                            testPlatforms=[TestPlatform.dbt],
                            parameterDefinition=create_test_case_parameter_definitions(manifest_node),
                            displayName=None,
                            owners=None,
                        )
                    )
        except Exception as err:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name="Test Definition",
                    error=f"Failed to parse the node to capture tests {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def create_dbt_test_case(self, dbt_test: dict) -> Iterable[Either[CreateTestCaseRequest]]:
        """
        After test suite and test definitions have been processed, add the tests cases info
        """
        try:
            manifest_node = dbt_test.get(DbtCommonEnum.MANIFEST_NODE.value)
            if manifest_node:
                logger.debug(f"Processing DBT Test Case for node: {manifest_node.name}")
                entity_link_list = generate_entity_link(dbt_test)
                for entity_link_str in entity_link_list:
                    table_fqn = get_table_fqn(entity_link_str)
                    logger.debug(f"Table fqn found: {table_fqn}")
                    test_case_fqn = get_dbt_test_case_fqn(entity_link_str, manifest_node.name)

                    test_case = self.metadata.get_by_name(TestCase, test_case_fqn, fields=["testDefinition,testSuite"])
                    description = get_dbt_test_description(manifest_node)
                    if test_case is None and (missing_column := self._missing_test_column(table_fqn, manifest_node)):
                        # The server rejects it with "Invalid column name"; that is a schema.yml
                        # mistake, not an ingestion failure, so it must not fail the run
                        dbt_test[DbtCommonEnum.SKIPPED_MISSING_COLUMN.value] = True
                        self.status.warning(
                            test_case_fqn or manifest_node.name,
                            f"Skipped dbt test [{manifest_node.name}]: column [{missing_column}] does not exist"
                            f" in table [{table_fqn}]. Fix the column name in the dbt schema.yml, or re-run"
                            " the metadata ingestion of the table if the column was added recently.",
                        )
                    elif test_case is None:
                        # Create the test case only if it does not exist
                        entity_type = EntityType.COLUMN if get_manifest_column_name(manifest_node) else EntityType.TABLE
                        test_definition_name = get_dbt_test_definition_name(manifest_node, entity_type)
                        yield Either(
                            right=CreateTestCaseRequest(
                                name=manifest_node.name,
                                description=description,
                                testDefinition=FullyQualifiedEntityName(fqn.quote_name(test_definition_name)),
                                entityLink=entity_link_str,
                                parameterValues=create_test_case_parameter_values(dbt_test),
                                displayName=None,
                                owners=None,
                            )
                        )
                    else:
                        logger.debug(f"Test case Already Exists: {test_case_fqn}")
                        self.patch_dbt_test_case_description(test_case, description)
        except Exception as err:  # pylint: disable=broad-except
            yield Either(
                left=StackTraceError(
                    name="Test Cases",
                    error=f"Failed to parse the node to capture tests {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _missing_test_column(self, table_fqn: str, manifest_node: Any) -> str | None:
        """
        The column a dbt test names when the table in OpenMetadata provably lacks it. An
        unknown table or one without columns is left for the server to judge.
        """
        column_name = get_manifest_column_name(manifest_node)
        if not column_name:
            return None
        table = self.metadata.get_by_name(entity=Table, fqn=table_fqn)
        if table and table.columns and resolve_column_path(table, revert_separators(column_name))[0] is None:
            return column_name
        return None

    def patch_dbt_test_case_description(self, test_case: TestCase, description: str | None) -> None:
        """
        Keep the description of an already ingested test case in sync with dbt.

        Mirrors how table and column descriptions are handled: an empty
        description is always filled in, while an existing one is only
        overridden when dbtUpdateDescriptions is enabled.
        """
        if description:
            logger.debug(f"Patching DBT description for test case: {model_str(test_case.fullyQualifiedName)}")
            self.metadata.patch_description(
                entity=TestCase,
                source=test_case,
                description=description,
                force=bool(self.source_config.dbtUpdateDescriptions),
            )

    @staticmethod
    def _map_dbt_test_status(status_value: str) -> tuple[TestCaseStatus, int]:
        """
        Map a dbt result status onto an OpenMetadata test case status.

        Warnings represent an executed check that exceeded its threshold and map
        to Failed. Unrecognized statuses, including ``runtime error``, map to Aborted.
        """
        if status_value in [item.value for item in DbtTestSuccessEnum]:
            return TestCaseStatus.Success, 1
        if status_value in [item.value for item in DbtTestFailureEnum]:
            return TestCaseStatus.Failed, 0
        return TestCaseStatus.Aborted, 0

    def _resolve_dbt_test_timestamp(self, dbt_test_result, fallback_generate_time) -> datetime | None:
        """
        Resolve when a dbt result was produced.

        Prefers the "execute" timing entry. sources.json runtime-error results carry no
        timing at all, so fall back to the generated_at of the artifact they came from.
        """
        dbt_test_completed_at = None
        for dbt_test_timing in getattr(dbt_test_result, "timing", None) or []:
            if dbt_test_timing.name == "execute":
                dbt_test_completed_at = dbt_test_timing.completed_at

        dbt_timestamp = dbt_test_completed_at or fallback_generate_time

        # check if the timestamp is a str type and convert accordingly
        if isinstance(dbt_timestamp, str):
            try:
                dbt_timestamp = datetime.strptime(dbt_timestamp, DBT_RUN_RESULT_DATE_FORMAT)
            except ValueError:
                # dbt-fusion outputs 9-digit nanosecond timestamps like
                # 2026-07-22T09:27:12.979492347Z which don't match %f (6-digit).
                # Strip trailing digits to 6-digit precision.
                dot = dbt_timestamp.rfind(".")
                if dot != -1:
                    dbt_timestamp = dbt_timestamp[: dot + 7] + "Z"
                try:
                    dbt_timestamp = datetime.strptime(dbt_timestamp, DBT_RUN_RESULT_DATE_FORMAT)
                except ValueError:
                    dbt_timestamp = None

        return dbt_timestamp if isinstance(dbt_timestamp, datetime) else None

    @staticmethod
    def _get_freshness_result_details(dbt_test_result) -> str | None:
        """
        Build the result detail of a source freshness check.

        sources.json has no ``message`` field, so the actionable detail is how far behind
        the source is against its configured thresholds. Runtime errors carry the adapter
        error instead - that variant holds no freshness measurements at all.
        """
        error = getattr(dbt_test_result, "error", None)
        if error:
            return str(error)

        details = []
        age_in_seconds = getattr(dbt_test_result, "max_loaded_at_time_ago_in_s", None)
        if age_in_seconds is not None:
            details.append(f"Data is {age_in_seconds / 3600:.1f} hours old")
        max_loaded_at = getattr(dbt_test_result, "max_loaded_at", None)
        if max_loaded_at:
            details.append(f"max_loaded_at={max_loaded_at}")
        criteria = getattr(dbt_test_result, "criteria", None)
        for threshold_name in ("warn_after", "error_after"):
            threshold = getattr(criteria, threshold_name, None)
            if threshold and threshold.count is not None and threshold.period is not None:
                details.append(f"{threshold_name}={threshold.count} {threshold.period.value}")

        return "; ".join(details) or None

    def _build_freshness_test_case_result(self, manifest_node, dbt_test_result) -> TestCaseResult | None:
        """
        Build the test case result of a `dbt source freshness` run.

        The sources.json shapes have no ``message``, and the runtime-error shape has no
        ``timing`` either, so none of the run_results.json specific handling applies here.
        """
        test_case_status, test_result_value = self._map_dbt_test_status(dbt_test_result.status.value)

        dbt_timestamp = self._resolve_dbt_test_timestamp(dbt_test_result, self.context.get().sources_generate_time)
        if not dbt_timestamp:
            logger.debug(
                "Skipping freshness result for '%s': unparseable timestamp",
                manifest_node.name,
            )
            return None

        return TestCaseResult(
            timestamp=Timestamp(datetime_to_timestamp(dbt_timestamp, milliseconds=True)),
            testCaseStatus=test_case_status,
            testResultValue=[
                TestResultValue(
                    name=dbt_test_result.unique_id,
                    value=str(test_result_value),
                )
            ],
            sampleData=None,
            result=(
                self._get_freshness_result_details(dbt_test_result)
                if test_case_status != TestCaseStatus.Success
                else None
            ),
        )

    def _build_run_result_test_case_result(self, manifest_node, dbt_test_result) -> TestCaseResult | None:
        """
        Build the test case result of a dbt test recorded in run_results.json
        """
        # Skip compiled-only entries: `dbt run` includes test nodes in
        # run_results.json with status="success" but message=null since
        # no test SQL was executed. Executed dbt tests can also have
        # message=null, e.g. passing tests with status="pass". The predicate is
        # shared with _get_latest_result so the selector can never hand over a
        # result this builder then drops (issue #29824).
        if is_compiled_only_result(dbt_test_result):
            logger.debug(
                "Skipping compiled-only test result for '%s' (status is success and message is null).",
                manifest_node.name,
            )
            return None

        test_case_status, test_result_value = self._map_dbt_test_status(dbt_test_result.status.value)

        dbt_timestamp = self._resolve_dbt_test_timestamp(dbt_test_result, self.context.get().run_results_generate_time)
        if not dbt_timestamp:
            logger.debug(
                "Skipping test case result for '%s': unparseable timestamp",
                manifest_node.name,
            )
            return None

        return TestCaseResult(
            timestamp=Timestamp(datetime_to_timestamp(dbt_timestamp, milliseconds=True)),
            testCaseStatus=test_case_status,
            testResultValue=[
                TestResultValue(
                    name=dbt_test_result.unique_id,
                    value=str(test_result_value),
                )
            ],
            sampleData=None,
            result=(dbt_test_result.message if test_case_status != TestCaseStatus.Success else None),
        )

    def add_dbt_test_result(self, dbt_test: dict):
        """
        After test cases has been processed, add the tests results info
        """
        node_name = "unknown"
        try:
            # Process the Test Status
            manifest_node = dbt_test.get(DbtCommonEnum.MANIFEST_NODE.value)
            if manifest_node and not dbt_test.get(DbtCommonEnum.SKIPPED_MISSING_COLUMN.value):
                node_name = manifest_node.name
                logger.debug(f"Adding DBT Test Case Results for node: {node_name}")
                dbt_test_result = dbt_test.get(DbtCommonEnum.RESULTS.value)
                if not dbt_test_result:
                    logger.debug(f"DBT Test Case Results not found for node: {manifest_node.name}")
                    return

                # sources.json freshness results and run_results.json test results reach
                # this handler through the same context key but are different artifact
                # shapes - only run results carry `message`, and freshness runtime errors
                # carry no `timing` either - so each needs its own builder.
                test_case_result = (
                    self._build_freshness_test_case_result(manifest_node, dbt_test_result)
                    if dbt_test.get(DbtCommonEnum.IS_FRESHNESS.value)
                    else self._build_run_result_test_case_result(manifest_node, dbt_test_result)
                )
                if test_case_result is None:
                    return

                # Results belong to the single table the test case was created against,
                # which for multi-upstream tests is not every entry in the upstream list
                table_fqn = get_dbt_test_primary_table_fqn(dbt_test)
                if table_fqn:
                    test_case_fqn = get_dbt_test_case_fqn(
                        get_dbt_test_entity_link(table_fqn, manifest_node), manifest_node.name
                    )

                    logger.debug(f"Adding test case results to {test_case_fqn} ")
                    try:
                        self.metadata.add_test_case_results(
                            test_results=test_case_result,
                            test_case_fqn=test_case_fqn,
                        )
                    except APIError as err:
                        if err.code != 409:
                            raise err  # noqa: TRY201

        except Exception as err:  # pylint: disable=broad-except
            logger.debug(traceback.format_exc())
            self.status.failed(
                StackTraceError(
                    name=f"DBT Test Result {node_name}",
                    error=f"Failed to capture test results for node '{node_name}': {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def close(self):
        self.metadata.close()
