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

import json
from types import SimpleNamespace
from unittest.mock import MagicMock
from uuid import uuid4

import pytest

from metadata.generated.schema.api.data.createDataContract import CreateDataContractRequest
from metadata.generated.schema.api.data.createGlossary import CreateGlossaryRequest
from metadata.generated.schema.api.data.createGlossaryTerm import CreateGlossaryTermRequest
from metadata.generated.schema.api.domains.createDataProduct import CreateDataProductRequest
from metadata.generated.schema.api.domains.createDomain import CreateDomainRequest
from metadata.generated.schema.api.tests.createTestCase import CreateTestCaseRequest
from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.glossary import Glossary
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm, TermReference
from metadata.generated.schema.entity.data.table import Column, ColumnName, Table
from metadata.generated.schema.entity.domains.dataProduct import DataProduct
from metadata.generated.schema.entity.domains.domain import Domain
from metadata.generated.schema.type.basic import EntityExtension, EntityName, FullyQualifiedEntityName, Markdown
from metadata.generated.schema.type.bulkOperationResult import BulkOperationResult
from metadata.generated.schema.type.customProperty import PropertyType
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.status import EntityStatus
from metadata.generated.schema.type.termRelation import TermRelation
from metadata.ingestion.api.steps import Source
from metadata.ingestion.models.patch_request import (
    ARRAY_ENTITY_FIELDS,
    RESTRICT_UPDATE_LIST,
    build_patch,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.metadata.purview.asset_mapper import AssetMappingError, AssetMatch
from metadata.ingestion.source.metadata.purview.client import PurviewApiError
from metadata.ingestion.source.metadata.purview.identity import IdentityResolver
from metadata.ingestion.source.metadata.purview.metadata import PurviewSource
from metadata.ingestion.source.metadata.purview.models import (
    ClassicCategory,
    ClassicEntity,
    ClassicGlossary,
    ClassicTerm,
    Contact,
    CriticalDataElement,
    DataColumn,
    ExternalLink,
    QualityRule,
    Relationship,
    UnifiedAsset,
    UnifiedDataProduct,
    UnifiedDomain,
    UnifiedTerm,
)
from metadata.ingestion.source.metadata.purview.utils import CONFLICTING, AttributeType, custom_property_name, tag_label
from metadata.ingestion.source.metadata.purview.writer import PURVIEW_PATCH_FIELDS
from metadata.utils import fqn

from . import real_payloads  # noqa: TID252

INCLUDE_SWITCHES = (
    "includeDescriptions",
    "includeOwners",
    "includeTags",
    "includeGlossaries",
    "includeLineage",
    "includeCustomProperties",
)


def source(dry_run=False, overwrite=False, **switches: bool) -> PurviewSource:
    result = PurviewSource.__new__(PurviewSource)
    Source.__init__(result)
    result.metadata = MagicMock()
    result.service_connection = SimpleNamespace(
        dryRun=dry_run,
        overwriteMetadata=overwrite,
        classificationName="Purview",
        enableUnifiedCatalog=True,
        enableClassicCatalog=False,
        includeLegacyDescriptions=False,
        **{switch: switches.get(switch, True) for switch in INCLUDE_SWITCHES},
    )
    result._init_run_state()
    return result


def patched(source_obj: PurviewSource) -> SimpleNamespace:
    """The single SDK patch the source sent, as (original, destination)."""
    source_obj.metadata.patch.assert_called_once()
    kwargs = source_obj.metadata.patch.call_args.kwargs
    assert kwargs["allowed_fields"] is PURVIEW_PATCH_FIELDS
    assert kwargs["override_metadata"] is True
    assert kwargs["skip_on_failure"] is False
    return SimpleNamespace(original_entity=kwargs["source"], new_entity=kwargs["destination"])


def patch_paths(source_entity, destination) -> set[str]:
    operations = build_patch(
        source=source_entity,
        destination=destination,
        allowed_fields=PURVIEW_PATCH_FIELDS,
        restrict_update_fields=RESTRICT_UPDATE_LIST,
        array_entity_fields=ARRAY_ENTITY_FIELDS,
        override_metadata=True,
        skip_on_failure=False,
    )
    assert operations is not None
    return {operation["path"] for operation in operations}


def created(source_obj: PurviewSource) -> list:
    """Every record the source created or updated through the SDK, in order."""
    return [call.args[0] for call in source_obj.metadata.create_or_update.call_args_list]


def table(column_description=None) -> Table:
    column = Column.model_construct(
        name=ColumnName("id"),
        fullyQualifiedName=FullyQualifiedEntityName("sql.db.dbo.orders.id"),
        description=column_description,
        dataType="INT",
        tags=[],
        children=None,
    )
    return Table.model_construct(
        id=uuid4(),
        name=EntityName("orders"),
        fullyQualifiedName=FullyQualifiedEntityName("sql.db.dbo.orders"),
        description=Markdown("Native table description"),
        owners=None,
        experts=[],
        tags=[],
        columns=[column],
        extension=None,
    )


def test_column_patch_does_not_change_parent_or_physical_metadata():
    source_obj = source()
    original = table()
    match = AssetMatch(entity_type=Table, fqn="sql.db.dbo.orders", column_name="id", entity=original)

    records = list(
        source_obj._asset_patch(
            match=match,
            description="Curated column description",
            owners=[],
            experts=[],
            tags=[tag_label("Purview", "PII")],
            attributes={},
        )
    )

    assert records == []
    patch = patched(source_obj)
    assert patch.new_entity.description == original.description
    assert patch.new_entity.owners is None
    assert patch.new_entity.tags == []
    assert patch.new_entity.columns[0].dataType == "INT"
    assert patch.new_entity.columns[0].description.root == "Curated column description"
    assert patch.new_entity.columns[0].tags[0].tagFQN.root == "Purview.PII"
    paths = patch_paths(patch.original_entity, patch.new_entity)
    assert paths
    assert all("dataType" not in path for path in paths)
    assert source_obj.report["patched"] == 1


def test_asset_patch_merges_existing_owners_and_tags():
    source_obj = source()
    original = table()
    existing_owner = EntityReference(id=uuid4(), type="user", name="existing")
    imported_owner = EntityReference(id=uuid4(), type="user", name="imported")
    original.owners = EntityReferenceList(root=[existing_owner])
    original.tags = [tag_label("Existing", "Keep")]
    match = AssetMatch(entity_type=Table, fqn=original.fullyQualifiedName.root, column_name=None, entity=original)

    records = list(
        source_obj._asset_patch(
            match=match,
            description="Purview description",
            owners=[imported_owner],
            experts=[],
            tags=[tag_label("Purview", "PII")],
            attributes={},
        )
    )

    assert records == []
    destination = patched(source_obj).new_entity
    assert destination.description.root == "Native table description"
    assert {reference.name for reference in destination.owners.root} == {"existing", "imported"}
    assert {label.tagFQN.root for label in destination.tags} == {"Existing.Keep", "Purview.PII"}
    assert destination.columns == original.columns


@pytest.mark.parametrize("column_name", [None, "id"])
def test_empty_asset_descriptions_accept_curated_text(column_name):
    source_obj = source()
    original = table(column_description="")
    original.description = Markdown("")
    match = AssetMatch(
        entity_type=Table,
        fqn=original.fullyQualifiedName.root,
        column_name=column_name,
        entity=original,
    )

    records = list(source_obj._asset_patch(match, "Curated description", [], [], [], {}))

    assert records == []
    migrated = patched(source_obj).new_entity
    description = migrated.columns[0].description if column_name else migrated.description
    assert description.root == "Curated description"


def test_asset_experts_land_in_the_experts_property_and_never_become_owners():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    owner = EntityReference(id=uuid4(), type="user", name="owner")
    expert_user = EntityReference(id=uuid4(), type="user", name="analyst", fullyQualifiedName="analyst")
    expert_team = EntityReference(id=uuid4(), type="team", name="finance")
    original = table()
    match = AssetMatch(entity_type=Table, fqn=original.fullyQualifiedName.root, column_name=None, entity=original)

    records = list(
        source_obj._asset_patch(
            match=match,
            description=None,
            owners=[owner],
            experts=[expert_user, expert_team],
            tags=[],
            attributes={},
        )
    )

    assert records == []
    destination = patched(source_obj).new_entity
    assert [reference.name for reference in destination.owners.root] == ["owner"]
    assert destination.extension.root["purviewExperts"] == [
        {"id": str(expert_user.id.root), "type": "user", "name": "analyst", "fullyQualifiedName": "analyst"},
        {"id": str(expert_team.id.root), "type": "team", "name": "finance"},
    ]
    (definition,) = source_obj.metadata.create_or_update_custom_property.call_args.args
    assert definition.entity_type is Table
    request = definition.createCustomPropertyRequest
    assert request.name.root == "purviewExperts"
    assert request.customPropertyConfig.config.root == ["user", "team"]


def test_a_failed_property_definition_drops_only_its_value_and_is_tried_again():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj.metadata.create_or_update_custom_property.side_effect = [RuntimeError("rejected"), None]
    owner = EntityReference(id=uuid4(), type="user", name="owner")
    first, second = table(), table()

    records = list(source_obj._asset_patch(table_match(first), None, [owner], [], [], {"Business note": "a"}))
    list(source_obj._asset_patch(table_match(second), None, [owner], [], [], {"Business note": "b"}))

    assert [record.left is not None for record in records] == [True]
    failed, retried = (call.kwargs["destination"] for call in source_obj.metadata.patch.call_args_list)
    assert [reference.name for reference in failed.owners.root] == ["owner"]
    assert failed.extension is None
    assert source_obj.metadata.create_or_update_custom_property.call_count == 2
    assert list(retried.extension.root.values()) == ["b"]


def test_a_rerun_adds_experts_to_those_the_asset_already_has():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    kept = {"id": str(uuid4()), "type": "user", "name": "kept"}
    imported = EntityReference(id=uuid4(), type="user", name="imported")
    original = table()
    original.extension = EntityExtension(root={"purviewExperts": [kept], "other": "value"})
    match = AssetMatch(entity_type=Table, fqn=original.fullyQualifiedName.root, column_name=None, entity=original)

    list(source_obj._asset_patch(match, None, [], [imported], [], {}))

    extension = patched(source_obj).new_entity.extension.root
    assert [item["name"] for item in extension["purviewExperts"]] == ["kept", "imported"]
    assert extension["other"] == "value"


def test_column_experts_have_no_target_and_are_reported():
    source_obj = source()
    match = AssetMatch(entity_type=Table, fqn="sql.db.dbo.orders", column_name="id", entity=table())

    list(source_obj._asset_patch(match, None, [], [EntityReference(id=uuid4(), type="user", name="x")], [], {}))

    assert any("no column-level target" in str(warning) for warning in source_obj.status.warnings)
    source_obj.metadata.create_or_update_custom_property.assert_not_called()


def test_dry_run_emits_no_write_records():
    source_obj = source(dry_run=True)
    match = AssetMatch(entity_type=Table, fqn="sql.db.dbo.orders", column_name=None, entity=table())

    records = list(
        source_obj._asset_patch(
            match=match,
            description="Purview description",
            owners=[],
            experts=[],
            tags=[tag_label("Purview", "PII")],
            attributes={"Business owner note": " curated "},
        )
    )

    assert records == []
    source_obj.metadata.create.assert_not_called()
    source_obj.metadata.create_or_update.assert_not_called()
    source_obj.metadata.patch.assert_not_called()
    assert source_obj.report["planned_writes"] == 1


def test_failed_patch_is_reported_for_the_item_and_iteration_continues():
    source_obj = source()
    source_obj.metadata.patch.side_effect = [RuntimeError("409 conflict"), None]
    first = AssetMatch(entity_type=Table, fqn="sql.db.dbo.first", column_name=None, entity=table())
    second = AssetMatch(entity_type=Table, fqn="sql.db.dbo.second", column_name=None, entity=table())

    records = [
        record
        for match in (first, second)
        for record in source_obj._asset_patch(match, None, [], [], [tag_label("Purview", "PII")], {})
    ]

    assert len(records) == 1
    assert records[0].left.name == "sql.db.dbo.first"
    assert "409 conflict" in records[0].left.error
    assert source_obj.metadata.patch.call_count == 2
    assert source_obj.report["failed"] == 1
    assert source_obj.report["patched"] == 1


def test_unmatched_asset_is_reported_without_lookup_or_creation():
    source_obj = source()
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.match.side_effect = AssetMappingError("No mapping")
    entity = ClassicEntity.model_validate(
        {"guid": "asset", "typeName": "azure_sql_table", "attributes": {"qualifiedName": "unknown"}}
    )

    records = list(source_obj._enrich_classic_asset(entity))

    assert records == []
    assert source_obj.report["unmatched_assets"] == 1
    assert source_obj.status.filtered == [{"asset": "No mapping"}]
    source_obj.asset_matcher.lookup.assert_not_called()
    source_obj.metadata.create.assert_not_called()


@pytest.mark.parametrize(
    ("overwrite", "existing_description", "expected_description"),
    [
        (False, "Existing description", "Existing description"),
        (True, "Existing description", "Imported description"),
        (False, "", "Imported description"),
    ],
)
def test_existing_governance_fields_are_patched_and_merged(overwrite, existing_description, expected_description):
    source_obj = source(overwrite=overwrite)
    existing_owner = EntityReference(id=uuid4(), type="user", name="existing-owner")
    imported_owner = EntityReference(id=uuid4(), type="user", name="imported-owner")
    existing_expert = EntityReference(id=uuid4(), type="user", name="existing-expert")
    imported_expert = EntityReference(id=uuid4(), type="user", name="imported-expert")
    existing_domain = EntityReference(id=uuid4(), type="domain", name="Existing", fullyQualifiedName="Existing")
    imported_domain = EntityReference(id=uuid4(), type="domain", name="Finance", fullyQualifiedName="Finance")
    existing = DataProduct.model_construct(
        id=uuid4(),
        name=EntityName("Orders"),
        fullyQualifiedName=FullyQualifiedEntityName("Finance.Orders"),
        description=Markdown(existing_description),
        owners=EntityReferenceList(root=[existing_owner]),
        experts=EntityReferenceList(root=[existing_expert]),
        domains=EntityReferenceList(root=[existing_domain]),
        tags=[tag_label("Existing", "Keep")],
        extension=EntityExtension(root={"other": "keep"}),
    )
    source_obj.metadata.get_by_name.return_value = existing
    source_obj.domain_refs = {"domain": imported_domain}
    imported_property = "purview_note"
    request = CreateDataProductRequest(
        name="Orders",
        description="Imported description",
        domains=["Finance"],
        owners=EntityReferenceList(root=[imported_owner]),
        experts=["imported-expert"],
        tags=[tag_label("Purview", "Endorsed")],
        extension={imported_property: "imported"},
    )

    records = list(
        source_obj._write_governance(request, DataProduct, "Finance.Orders", expert_references=[imported_expert])
    )

    assert records == []
    patch = patched(source_obj)
    migrated = patch.new_entity
    assert migrated.description.root == expected_description
    assert {owner.name for owner in migrated.owners.root} == {"existing-owner", "imported-owner"}
    assert {expert.name for expert in migrated.experts.root} == {"existing-expert", "imported-expert"}
    assert {domain.name for domain in migrated.domains.root} == {"Existing", "Finance"}
    assert {label.tagFQN.root for label in migrated.tags} == {"Existing.Keep", "Purview.Endorsed"}
    assert migrated.extension.root == {"other": "keep", imported_property: "imported"}
    paths = patch_paths(patch.original_entity, patch.new_entity)
    assert any(path.startswith("/owners") for path in paths)
    assert any(path.startswith("/experts") for path in paths)
    assert any(path.startswith("/domains") for path in paths)
    assert any(path.startswith("/tags") for path in paths)
    assert any(path.startswith("/extension") for path in paths)


def test_unified_term_synonyms_are_not_duplicated_as_related_terms():
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = None
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_relationships.return_value = iter(
        [
            Relationship(entityId="related", relationshipType="Related"),
            Relationship(entityId="synonym", relationshipType="Synonym"),
            Relationship(entityId="parent", relationshipType="Parent"),
        ]
    )
    source_obj.unified_term_fqns = {
        "term": "Purview Unified - Finance.Term",
        "related": "Purview Unified - Finance.Related",
        "synonym": "Purview Unified - Finance.Synonym",
        "parent": "Purview Unified - Finance.Parent",
    }
    requests = {
        identifier: CreateGlossaryTermRequest(
            name=identifier,
            glossary="Purview Unified - Finance",
            description="Curated",
        )
        for identifier in ("term", "related", "synonym", "parent")
    }
    requests["term"].synonyms = [EntityName("Existing acronym")]

    records = list(
        source_obj._migrate_unified_term_relationships(UnifiedTerm(id="term", name="Term", domain="domain"), requests)
    )

    assert records == []
    (migrated,) = created(source_obj)
    assert migrated.relatedTerms == ["Purview Unified - Finance.Related"]
    assert migrated.synonyms == ["Existing acronym", "synonym"]


def test_data_product_membership_uses_existing_asset_reference_and_bulk_api():
    source_obj = source()
    product = UnifiedDataProduct(id="product", name="Orders", domain="domain")
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_relationships.return_value = iter(
        [Relationship(entityId="unified-asset", relationshipType="Related")]
    )
    source_obj.purview_client.get_unified_asset.return_value = UnifiedAsset.model_validate(
        {
            "id": "unified-asset",
            "name": "orders",
            "source": {"assetId": "classic-asset", "assetType": "azure_sql_table", "fqn": "qn"},
        }
    )
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.match.return_value = AssetMatch(Table, "sql.db.dbo.orders", None)
    source_obj.asset_matcher.lookup.return_value = AssetMatch(Table, "sql.db.dbo.orders", None, table())
    source_obj.metadata.add_assets_to_data_product.return_value = {
        "status": "success",
        "numberOfRowsProcessed": 1,
        "numberOfRowsPassed": 1,
        "numberOfRowsFailed": 0,
    }

    records = list(source_obj._add_product_assets(product, "Finance.Orders"))

    assert records == []
    source_obj.asset_matcher.lookup.assert_called_once()
    assets = source_obj.metadata.add_assets_to_data_product.call_args.kwargs["assets"]
    assert len(assets) == 1
    assert assets[0].fullyQualifiedName == "sql.db.dbo.orders"
    assert source_obj.metadata.add_assets_to_data_product.call_args.kwargs["name"] == "Finance.Orders"


def test_partial_data_product_membership_is_not_counted_as_migrated():
    source_obj = source()
    product = UnifiedDataProduct(id="product", name="Orders", domain="domain")
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_relationships.return_value = iter(
        [Relationship(entityId="unified-asset", relationshipType="Related")]
    )
    source_obj.purview_client.get_unified_asset.return_value = UnifiedAsset.model_validate(
        {
            "id": "unified-asset",
            "name": "orders",
            "source": {"assetId": "classic-asset", "assetType": "azure_sql_table", "fqn": "qn"},
        }
    )
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.match.return_value = AssetMatch(Table, "sql.db.dbo.orders", None)
    source_obj.asset_matcher.lookup.return_value = AssetMatch(Table, "sql.db.dbo.orders", None, table())
    source_obj.metadata.add_assets_to_data_product.return_value = {
        "status": "partialSuccess",
        "numberOfRowsProcessed": 1,
        "numberOfRowsPassed": 0,
        "numberOfRowsFailed": 1,
        "failedRequest": [{"message": "Denied", "status": 403}],
    }

    records = list(source_obj._add_product_assets(product, "Finance.Orders"))

    assert len(records) == 1
    assert "Denied" in records[0].left.error
    assert source_obj.report["failed"] == 1
    assert source_obj.report["data_product_assets"] == 0


def test_pending_membership_is_not_counted_as_completed():
    source_obj = source()
    product = UnifiedDataProduct(id="product", name="Orders", domain="domain")
    result = BulkOperationResult.model_validate(
        {
            "status": "success",
            "numberOfRowsProcessed": 1,
            "numberOfRowsPassed": 1,
            "numberOfRowsPendingApproval": 1,
            "numberOfRowsFailed": 0,
        }
    )

    records = list(
        source_obj._record_membership_result(
            product,
            "Finance.Orders",
            [EntityReference(id=uuid4(), type="table", name="orders")],
            result,
        )
    )

    assert records == []
    assert source_obj.report["data_product_assets"] == 0
    assert source_obj.report["data_product_pending_approval"] == 1
    assert source_obj.status.warnings


def test_mixed_membership_result_counts_completed_pending_and_failed():
    source_obj = source()
    product = UnifiedDataProduct(id="product", name="Orders", domain="domain")
    result = BulkOperationResult.model_validate(
        {
            "status": "partialSuccess",
            "numberOfRowsProcessed": 3,
            "numberOfRowsPassed": 2,
            "numberOfRowsPendingApproval": 1,
            "numberOfRowsFailed": 1,
            "failedRequest": [{"message": "Denied", "status": 403}],
        }
    )
    batch = [EntityReference(id=uuid4(), type="table", name=str(index)) for index in range(3)]

    records = list(source_obj._record_membership_result(product, "Finance.Orders", batch, result))

    assert len(records) == 1
    assert source_obj.report["data_product_assets"] == 1
    assert source_obj.report["data_product_pending_approval"] == 1
    assert source_obj.report["failed"] == 1


def test_data_product_experts_exclude_teams_without_blocking_users():
    source_obj = source()
    team = EntityReference(id=uuid4(), type="team", name="data-team")
    user = EntityReference(id=uuid4(), type="user", name="expert-user")
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [team, user])
    source_obj.domain_fqns = {"domain": "Finance"}
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_relationships.return_value = iter([])
    source_obj.metadata.get_by_name.return_value = None

    records = list(source_obj._migrate_data_product(UnifiedDataProduct(id="product", name="Orders", domain="domain")))

    assert records == []
    request = next(record for record in created(source_obj) if isinstance(record, CreateDataProductRequest))
    assert request.experts == ["expert-user"]
    assert source_obj.status.warnings


def test_classic_term_guid_assignment_applies_glossary_label():
    source_obj = source()
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [])
    source_obj.classic_term_fqns = {"term-1": "Purview Classic - Business.Revenue"}
    source_obj.asset_matcher = MagicMock()
    original = table()
    source_obj.asset_matcher.match.return_value = AssetMatch(Table, original.fullyQualifiedName.root, None)
    source_obj.asset_matcher.lookup.return_value = AssetMatch(Table, original.fullyQualifiedName.root, None, original)
    entity = ClassicEntity.model_validate(
        {
            "guid": "asset",
            "typeName": "azure_sql_table",
            "attributes": {"qualifiedName": "qn"},
            "meanings": [{"termGuid": "term-1", "displayText": "Revenue"}],
        }
    )

    records = list(source_obj._enrich_classic_asset(entity))

    assert records == []
    patch = patched(source_obj)
    assert patch.new_entity.tags[0].tagFQN.root == "Purview Classic - Business.Revenue"


def test_ambiguous_nested_column_patch_fails_closed():
    source_obj = source()
    original = table()
    original.columns[0].children = [
        Column.model_construct(name=ColumnName("id"), dataType="INT"),
        Column.model_construct(name=ColumnName("id"), dataType="INT"),
    ]
    match = AssetMatch(entity_type=Table, fqn=original.fullyQualifiedName.root, column_name="id", entity=original)

    with pytest.raises(AssetMappingError, match="ambiguous"):
        list(source_obj._asset_patch(match, "Curated", [], [], [], {}))


def test_custom_properties_are_defined_once_and_values_are_merged():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))

    first_definitions, first_extension = source_obj._custom_properties(Table, {"Business note": "value"})
    second_definitions, _ = source_obj._custom_properties(Table, {"Business note": "value"})

    assert len(first_definitions) == 1
    assert second_definitions == []
    assert list(first_extension.values()) == ["value"]


def test_existing_term_curation_is_merged_before_patching():
    source_obj = source()
    existing_related = EntityReference(id=uuid4(), type="glossaryTerm", name="Existing")
    imported_related = GlossaryTerm.model_construct(
        id=uuid4(),
        name=EntityName("Imported"),
        fullyQualifiedName=FullyQualifiedEntityName("Business.Imported"),
        displayName=None,
    )
    source_obj.metadata.get_by_name.return_value = imported_related
    existing = GlossaryTerm.model_construct(
        id=uuid4(),
        name=EntityName("Revenue"),
        description=Markdown("Curated"),
        glossary=EntityReference(id=uuid4(), type="glossary", name="Business"),
        synonyms=[EntityName("Existing synonym")],
        references=[TermReference(endpoint="https://example.com/existing")],
        relatedTerms=[TermRelation(term=existing_related)],
        domains=None,
    )
    request = CreateGlossaryTermRequest(
        glossary="Business",
        name="Revenue",
        description="Curated",
        synonyms=["Imported synonym"],
        references=[TermReference(endpoint="https://example.com/imported")],
        relatedTerms=["Business.Imported"],
    )

    destination = source_obj._governance_destination(request, existing, None)

    assert destination.synonyms == ["Existing synonym", "Imported synonym"]
    assert {str(reference.endpoint) for reference in destination.references} == {
        "https://example.com/existing",
        "https://example.com/imported",
    }
    assert {getattr(relation.term.id, "root", relation.term.id) for relation in destination.relatedTerms} == {
        existing_related.id.root,
        imported_related.id,
    }


def test_missing_migrated_domain_reference_fails_closed():
    source_obj = source()
    source_obj.domain_refs = {}

    with pytest.raises(ValueError, match="unavailable"):
        source_obj._domain_references(["Missing"])


def test_unified_source_iteration_emits_governance_without_physical_or_identity_writes():
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = None
    source_obj.identity_resolver = IdentityResolver(source_obj.metadata, 100, source_obj.status.warning)
    source_obj.asset_matcher = MagicMock()
    source_obj.domain_fqns = {}
    source_obj.domain_refs = {}
    source_obj.unified_term_fqns = {}
    source_obj.classic_term_fqns = {}
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_unified_domains.return_value = iter(
        [UnifiedDomain(id="domain", name="Finance", description="Finance data", status="PUBLISHED")]
    )
    source_obj.purview_client.iter_policies.return_value = iter([])
    source_obj.purview_client.iter_unified_terms.return_value = iter(
        [UnifiedTerm(id="term", name="Revenue", domain="domain", description="Recognized revenue")]
    )
    source_obj.purview_client.iter_relationships.return_value = iter([])
    source_obj.purview_client.iter_data_products.return_value = iter([])
    source_obj.purview_client.iter_unified_assets.return_value = iter([])
    source_obj.purview_client.iter_unsupported.return_value = iter([])

    errors = [record.left for record in source_obj._iter() if record.left is not None]

    assert errors == []
    records = created(source_obj)

    assert sum(isinstance(record, CreateDomainRequest) for record in records) == 1
    assert sum(isinstance(record, CreateGlossaryRequest) for record in records) == 1
    assert sum(isinstance(record, CreateGlossaryTermRequest) for record in records) == 1
    assert all(
        type(record).__name__ not in {"CreateTableRequest", "CreateUserRequest", "CreateTeamRequest"}
        for record in records
    )
    assert source_obj.domain_fqns == {"domain": "Finance"}
    assert source_obj.unified_term_fqns == {"term": "Purview Unified - Finance.Revenue"}
    source_obj.metadata.create.assert_not_called()


def test_purview_allowlist_patches_governance_fields_on_data_products():
    original = DataProduct(id=uuid4(), name="Orders", description="Curated")
    destination = original.model_copy(deep=True)
    destination.experts = EntityReferenceList(root=[EntityReference(id=uuid4(), type="user", name="expert")])
    destination.domains = EntityReferenceList(root=[EntityReference(id=uuid4(), type="domain", name="Finance")])

    assert patch_paths(original, destination) == {"/experts", "/domains"}


def test_purview_allowlist_patches_glossary_term_curation():
    original = GlossaryTerm(
        id=uuid4(),
        name="Revenue",
        description="Curated",
        glossary=EntityReference(id=uuid4(), type="glossary", name="Business"),
    )
    destination = original.model_copy(deep=True)
    destination.synonyms = ["Recognized revenue"]
    destination.relatedTerms = [TermRelation(term=EntityReference(id=uuid4(), type="glossaryTerm", name="Sales"))]
    destination.references = [TermReference(endpoint="https://example.com/revenue")]

    assert patch_paths(original, destination) == {"/synonyms", "/relatedTerms", "/references"}


def test_existing_domain_keeps_its_domain_type_and_records_the_purview_type():
    source_obj = source()
    source_obj.domain_fqns = {"domain": "Finance"}
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [])
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    existing = Domain(id=uuid4(), name="Finance", domainType="Consumer-aligned", description="Curated")
    source_obj.metadata.get_by_name.return_value = existing

    records = list(
        source_obj._migrate_unified_domain(UnifiedDomain(id="domain", name="Finance", type="Regulatory"), {})
    )

    assert records == []
    migrated = patched(source_obj).new_entity
    assert migrated.domainType.value == "Consumer-aligned"
    assert list(migrated.extension.root.values()) == ["Regulatory"]


@pytest.mark.parametrize(
    ("entity_type", "absent"),
    [(Domain, {"synonyms", "relatedTerms", "reviewers"}), (Glossary, {"experts", "certification"})],
)
def test_governance_reads_ask_only_for_fields_the_entity_has(entity_type, absent):
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = None

    list(source_obj._write_governance(CreateGlossaryRequest(name="G", description="d"), entity_type, "G"))

    fields = set(source_obj.metadata.get_by_name.call_args.kwargs["fields"])
    assert fields and fields <= set(entity_type.model_fields)
    assert not fields & absent


def product_source(existing=None) -> PurviewSource:
    source_obj = source()
    source_obj.domain_fqns = {"domain": "Finance"}
    source_obj.domain_refs = {}
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [])
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj.metadata.get_by_name.return_value = existing
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_relationships.return_value = iter([])
    return source_obj


def test_data_product_type_and_endorsement_use_native_fields():
    source_obj = product_source()
    product = UnifiedDataProduct(id="p", name="Orders", domain="domain", type="DashboardsOrReports", endorsed=True)

    records = list(source_obj._migrate_data_product(product))

    assert records == []
    (request,) = [record for record in created(source_obj) if isinstance(record, CreateDataProductRequest)]
    assert request.dataProductType.value == "REPORTS"
    assert not request.tags
    assert "Purview data product type" in [
        definition.createCustomPropertyRequest.displayName
        for definition in (call.args[0] for call in source_obj.metadata.create_or_update_custom_property.call_args_list)
    ]
    source_obj.metadata.create_or_update.assert_called_once()


def test_endorsed_data_product_is_certified_unless_already_certified():
    existing = DataProduct(id=uuid4(), name="Orders", description="Curated")
    source_obj = product_source(existing)

    records = list(source_obj._certify(DataProduct, "Finance.Orders"))

    assert records == []
    patch = patched(source_obj)
    assert model_str(patch.new_entity.certification.tagLabel.tagFQN) == "Certification.Gold"
    assert patch_paths(patch.original_entity, patch.new_entity) == {"/certification"}

    already = product_source(patch.new_entity)
    assert list(already._certify(DataProduct, "Finance.Orders")) == []
    already.metadata.patch.assert_not_called()


def test_existing_data_product_type_is_kept_unless_overwriting():
    existing = DataProduct(id=uuid4(), name="Orders", description="Curated", dataProductType="DATASET")
    request = CreateDataProductRequest(
        name="Orders", description="Curated", domains=["Finance"], dataProductType="REPORTS"
    )
    finance = EntityReference(id=uuid4(), type="domain", name="Finance", fullyQualifiedName="Finance")
    kept_source, overwrite_source = source(), source(overwrite=True)
    for source_obj in (kept_source, overwrite_source):
        source_obj.domain_refs = {"domain": finance}
    existing.domains = EntityReferenceList(root=[finance])

    kept = kept_source._governance_destination(request, existing, None)
    overwritten = overwrite_source._governance_destination(request, existing, None)

    assert kept.dataProductType.value == "DATASET"
    assert overwritten.dataProductType.value == "REPORTS"
    assert patch_paths(existing, overwritten) == {"/dataProductType"}


def classic_term(guid: str, **fields) -> ClassicTerm:
    return ClassicTerm.model_validate({"guid": guid, "name": guid.title(), **fields})


def test_classic_relations_keep_their_kind_and_status():
    source_obj = source()
    source_obj.classic_term_fqns = {guid: f"Classic.{guid.title()}" for guid in ("term", "see", "opposite", "kind")}
    terms = {
        guid: GlossaryTerm.model_construct(
            id=uuid4(),
            name=EntityName(guid.title()),
            fullyQualifiedName=FullyQualifiedEntityName(fqn_),
            displayName=None,
        )
        for guid, fqn_ in source_obj.classic_term_fqns.items()
    }
    existing = terms["term"].model_copy(
        update={
            "description": Markdown("d"),
            "owners": None,
            "tags": None,
            "extension": None,
            "domains": None,
            "relatedTerms": [],
            "synonyms": [],
            "references": [],
            "reviewers": None,
            "entityStatus": None,
        }
    )
    by_fqn = {model_str(term.fullyQualifiedName): term for term in terms.values()}
    source_obj.metadata.get_by_name.side_effect = lambda entity, fqn, fields: (
        existing if fqn == "Classic.Term" and "relatedTerms" in fields else by_fqn.get(fqn)
    )
    term = classic_term(
        "term",
        seeAlso=[{"termGuid": "see"}],
        antonyms=[{"termGuid": "opposite"}],
        isA=[{"termGuid": "kind"}],
        status="Alert",
    )
    requests = {"term": CreateGlossaryTermRequest(glossary="Classic", name="Term", description="d")}

    records = list(source_obj._migrate_classic_term_curation(term, requests))

    assert records == []
    (first,) = (call.kwargs["destination"] for call in source_obj.metadata.patch.call_args_list)
    assert {(model_str(relation.term.name), model_str(relation.relationType)) for relation in first.relatedTerms} == {
        ("See", "seeAlso"),
        ("Opposite", "antonym"),
        ("Kind", "subClassOf"),
    }
    # The approval workflow owns term status, so the Purview status is reported rather than patched.
    assert source_obj.report["manual_review"] == 1


def test_glossary_term_experts_land_in_the_experts_property_not_owners():
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = None
    owner = EntityReference(id=uuid4(), type="user", name="steward")
    expert = EntityReference(id=uuid4(), type="user", name="expert")
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([owner], [expert])
    source_obj.domain_fqns = {"domain": "Finance"}
    source_obj.unified_term_fqns = {}
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))

    records = list(
        source_obj._migrate_unified_term(UnifiedTerm(id="term", name="Revenue", domain="domain"), requests={})
    )

    assert records == []
    (request,) = created(source_obj)
    assert [model_str(reference.name) for reference in request.owners.root] == ["steward"]
    assert [item["name"] for item in request.extension.root["purviewExperts"]] == ["expert"]
    assert request.reviewers is None
    (definition,) = source_obj.metadata.create_or_update_custom_property.call_args_list[0].args
    assert definition.createCustomPropertyRequest.name.root == "purviewExperts"


def test_definitions_are_created_through_the_sdk_before_the_patch_that_uses_them():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    calls = []
    source_obj.metadata.create_or_update_custom_property.side_effect = lambda record: calls.append("property")
    source_obj.metadata.patch.side_effect = lambda **kwargs: calls.append("patch")
    match = AssetMatch(entity_type=Table, fqn="sql.db.dbo.orders", column_name=None, entity=table())

    records = list(source_obj._asset_patch(match, None, [], [], [], {"Business note": "value"}))

    assert records == []
    assert calls == ["property", "patch"]
    assert source_obj.report["created"] == 1


def test_tags_are_created_once_per_run_with_their_classification():
    source_obj = source()

    for _ in range(2):
        assert drain(source_obj._tag_labels(["PII"], "Migrated")) == ([], [tag_label("Purview", "PII")])

    assert [model_str(record.name) for record in created(source_obj)] == ["Purview", "PII"]


def test_failed_create_is_reported_for_the_item_and_the_run_continues():
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = None
    source_obj.metadata.create_or_update.side_effect = [RuntimeError("limit reached"), None]
    first = CreateGlossaryRequest(name="First", description="Curated")
    second = CreateGlossaryRequest(name="Second", description="Curated")

    errors = [
        record.left
        for request in (first, second)
        for record in source_obj._write_governance(request, Glossary, model_str(request.name))
    ]

    assert [error.name for error in errors] == ["CreateGlossaryRequest:First"]
    assert "limit reached" in errors[0].error
    assert source_obj.report["failed"] == 1
    assert source_obj.report["created"] == 1


def test_a_dry_run_fails_an_item_on_a_reference_a_real_run_could_not_resolve():
    source_obj = source(dry_run=True)
    source_obj.domain_fqns = {"domain": "Finance"}
    source_obj.unified_term_fqns = {"term": "Glossary.Revenue"}
    existing = GlossaryTerm.model_construct(
        id=uuid4(),
        name=EntityName("Tax"),
        fullyQualifiedName=FullyQualifiedEntityName("Glossary.Tax"),
        description=Markdown("d"),
        displayName=None,
        owners=None,
        tags=None,
        extension=None,
    )
    source_obj.metadata.get_by_name.side_effect = lambda entity, fqn, fields: (
        existing if fqn == "Glossary.Tax" else None
    )

    def write(domain, related):
        request = CreateGlossaryTermRequest(
            glossary="Glossary", name="Tax", description="d", domains=[domain], relatedTerms=[related]
        )
        return list(source_obj._write_governance(request, GlossaryTerm, "Glossary.Tax"))

    assert write("Finance", "Glossary.Revenue") == []
    with pytest.raises(ValueError, match="domain references are unavailable"):
        write("Sales", "Glossary.Revenue")
    with pytest.raises(ValueError, match="Related glossary term was not found"):
        write("Finance", "Glossary.Gone")
    assert source_obj.report["planned_writes"] == 1
    source_obj.metadata.patch.assert_not_called()


def test_dry_run_creates_nothing():
    source_obj = source(dry_run=True)
    source_obj.metadata.get_by_name.return_value = None

    records = list(source_obj._write_governance(CreateGlossaryRequest(name="G", description="d"), Glossary, "G"))
    records += drain(source_obj._tag_labels(["PII"], "Migrated"))[0]

    assert records == []
    source_obj.metadata.create_or_update.assert_not_called()
    assert source_obj.report["planned_writes"] == 2


# Objects beyond core curation: roles, typed attributes, critical data elements, data contracts,
# lineage and data quality rules.


def named_table(name: str, columns=("id", "amount")) -> Table:
    table_fqn = f"sql.db.dbo.{name}"
    return Table.model_construct(
        id=uuid4(),
        name=EntityName(name),
        fullyQualifiedName=FullyQualifiedEntityName(table_fqn),
        displayName=None,
        description=None,
        owners=None,
        experts=[],
        tags=[],
        extension=None,
        columns=[
            Column.model_construct(
                name=ColumnName(column),
                fullyQualifiedName=FullyQualifiedEntityName(f"{table_fqn}.{column}"),
                description=None,
                dataType="INT",
                tags=[],
                children=None,
            )
            for column in columns
        ],
    )


def table_match(entity: Table) -> AssetMatch:
    return AssetMatch(entity_type=Table, fqn=model_str(entity.fullyQualifiedName), column_name=None, entity=entity)


def warnings(source_obj) -> list[str]:
    return [next(iter(item.values())) for item in source_obj.status.warnings]


def test_an_unreachable_plane_is_skipped_with_one_warning_and_the_run_continues():
    source_obj = source()

    def denied():
        raise PurviewApiError("denied", status_code=403)
        yield

    records = list(source_obj._plane("Data quality", denied))

    assert records == []
    assert source_obj._unavailable == {"Data quality"}
    assert source_obj.report["unavailable_planes"] == 1
    assert source_obj._optional_call("Data quality", lambda: 1 / 0, "skipped") == "skipped"


def test_a_failing_plane_is_reported_as_a_failure_not_as_unavailable():
    source_obj = source()

    def broken():
        raise PurviewApiError("boom", status_code=500)
        yield

    (record,) = source_obj._plane("Data quality", broken)

    assert record.left is not None
    assert source_obj._unavailable == set()
    assert source_obj.report["failed"] == 1


def test_stewards_become_domain_experts_and_unknown_roles_are_reported_once():
    source_obj = source()
    steward = EntityReference(id=uuid4(), type="user", name="steward")
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [steward])
    source_obj.domain_fqns = {"domain": "Finance"}
    source_obj.metadata.get_by_name.return_value = None

    roles = {"business-domain-owner": ["o1"], "data-steward": ["s1"], "data-catalog-reader": ["r1"]}
    list(source_obj._migrate_unified_domain(UnifiedDomain(id="domain", name="Finance"), roles))
    source_obj._role_contacts(roles)

    contacts = source_obj.identity_resolver.resolve_roles.call_args.args[0]
    assert [contact.id for contact in contacts["owner"]] == ["o1"]
    assert [contact.id for contact in contacts["expert"]] == ["s1"]
    (request,) = created(source_obj)
    assert request.experts == ["steward"]
    assert source_obj.report["manual_review"] == 1


def test_typed_attributes_create_typed_custom_properties():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj._attribute_types = {"Gov.tier": AttributeType("enum", ("Gold", "Silver"))}

    definitions, extension = source_obj._custom_properties(Table, {"Gov.tier": "Gold", "Gov.note": "free text"})

    by_name = {definition.createCustomPropertyRequest.displayName: definition for definition in definitions}
    tier = by_name["Gov.tier"].createCustomPropertyRequest
    assert tier.customPropertyConfig.config.values == ["Gold", "Silver"]
    assert by_name["Gov.note"].createCustomPropertyRequest.customPropertyConfig is None
    assert sorted(extension.values(), key=str) == [["Gold"], "free text"]


def test_a_value_that_does_not_fit_its_type_falls_back_to_text():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj._attribute_types = {"Gov.tier": AttributeType("enum", ("Gold",))}

    _, extension = source_obj._custom_properties(Table, {"Gov.tier": "Bronze"})

    assert list(extension.values()) == ["Bronze"]
    assert any("does not fit" in message for message in warnings(source_obj))


def cde_source(orders: Table):
    source_obj = source()
    source_obj.domain_fqns = {"domain": "Finance"}
    source_obj.unified_term_fqns = {"term": "Purview Unified - Finance.Revenue"}
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [])
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_relationships.side_effect = lambda collection, identifier, kind: iter(
        [Relationship(entityId="column")] if kind == "DATACOLUMN" else []
    )
    source_obj.purview_client.get_data_column.return_value = DataColumn.model_validate(
        {"id": "column", "name": "amount", "source": {"assetId": "asset"}}
    )
    source_obj.purview_client.get_unified_asset.return_value = UnifiedAsset.model_validate(
        {"id": "asset", "name": "orders", "source": {"assetId": "a", "assetType": "azure_sql_table", "fqn": "x"}}
    )
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.match.return_value = AssetMatch(Table, "sql.db.dbo.orders", None)
    source_obj.asset_matcher.lookup.side_effect = lambda match: AssetMatch(Table, match.fqn, match.column_name, orders)
    return source_obj


def test_critical_data_element_becomes_a_glossary_term_tagged_on_its_columns():
    orders = named_table("orders")
    source_obj = cde_source(orders)
    source_obj.metadata.get_by_name.return_value = None
    element = CriticalDataElement(id="cde", name="Revenue amount", domain="domain", dataType="NUMBER")

    errors = [record.left for record in source_obj._migrate_critical_data_element(element) if record.left]

    assert errors == []
    (term,) = [record for record in created(source_obj) if isinstance(record, CreateGlossaryTermRequest)]
    assert model_str(term.glossary) == "Purview Critical Data Elements - Finance"
    tagged = patched(source_obj).new_entity
    (amount,) = [column for column in tagged.columns if model_str(column.name) == "amount"]
    assert [label.tagFQN.root for label in amount.tags] == ["Purview Critical Data Elements - Finance.Revenue amount"]


def test_glossary_names_with_dots_are_quoted_in_term_fqns():
    source_obj = cde_source(named_table("orders"))
    source_obj.domain_fqns = {"domain": "Finance.Payments"}
    source_obj.metadata.get_by_name.return_value = None
    element = CriticalDataElement(id="cde", name="Amount", domain="domain")

    list(source_obj._migrate_critical_data_element(element))

    (term,) = [record for record in created(source_obj) if isinstance(record, CreateGlossaryTermRequest)]
    assert model_str(term.glossary) == '"Purview Critical Data Elements - Finance.Payments"'
    term_reads = [call.kwargs["fqn"] for call in source_obj.metadata.get_by_name.call_args_list]
    assert '"Purview Critical Data Elements - Finance.Payments".Amount' in term_reads


def test_unresolved_cde_column_is_reported_not_created():
    source_obj = cde_source(named_table("orders"))
    source_obj.asset_matcher.lookup.side_effect = AssetMappingError("not found")

    records = list(source_obj._tag_cde_column(CriticalDataElement(id="c", name="n", domain="domain"), "column", "t"))

    assert records == []
    assert source_obj.report["unmatched_assets"] == 1
    source_obj.metadata.patch.assert_not_called()


def contract_source(existing_contract=None, policies=None):
    source_obj = source()
    product = DataProduct(id=uuid4(), name="Orders", description="d")
    source_obj.metadata.get_by_name.return_value = product
    source_obj.metadata.get_data_contract_by_entity_id.return_value = existing_contract
    source_obj.purview_client = MagicMock()
    if isinstance(policies, Exception):
        source_obj.purview_client.get_data_product_policies.side_effect = policies
    else:
        source_obj.purview_client.get_data_product_policies.return_value = policies or {}
    return source_obj


PRODUCT = UnifiedDataProduct(
    id="p1",
    name="Orders",
    domain="domain",
    termsOfUse=[ExternalLink(name="Usage terms", url="https://example.com/terms")],
)


def test_terms_of_use_and_access_policy_become_the_data_contract():
    source_obj = contract_source(policies={"managerApprovalRequired": True, "approvers": [{"email": "a@example.com"}]})

    assert list(source_obj._migrate_data_contract(PRODUCT, "Finance.Orders")) == []

    (request,) = created(source_obj)
    assert isinstance(request, CreateDataContractRequest)
    assert "[Usage terms](https://example.com/terms)" in request.termsOfUse.root
    assert "Manager approval required: yes" in request.termsOfUse.root
    assert request.security.policies[0].identities == ["a@example.com"]


def test_existing_contract_from_someone_else_is_left_alone():
    other = MagicMock()
    other.name = "customer_contract"
    source_obj = contract_source(existing_contract=other)

    list(source_obj._migrate_data_contract(PRODUCT, "Finance.Orders"))

    source_obj.metadata.create_or_update.assert_not_called()


def test_contract_is_written_from_terms_alone_when_data_access_is_denied():
    source_obj = contract_source(policies=PurviewApiError("denied", status_code=403))

    list(source_obj._migrate_data_contract(PRODUCT, "Finance.Orders"))

    (request,) = created(source_obj)
    assert request.security is None
    assert source_obj._unavailable == {"Data access policies"}


def lineage_source(*tables: Table):
    source_obj = source()
    source_obj._process_types = ({"Process", "adf_copy", "my_etl"}, {"Process", "my_etl"})
    by_fqn = {model_str(entity.fullyQualifiedName): entity for entity in tables}
    source_obj.metadata.get_by_name.side_effect = lambda entity, fqn, fields: by_fqn.get(fqn)
    source_obj.metadata.add_lineage.return_value = {"entity": {}}
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.match.side_effect = lambda kind, qualified_name, guid: AssetMatch(
        Table, f"sql.db.dbo.{qualified_name}", None
    )

    def lookup(match):
        if match.fqn not in by_fqn:
            raise AssetMappingError(f"missing {match.fqn}")
        return AssetMatch(Table, match.fqn, None, by_fqn[match.fqn])

    source_obj.asset_matcher.lookup.side_effect = lookup
    return source_obj


def header(kind: str, name: str) -> dict:
    return {"typeName": kind, "displayText": name, "attributes": {"qualifiedName": name}}


def test_hand_drawn_and_custom_process_lineage_is_added_and_scanner_lineage_skipped():
    orders, ledger, archive = named_table("orders"), named_table("ledger"), named_table("archive")
    source_obj = lineage_source(orders, ledger, archive)
    lineage = {
        "guidEntityMap": {
            "ledger": header("azure_sql_table", "ledger"),
            "etl": header("my_etl", "nightly"),
            "copy": header("adf_copy", "copy"),
            "archive": header("azure_sql_table", "archive"),
            "gone": header("azure_sql_table", "gone"),
        },
        "relations": [
            {
                "fromEntityId": "orders",
                "toEntityId": "ledger",
                "columnMapping": '[{"Source":"amount","Sink":"amount"}]',
            },
            {"fromEntityId": "orders", "toEntityId": "etl"},
            {"fromEntityId": "etl", "toEntityId": "archive"},
            {"fromEntityId": "orders", "toEntityId": "copy"},
            {"fromEntityId": "copy", "toEntityId": "archive"},
            {"fromEntityId": "orders", "toEntityId": "gone"},
        ],
    }

    errors = [record.left for record in source_obj._lineage_from("orders", table_match(orders), lineage) if record.left]

    assert errors == []
    edges = [call.args[0].edge for call in source_obj.metadata.add_lineage.call_args_list]
    assert [(model_str(edge.toEntity.name), edge.lineageDetails.description) for edge in edges] == [
        ("ledger", "Lineage drawn in Microsoft Purview"),
        ("archive", "Through the Microsoft Purview process nightly"),
    ]
    (column_lineage,) = edges[0].lineageDetails.columnsLineage
    assert model_str(column_lineage.toColumn) == "sql.db.dbo.ledger.amount"
    assert source_obj.report["lineage_regenerated_by_connectors"] == 1
    assert source_obj.report["unmatched_lineage"] == 1


def test_lineage_dry_run_writes_nothing():
    orders, ledger = named_table("orders"), named_table("ledger")
    source_obj = lineage_source(orders, ledger)
    source_obj.service_connection.dryRun = True
    lineage = {
        "guidEntityMap": {"ledger": header("azure_sql_table", "ledger")},
        "relations": [{"fromEntityId": "orders", "toEntityId": "ledger"}],
    }

    list(source_obj._lineage_from("orders", table_match(orders), lineage))

    source_obj.metadata.add_lineage.assert_not_called()
    assert source_obj.report["planned_writes"] == 1


def quality_rule(rule_type: str, **properties) -> QualityRule:
    return QualityRule.model_validate(
        {
            "id": "rule-1",
            "name": "Order ids are unique",
            "type": rule_type,
            "status": "Active",
            "typeProperties": properties,
        }
    )


def test_quality_rule_becomes_a_test_case_on_its_column():
    orders = named_table("orders")
    source_obj = lineage_source(orders)

    records = list(
        source_obj._migrate_quality_rule(quality_rule("UniqueCheck", column={"value": "ID"}), table_match(orders))
    )

    assert records == []
    (request,) = created(source_obj)
    assert isinstance(request, CreateTestCaseRequest)
    assert model_str(request.name) == "purview_rule-1"
    assert model_str(request.testDefinition) == "columnValuesToBeUnique"
    assert request.entityLink.root == "<#E::table::sql.db.dbo.orders::columns::id>"


def test_untranslatable_quality_rule_is_reported_for_manual_review():
    orders = named_table("orders")
    source_obj = lineage_source(orders)

    records = list(
        source_obj._migrate_quality_rule(
            quality_rule("CustomTruth", condition="approxDistinctCount({id}) == 10"), table_match(orders)
        )
    )

    assert records == []
    source_obj.metadata.create_or_update.assert_not_called()
    assert source_obj.report["manual_review"] == 1


def test_quality_rules_are_read_for_every_data_product_asset():
    orders = named_table("orders")
    source_obj = lineage_source(orders)
    source_obj._product_assets = [("domain", "product", "asset", table_match(orders))]
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_quality_rules.return_value = iter(
        [quality_rule("NotNull", column={"value": "amount"})]
    )

    records = list(source_obj._migrate_quality_rules())

    assert records == []
    source_obj.purview_client.iter_quality_rules.assert_called_once_with("domain", "product", "asset")
    assert source_obj.report["quality_rules"] == 1
    assert len(created(source_obj)) == 1


def classic_source() -> PurviewSource:
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = None
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [])
    source_obj.purview_client = MagicMock()
    return source_obj


def test_classic_glossary_keeps_categories_as_parent_terms_and_aliases_as_synonyms():
    source_obj = classic_source()
    glossary = ClassicGlossary.model_validate(
        {
            "guid": "g",
            "name": "Business.Terms",
            "terms": [{"termGuid": "revenue"}, {"termGuid": "churn"}],
            "categories": [{"categoryGuid": "child"}, {"categoryGuid": "finance"}],
        }
    )
    categories = {
        "finance": ClassicCategory.model_validate({"guid": "finance", "displayName": "Finance"}),
        "child": ClassicCategory.model_validate(
            {"guid": "child", "displayName": "Sales", "parentCategory": {"categoryGuid": "finance"}}
        ),
    }
    source_obj.purview_client.get_classic_category.side_effect = categories.__getitem__
    source_obj.purview_client.get_classic_term.side_effect = lambda guid: classic_term(
        guid,
        abbreviation="REV" if guid == "revenue" else None,
        nickName="Revenue",
        categories=[{"categoryGuid": "child"}] if guid == "revenue" else [],
        resources=[{"displayName": "Policy", "url": "https://example.com/policy"}],
        longDescription="<p>Money <b>in</b></p>",
    )

    errors = [record.left for record in source_obj._migrate_classic_glossary(glossary) if record.left]

    assert errors == []
    by_name = {model_str(record.name): record for record in created(source_obj)}
    assert model_str(by_name["Purview Classic - Business.Terms"].displayName) == "Business.Terms"
    root = '"Purview Classic - Business.Terms"'
    assert by_name["Category: Finance"].parent is None
    assert model_str(by_name["Category: Sales"].parent) == f"{root}.Category: Finance"
    revenue = by_name["Revenue"]
    assert model_str(revenue.parent) == f"{root}.Category: Finance.Category: Sales"
    assert [model_str(synonym) for synonym in revenue.synonyms] == ["REV"]
    assert model_str(revenue.description) == "Money **in**"
    assert [(reference.name, str(reference.endpoint)) for reference in revenue.references] == [
        ("Policy", "https://example.com/policy")
    ]
    assert by_name["Churn"].parent is None
    assert source_obj.classic_term_fqns == {
        "revenue": f"{root}.Category: Finance.Category: Sales.Revenue",
        "churn": f"{root}.Churn",
    }


def test_one_unreadable_classic_term_or_category_does_not_drop_the_glossary():
    source_obj = classic_source()
    glossary = ClassicGlossary.model_validate(
        {
            "guid": "g",
            "name": "Business",
            "terms": [{"termGuid": "broken"}, {"termGuid": "revenue"}, {"termGuid": "orphan"}],
            "categories": [{"categoryGuid": "missing"}, {"categoryGuid": "child"}],
        }
    )

    def category(guid):
        if guid == "missing":
            raise PurviewApiError("gone", status_code=500)
        return ClassicCategory.model_validate(
            {"guid": guid, "displayName": "Child", "parentCategory": {"categoryGuid": "missing"}}
        )

    def term(guid):
        if guid == "broken":
            raise PurviewApiError("timeout")
        return classic_term(guid, categories=[{"categoryGuid": "child"}] if guid == "orphan" else [])

    source_obj.purview_client.get_classic_category.side_effect = category
    source_obj.purview_client.get_classic_term.side_effect = term

    errors = [record.left.name for record in source_obj._migrate_classic_glossary(glossary) if record.left]

    assert errors == ["Classic category:missing", "Classic term:broken"]
    assert [model_str(record.name) for record in created(source_obj)] == [
        "Purview Classic - Business",
        "Revenue",
        "Orphan",
    ]
    assert source_obj.classic_term_fqns["orphan"] == "Purview Classic - Business.Orphan"
    assert "Parent category was not migrated; category skipped" in warnings(source_obj)
    assert source_obj.report["failed"] == 2
    assert source_obj.report["skipped_orphans"] == 1


def unified_asset_source(orders: Table) -> PurviewSource:
    source_obj = classic_source()
    source_obj.unified_term_fqns = {"term": "Purview Unified - Finance.Revenue"}
    source_obj.domain_fqns = {"domain": "Finance"}
    finance = EntityReference(id=uuid4(), type="domain", name="Finance")
    source_obj.domain_refs = {"domain": finance}
    source_obj.metadata.get_by_name.return_value = orders.model_copy(
        update={"domains": EntityReferenceList(root=[finance])}
    )
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.match.return_value = AssetMatch(Table, "sql.db.dbo.orders", None)
    source_obj.asset_matcher.lookup.side_effect = lambda match: AssetMatch(Table, match.fqn, None, orders)
    source_obj.purview_client.iter_relationships.side_effect = lambda collection, identifier, kind: iter(
        [Relationship(entityId="term"), Relationship(entityId="unknown-term")]
        if kind == "TERM"
        else [Relationship(entityId="domain"), Relationship(entityId="unknown-domain")]
    )
    return source_obj


def unified_asset(**fields) -> UnifiedAsset:
    return UnifiedAsset.model_validate(
        {
            "id": "asset",
            "name": "orders",
            "description": "Curated orders",
            "classifications": ["PII"],
            "source": {"assetId": "a", "assetType": "azure_sql_table", "fqn": "mssql://srv/db/dbo/orders"},
            **fields,
        }
    )


def test_unified_asset_curation_lands_on_the_existing_asset():
    orders = table()
    orders.description = None
    source_obj = unified_asset_source(orders)

    errors = [record.left for record in source_obj._enrich_unified_asset(unified_asset()) if record.left]

    assert errors == []
    destination = patched(source_obj).new_entity
    assert model_str(destination.description) == "Curated orders"
    assert {model_str(label.tagFQN) for label in destination.tags} == {
        "Purview.PII",
        "Purview Unified - Finance.Revenue",
    }
    assert {
        "Glossary term unknown-term was not migrated",
        "Business domain unknown-domain was not migrated",
    } <= set(warnings(source_obj))
    source_obj.asset_matcher.match.assert_called_once_with("azure_sql_table", "mssql://srv/db/dbo/orders", "a")


def test_purview_domains_are_added_to_the_ones_the_asset_already_has():
    orders = table()
    source_obj = unified_asset_source(orders)
    marketing = EntityReference(id=uuid4(), type="domain", name="Marketing")
    source_obj.metadata.get_by_name.return_value = orders.model_copy(
        update={"domains": EntityReferenceList(root=[marketing])}
    )

    errors = [record.left for record in source_obj._enrich_unified_asset(unified_asset()) if record.left]

    assert errors == []
    domain_patch = source_obj.metadata.patch.call_args_list[-1].kwargs
    assert domain_patch["allowed_fields"] is PURVIEW_PATCH_FIELDS
    assert [model_str(reference.name) for reference in domain_patch["destination"].domains.root] == [
        "Marketing",
        "Finance",
    ]
    source_obj.metadata.patch_domain.assert_not_called()


def test_a_column_asset_does_not_move_its_table_into_a_domain():
    orders = table()
    source_obj = unified_asset_source(orders)
    source_obj.metadata.get_by_name.return_value = orders
    source_obj.asset_matcher.lookup.side_effect = lambda match: AssetMatch(Table, match.fqn, "id", orders)

    list(source_obj._enrich_unified_asset(unified_asset()))

    for call in source_obj.metadata.patch.call_args_list:
        assert call.kwargs["destination"].domains == call.kwargs["source"].domains
    assert any("have no column-level target" in message for message in warnings(source_obj))


def test_a_data_product_is_looked_up_by_its_name_not_under_its_domain():
    source_obj = product_source()

    list(source_obj._migrate_data_product(UnifiedDataProduct(id="p", name="Orders", domain="domain", endorsed=True)))

    reads = {call.kwargs["fqn"] for call in source_obj.metadata.get_by_name.call_args_list}
    assert "Orders" in reads
    assert "Finance.Orders" not in reads


def test_same_named_data_products_in_two_domains_are_not_merged():
    source_obj = product_source()
    source_obj.domain_fqns = {"domain": "Finance", "other": "Sales"}

    list(source_obj._migrate_data_product(UnifiedDataProduct(id="p1", name="Orders", domain="domain")))
    second = list(source_obj._migrate_data_product(UnifiedDataProduct(id="p2", name="Orders", domain="other")))

    assert second == []
    assert len([record for record in created(source_obj) if isinstance(record, CreateDataProductRequest)]) == 1
    assert source_obj.report["duplicate_names"] == 1


def test_two_cdes_with_one_name_in_a_domain_are_not_merged():
    source_obj = cde_source(named_table("orders"))
    source_obj.metadata.get_by_name.return_value = None

    list(source_obj._migrate_critical_data_element(CriticalDataElement(id="a", name="Amount", domain="domain")))
    second = list(
        source_obj._migrate_critical_data_element(CriticalDataElement(id="b", name="amount", domain="domain"))
    )

    assert second == []
    assert len([record for record in created(source_obj) if isinstance(record, CreateGlossaryTermRequest)]) == 1
    assert source_obj.report["duplicate_names"] == 1


def test_a_cde_whose_term_was_not_created_tags_no_columns():
    source_obj = cde_source(named_table("orders"))
    source_obj.metadata.get_by_name.return_value = None
    source_obj.metadata.create_or_update.side_effect = RuntimeError("server refused the term")
    element = CriticalDataElement(id="cde", name="Revenue amount", domain="domain")

    errors = [record.left.name for record in source_obj._migrate_critical_data_element(element) if record.left]

    assert errors == ["CreateGlossaryTermRequest:Revenue amount"]
    source_obj.metadata.patch.assert_not_called()
    source_obj.purview_client.get_data_column.assert_not_called()


def test_a_dry_run_counts_status_patches_as_planned_writes():
    source_obj = source(dry_run=True)

    assert list(source_obj._status_patch(DataProduct, "Product", "Approved")) == []

    assert source_obj.report["planned_writes"] == 1
    source_obj.metadata.get_by_name.assert_not_called()


def test_native_description_is_kept_unless_overwriting():
    source_obj = unified_asset_source(table())

    list(source_obj._enrich_unified_asset(unified_asset()))

    assert model_str(patched(source_obj).new_entity.description) == "Native table description"


def test_unified_asset_without_a_source_type_is_unmatched_not_failed():
    source_obj = unified_asset_source(table())

    records = list(source_obj._enrich_unified_asset(unified_asset(source=None, type=None)))

    assert records == []
    assert source_obj.report["unmatched_assets"] == 1
    assert source_obj.report["failed"] == 0
    source_obj.metadata.patch.assert_not_called()


def test_dry_run_does_not_move_assets_into_domains():
    source_obj = unified_asset_source(table())
    source_obj.service_connection.dryRun = True

    list(source_obj._enrich_unified_asset(unified_asset()))

    source_obj.metadata.patch.assert_not_called()
    source_obj.metadata.patch_domain.assert_not_called()


def test_lineage_is_skipped_with_a_warning_when_type_definitions_were_unavailable():
    source_obj = lineage_source(named_table("orders"))
    source_obj._process_types = None
    source_obj.classic_matches = {"orders": table_match(named_table("orders"))}
    source_obj.purview_client = MagicMock()

    assert list(source_obj._migrate_classic_lineage()) == []
    assert "Type definitions were unavailable, so lineage was skipped" in warnings(source_obj)
    source_obj.purview_client.get_lineage.assert_not_called()


def test_one_asset_without_lineage_does_not_stop_the_others():
    orders, ledger = named_table("orders"), named_table("ledger")
    source_obj = lineage_source(orders, ledger)
    source_obj.classic_matches = {"missing": table_match(orders), "orders": table_match(orders)}
    source_obj.purview_client = MagicMock()

    def lineage(guid, through=()):
        if guid == "missing":
            raise PurviewApiError("not found", status_code=404)
        return {
            "guidEntityMap": {"ledger": header("azure_sql_table", "ledger")},
            "relations": [{"fromEntityId": "orders", "toEntityId": "ledger"}],
        }

    source_obj.purview_client.get_lineage.side_effect = lineage

    errors = [record.left for record in source_obj._migrate_classic_lineage() if record.left]

    assert errors == []
    assert source_obj.metadata.add_lineage.call_count == 1
    assert source_obj._unavailable == set()


def test_failed_lineage_write_is_reported_for_that_edge():
    orders, ledger = named_table("orders"), named_table("ledger")
    source_obj = lineage_source(orders, ledger)
    source_obj.metadata.add_lineage.return_value = {"error": "Entity not found"}
    lineage = {
        "guidEntityMap": {"ledger": header("azure_sql_table", "ledger")},
        "relations": [{"fromEntityId": "orders", "toEntityId": "ledger"}],
    }

    errors = [record.left for record in source_obj._lineage_from("orders", table_match(orders), lineage) if record.left]

    assert len(errors) == 1
    assert "Entity not found" in errors[0].error
    assert errors[0].stackTrace.startswith("ValueError: Entity not found")


def test_critical_data_elements_get_one_glossary_per_known_domain():
    orders = named_table("orders")
    source_obj = cde_source(orders)
    source_obj.purview_client.iter_critical_data_elements.return_value = iter(
        [
            CriticalDataElement.model_validate({"id": "a", "name": "Amount", "domain": "domain"}),
            CriticalDataElement.model_validate({"id": "b", "name": "Tax", "domain": "domain"}),
            CriticalDataElement.model_validate({"id": "c", "name": "Stray", "domain": "elsewhere"}),
        ]
    )
    source_obj.metadata.get_by_name.return_value = None

    errors = [record.left for record in source_obj._migrate_critical_data_elements() if record.left]

    assert errors == []
    glossaries = [record for record in created(source_obj) if isinstance(record, CreateGlossaryRequest)]
    assert [model_str(glossary.name) for glossary in glossaries] == ["Purview Critical Data Elements - Finance"]
    terms = [model_str(record.name) for record in created(source_obj) if isinstance(record, CreateGlossaryTermRequest)]
    assert terms == ["Amount", "Tax"]
    assert source_obj.report["critical_data_elements"] == 3
    assert "Critical data element references an unknown business domain" in warnings(source_obj)


def test_a_full_run_survives_failing_and_unreachable_areas():
    source_obj = classic_source()
    source_obj.service_connection.enableClassicCatalog = True
    source_obj.asset_matcher = MagicMock()
    client = source_obj.purview_client
    client.iter_unified_domains.return_value = iter(
        [
            UnifiedDomain(id="domain", name="Finance"),
            UnifiedDomain(id="hidden-child", name="Payments", parentId="hidden"),
        ]
    )
    client.iter_policies.return_value = iter([])
    client.iter_unified_terms.side_effect = PurviewApiError("connection reset")
    client.iter_critical_data_elements.side_effect = PurviewApiError("forbidden", status_code=403)
    client.iter_data_products.return_value = iter(
        [UnifiedDataProduct.model_validate({"id": "p", "name": "Orders", "domain": "hidden-child"})]
    )
    client.get_typedefs.side_effect = PurviewApiError("forbidden", status_code=403)
    client.iter_classic_glossaries.return_value = iter(
        [ClassicGlossary.model_validate({"guid": "g", "name": "Business"})]
    )
    client.iter_classic_entities.side_effect = PurviewApiError("server error", status_code=500)
    client.iter_unified_assets.return_value = iter([])
    client.iter_unsupported.return_value = iter([{"id": "okr"}])

    errors = [record.left.name for record in source_obj._iter() if record.left]

    assert errors == ["Unified glossary", "Data product:Orders", "Classic asset curation"]
    assert [model_str(record.name) for record in created(source_obj)] == ["Finance", "Purview Classic - Business"]
    assert source_obj._unavailable == {"Critical data elements", "Data Map type definitions"}
    assert {
        "Parent business domain was not readable; domain skipped",
        "Type definitions were unavailable, so lineage was skipped",
    } <= set(warnings(source_obj))
    assert source_obj.report["unsupported_objects"] == 1


def test_domain_names_with_a_dot_or_a_quote_do_not_stop_the_glossary_stages():
    source_obj = classic_source()
    client = source_obj.purview_client
    client.iter_unified_domains.return_value = iter(
        [
            UnifiedDomain(id="ops", name="Sales.Ops"),
            UnifiedDomain(id="emea", name="EMEA", parentId="ops"),
            UnifiedDomain(id="quoted", name='The "core" domain'),
            UnifiedDomain(id="under-quoted", name="Child", parentId="quoted"),
        ]
    )
    client.iter_policies.return_value = iter([])
    client.iter_unified_terms.return_value = iter(
        [UnifiedTerm(id="t1", name="Revenue", domain="ops"), UnifiedTerm(id="t2", name="Churn", domain="emea")]
    )
    client.iter_relationships.return_value = iter([])
    client.iter_critical_data_elements.return_value = iter(
        [CriticalDataElement.model_validate({"id": "c", "name": "Amount", "domain": "emea"})]
    )

    errors = [
        record.left
        for stage in (
            source_obj._migrate_unified_domains,
            source_obj._migrate_unified_terms,
            source_obj._migrate_critical_data_elements,
        )
        for record in stage()
        if record.left
    ]

    assert errors == []
    assert source_obj.domain_fqns == {"ops": '"Sales.Ops"', "emea": '"Sales.Ops".EMEA'}
    glossaries = [model_str(record.name) for record in created(source_obj) if isinstance(record, CreateGlossaryRequest)]
    assert glossaries == [
        "Purview Unified - Sales.Ops.EMEA",
        "Purview Unified - Sales.Ops",
        "Purview Critical Data Elements - Sales.Ops.EMEA",
    ]
    assert source_obj.unified_term_fqns["t2"] == '"Purview Unified - Sales.Ops.EMEA".Churn'
    assert source_obj.report["manual_review"] == 1
    assert source_obj.report["skipped_orphans"] == 1


def test_two_domains_whose_glossaries_would_share_a_name_are_not_merged():
    source_obj = classic_source()
    source_obj.domain_fqns = {"dotted": '"Sales.Ops"', "nested": "Sales.Ops"}
    source_obj.purview_client.iter_unified_terms.return_value = iter(
        [UnifiedTerm(id="a", name="Revenue", domain="dotted"), UnifiedTerm(id="b", name="Churn", domain="nested")]
    )
    source_obj.purview_client.iter_relationships.return_value = iter([])

    errors = [record.left for record in source_obj._migrate_unified_terms() if record.left]

    assert errors == []
    glossaries = [model_str(record.name) for record in created(source_obj) if isinstance(record, CreateGlossaryRequest)]
    assert glossaries == ["Purview Unified - Sales.Ops"]
    assert list(source_obj.unified_term_fqns) == ["a"]
    assert source_obj.report["duplicate_names"] == 1
    assert source_obj.report["skipped_orphans"] == 1


def test_terms_whose_domain_or_parent_was_not_migrated_are_skipped_not_failed():
    source_obj = classic_source()
    source_obj.domain_fqns = {"domain": "Finance"}
    source_obj.purview_client.iter_unified_terms.return_value = iter(
        [
            UnifiedTerm(id="kept", name="Revenue", domain="domain"),
            UnifiedTerm(id="stray", name="Stray", domain="unknown"),
            UnifiedTerm(id="child", name="Child", domain="domain", parentId="stray"),
        ]
    )
    source_obj.purview_client.iter_relationships.return_value = iter([])

    errors = [record.left for record in source_obj._migrate_unified_terms() if record.left]

    assert errors == []
    assert list(source_obj.unified_term_fqns) == ["kept"]
    assert source_obj.report["skipped_orphans"] == 2
    assert source_obj.report["unified_terms"] == 3


def test_one_asset_whose_rules_cannot_be_read_does_not_stop_the_others():
    orders, ledger = named_table("orders"), named_table("ledger")
    source_obj = lineage_source(orders, ledger)
    source_obj._product_assets = [
        ("domain", "product", "broken", table_match(orders)),
        ("domain", "product", "ledger", table_match(ledger)),
    ]
    source_obj.purview_client = MagicMock()

    def rules(domain_id, product_id, asset_id):
        if asset_id == "broken":
            raise PurviewApiError("server error", status_code=500)
        return iter([quality_rule("NotNull", column={"value": "amount"})])

    source_obj.purview_client.iter_quality_rules.side_effect = rules

    errors = [record.left.name for record in source_obj._migrate_quality_rules() if record.left]

    assert errors == ["Data quality rules:broken"]
    (request,) = created(source_obj)
    assert request.entityLink.root == "<#E::table::sql.db.dbo.ledger::columns::amount>"


def test_data_quality_denied_once_is_not_asked_again_for_every_asset():
    orders = named_table("orders")
    source_obj = lineage_source(orders)
    source_obj._product_assets = [("d", "p", asset, table_match(orders)) for asset in ("a", "b", "c")]
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_quality_rules.side_effect = PurviewApiError("forbidden", status_code=403)

    assert list(source_obj._plane("Data quality", source_obj._migrate_quality_rules)) == []
    assert source_obj.purview_client.iter_quality_rules.call_count == 1
    assert warnings(source_obj).count("Not available to this Purview identity (HTTP 403); that part was skipped") == 1


def test_remapped_dimension_keeps_the_purview_one_as_a_tag_and_inactive_rules_say_so():
    orders = named_table("orders")
    source_obj = lineage_source(orders)
    rule = quality_rule("Regex", column={"value": "amount"}, pattern="^[0-9]+$")
    rule = rule.model_copy(update={"dimension": "Conformity", "status": "Inactive", "description": "<p>Digits</p>"})

    errors = [record.left for record in source_obj._migrate_quality_rule(rule, table_match(orders)) if record.left]

    assert errors == []
    *definitions, request = created(source_obj)
    assert [model_str(record.name) for record in definitions] == ["Purview", "DQ Conformity"]
    assert model_str(request.dataQualityDimension) == "Validity"
    assert [model_str(label.tagFQN) for label in request.tags] == ["Purview.DQ Conformity"]
    assert model_str(request.description) == "Digits\n\nThe rule was Inactive in Purview when it was migrated."
    assert request.parameterValues[0].value == "^[0-9]+$"


@pytest.mark.parametrize(
    ("match_type", "column", "reason"),
    [
        (Container, "amount", "OpenMetadata tests run on tables"),
        (Table, "missing", "Column missing was not found"),
    ],
)
def test_rules_that_cannot_land_on_a_table_column_go_to_manual_review(match_type, column, reason):
    orders = named_table("orders")
    source_obj = lineage_source(orders)
    match = AssetMatch(entity_type=match_type, fqn="sql.db.dbo.orders", column_name=None, entity=orders)

    records = list(source_obj._migrate_quality_rule(quality_rule("NotNull", column={"value": column}), match))

    assert records == []
    source_obj.metadata.create_or_update.assert_not_called()
    assert source_obj.report["manual_review"] == 1
    assert reason in warnings(source_obj)[0]


def test_one_asset_whose_lineage_read_fails_does_not_stop_the_others():
    orders, ledger = named_table("orders"), named_table("ledger")
    source_obj = lineage_source(orders, ledger)
    source_obj.classic_matches = {"broken": table_match(orders), "orders": table_match(orders)}
    source_obj.purview_client = MagicMock()

    def lineage(guid, through=()):
        if guid == "broken":
            raise PurviewApiError("server error", status_code=500)
        return {
            "guidEntityMap": {"ledger": header("azure_sql_table", "ledger")},
            "relations": [{"fromEntityId": "orders", "toEntityId": "ledger"}],
        }

    source_obj.purview_client.get_lineage.side_effect = lineage

    errors = [record.left.name for record in source_obj._migrate_classic_lineage() if record.left]

    assert errors == ["Lineage:broken"]
    assert source_obj.metadata.add_lineage.call_count == 1


def test_a_property_typed_by_its_first_value_takes_later_values_it_can_hold():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))

    definitions, first = source_obj._custom_properties(Table, {"Cost center": 1234, "Note": "text", "Score": 1.5})
    _, second = source_obj._custom_properties(Table, {"Cost center": "CC-12", "Note": 7, "Score": 2})

    assert len(definitions) == 3
    name = {source_name: custom_property_name(source_name) for source_name in ("Cost center", "Note", "Score")}
    assert first[name["Cost center"]] == 1234
    assert name["Cost center"] not in second
    assert second[name["Note"]] == "7"
    assert second[name["Score"]] == 2
    assert source_obj.report["manual_review"] == 1
    assert "its property holds integer values, not string" in warnings(source_obj)[0]


def test_typed_property_that_cannot_hold_a_mistyped_value_leaves_it_out():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj._attribute_types = {"Gov.reviewed": AttributeType("date-cp")}

    _, first = source_obj._custom_properties(Table, {"Gov.reviewed": 1764892800000})
    _, second = source_obj._custom_properties(Table, {"Gov.reviewed": "last week"})

    assert list(first.values()) == ["2025-12-05"]
    assert second == {}


def test_the_custom_property_cap_skips_attributes_instead_of_failing_the_item(monkeypatch):
    monkeypatch.setattr("metadata.ingestion.source.metadata.purview.writer.MAX_CUSTOM_PROPERTIES", 1)
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))

    definitions, extension = source_obj._custom_properties(Table, {"a": "1", "b": "2"})

    assert len(definitions) == len(extension) == 1
    assert source_obj.report["manual_review"] == 1


def test_dry_run_types_properties_without_defining_them():
    source_obj = source(dry_run=True)

    definitions, extension = source_obj._custom_properties(Table, {"a": 1})
    _, second = source_obj._custom_properties(Table, {"a": "x"})

    assert definitions == []
    assert len(extension) == 1
    assert second == {}


@pytest.mark.parametrize(("overwrite", "expected"), [(False, "Finance (renamed in OpenMetadata)"), (True, "Finance")])
def test_a_display_name_set_in_collate_is_kept_unless_overwriting(overwrite, expected):
    source_obj = source(overwrite=overwrite)
    existing = Domain.model_construct(
        id=uuid4(),
        name=EntityName("Finance"),
        fullyQualifiedName=FullyQualifiedEntityName("Finance"),
        displayName="Finance (renamed in OpenMetadata)",
        description=Markdown("Curated"),
        owners=None,
        experts=None,
        tags=None,
        extension=None,
    )
    source_obj.metadata.get_by_name.return_value = existing
    request = CreateDomainRequest(
        name="Finance", displayName="Finance", description="Purview", domainType="Source-aligned"
    )

    list(source_obj._write_governance(request, Domain, "Finance"))

    calls = source_obj.metadata.patch.call_args_list
    assert (calls[0].kwargs["destination"].displayName if calls else existing.displayName) == expected


def test_a_rerun_with_nothing_new_sends_no_patch():
    source_obj = source()
    owner = EntityReference(id=uuid4(), type="user", name="owner")
    existing = Domain.model_construct(
        id=uuid4(),
        name=EntityName("Finance"),
        fullyQualifiedName=FullyQualifiedEntityName("Finance"),
        displayName="Finance",
        description=Markdown("Curated"),
        owners=EntityReferenceList(root=[owner]),
        experts=None,
        tags=None,
        extension=None,
    )
    source_obj.metadata.get_by_name.return_value = existing
    request = CreateDomainRequest(
        name="Finance",
        displayName="Finance",
        description="Curated",
        domainType="Source-aligned",
        owners=EntityReferenceList(root=[owner]),
    )

    assert list(source_obj._write_governance(request, Domain, "Finance", expert_references=[])) == []
    source_obj.metadata.patch.assert_not_called()
    source_obj.metadata.create_or_update.assert_not_called()


def test_term_references_are_merged_by_url_and_a_missing_related_term_fails_that_term():
    source_obj = source()
    existing = GlossaryTerm.model_construct(
        id=uuid4(),
        name=EntityName("Revenue"),
        synonyms=None,
        references=[TermReference(name="Existing name", endpoint="https://example.com/policy")],
        relatedTerms=None,
        domains=None,
    )
    request = CreateGlossaryTermRequest(
        glossary="Business",
        name="Revenue",
        description="d",
        references=[TermReference(name="Purview name", endpoint="https://example.com/policy")],
    )

    destination = source_obj._governance_destination(request, existing, None)

    assert [(reference.name, str(reference.endpoint)) for reference in destination.references] == [
        ("Existing name", "https://example.com/policy")
    ]
    source_obj.metadata.get_by_name.return_value = None
    with pytest.raises(ValueError, match="Related glossary term was not found"):
        source_obj._governance_destination(request, existing, None, term_relations=[("Business.Gone", "seeAlso")])


@pytest.mark.parametrize(("overwrite", "patched_again"), [(False, False), (True, True)])
def test_a_certification_set_in_collate_is_kept_unless_overwriting(overwrite, patched_again):
    source_obj = source(overwrite=overwrite)
    existing = Table.model_construct(
        id=uuid4(),
        name=EntityName("orders"),
        fullyQualifiedName=FullyQualifiedEntityName("sql.db.dbo.orders"),
        certification=SimpleNamespace(tagLabel="Certification.Bronze"),
    )
    source_obj.metadata.get_by_name.return_value = existing

    list(source_obj._certify(Table, "sql.db.dbo.orders"))

    assert source_obj.metadata.patch.called is patched_again


def test_an_unchanged_or_unknown_status_sends_no_patch():
    source_obj = source()
    term = GlossaryTerm.model_construct(
        id=uuid4(), name=EntityName("t"), fullyQualifiedName=FullyQualifiedEntityName("g.t"), entityStatus="Approved"
    )

    assert list(source_obj._entity_status_patch(term, "Published")) == []
    assert list(source_obj._entity_status_patch(term, "SomethingNew")) == []
    assert list(source_obj._entity_status_patch(term, None)) == []
    source_obj.metadata.patch.assert_not_called()


@pytest.mark.parametrize(
    ("created_this_run", "overwrite", "patched_status"),
    [(False, False, None), (False, True, "Deprecated"), (True, False, "Deprecated")],
)
def test_a_status_someone_already_had_is_kept_unless_overwriting(created_this_run, overwrite, patched_status):
    source_obj = source(overwrite=overwrite)
    domain = Domain.model_construct(
        id=uuid4(),
        name=EntityName("Finance"),
        fullyQualifiedName=FullyQualifiedEntityName("Finance"),
        entityStatus="Approved",
    )
    if created_this_run:
        source_obj._created_governance.add("Finance")

    list(source_obj._entity_status_patch(domain, "Expired"))

    if patched_status is None:
        source_obj.metadata.patch.assert_not_called()
    else:
        assert patched(source_obj).new_entity.entityStatus == patched_status


def test_classic_contacts_without_a_type_are_owners_and_both_shapes_are_combined():
    entity = ClassicEntity.model_validate(
        {
            "guid": "a",
            "typeName": "azure_sql_table",
            "attributes": {"contacts": {"Expert": [{"id": "x"}]}},
            "contact": [{"id": "o"}, {"id": "e", "contactType": "Expert"}],
        }
    )

    contacts = PurviewSource._classic_contacts(entity)

    assert {role: [contact.id for contact in items] for role, items in contacts.items()} == {
        "Expert": ["x"],
        "owner": ["o"],
        "expert": ["e"],
    }


def test_the_column_cache_keeps_only_the_most_recent_tables(monkeypatch):
    monkeypatch.setattr("metadata.ingestion.source.metadata.purview.metadata.MAX_CACHED_TABLES", 2)
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = None

    for table_fqn in ("a", "b", "c", "a"):
        source_obj._table_columns(table_fqn)

    assert len(source_obj._columns) == 2
    assert source_obj.metadata.get_by_name.call_count == 4


def test_a_conflicting_attribute_is_left_out_and_the_rest_are_kept():
    source_obj = source()
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))

    definitions, extension = source_obj._custom_properties(Table, {"Tier": CONFLICTING, "Region": "EU"})

    assert [definition.createCustomPropertyRequest.displayName for definition in definitions] == ["Region"]
    assert list(extension.values()) == ["EU"]
    assert source_obj.report["manual_review"] == 1


def test_a_matched_classic_asset_is_held_for_lineage_without_its_curated_fields():
    source_obj = source()
    original = table()
    original.owners = EntityReferenceList(root=[EntityReference(id=uuid4(), type="user", name="owner")])
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.lookup.return_value = table_match(original)
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [])
    entity = ClassicEntity.model_validate(
        {"guid": "asset", "typeName": "azure_sql_table", "attributes": {"qualifiedName": "q"}}
    )

    list(source_obj._enrich_classic_asset(entity))

    kept = source_obj.classic_matches["asset"].entity
    assert type(kept) is Table
    assert (kept.id, kept.name, kept.fullyQualifiedName) == (original.id, original.name, original.fullyQualifiedName)
    assert kept.owners is None
    assert source_obj._entity_reference(kept).fullyQualifiedName == model_str(original.fullyQualifiedName)


def test_column_lists_are_read_once_per_table():
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = None

    assert source_obj._table_columns("sql.db.dbo.gone") == []
    assert source_obj._table_columns("sql.db.dbo.gone") == []
    assert source_obj.metadata.get_by_name.call_count == 1


def test_a_failed_tag_is_reported_once_and_left_off_the_items_that_carry_it():
    source_obj = source()
    source_obj.metadata.create_or_update.side_effect = [RuntimeError("no permission"), None, None]

    first = drain(source_obj._tag_labels(["PII", "Finance"], "Migrated"))
    second = drain(source_obj._tag_labels(["PII", "Finance"], "Migrated"))

    assert len(first[0]) == 1
    assert first[1] == second[1] == [tag_label("Purview", "Finance")]
    assert second[0] == []
    # The classification and the tag are two writes; PII stopped at the first and is not tried again.
    assert [model_str(record.name) for record in created(source_obj)] == ["Purview", "Purview", "Finance"]


def test_an_asset_whose_tag_failed_still_gets_its_description_and_owners():
    source_obj = source(overwrite=True)
    source_obj.metadata.create_or_update.side_effect = RuntimeError("no permission")
    owner = EntityReference(id=uuid4(), type="user", name="owner")
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([owner], [])
    original = table()
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.lookup.return_value = table_match(original)
    entity = ClassicEntity.model_validate(
        {
            "guid": "asset",
            "typeName": "azure_sql_table",
            "attributes": {"qualifiedName": "qn", "userDescription": "Curated orders"},
            "classifications": [{"typeName": "PII"}],
        }
    )

    errors = [record.left for record in source_obj._enrich_classic_asset(entity) if record.left]

    assert len(errors) == 1
    destination = patched(source_obj).new_entity
    assert model_str(destination.description) == "Curated orders"
    assert destination.owners.root == [owner]
    assert not destination.tags


def drain(generator) -> tuple[list, object]:
    """The records a generator yielded and the value it returned."""
    records = []
    while True:
        try:
            records.append(next(generator))
        except StopIteration as stop:
            return records, stop.value


def lineage_of(*relations, **headers) -> dict:
    return {
        "guidEntityMap": {guid: header(kind, guid) for guid, kind in headers.items()},
        "relations": [
            {"fromEntityId": source_guid, "toEntityId": target, **({"columnMapping": mapping} if mapping else {})}
            for source_guid, target, mapping in relations
        ],
    }


def test_two_paths_to_one_table_become_one_edge_with_all_their_column_lineage():
    orders, archive = named_table("orders"), named_table("archive")
    source_obj = lineage_source(orders, archive)
    lineage = lineage_of(
        ("orders", "archive", '[{"Source":"id","Sink":"id"}]'),
        ("orders", "etl", None),
        ("etl", "archive", None),
        archive="azure_sql_table",
        etl="my_etl",
    )
    lineage["guidEntityMap"]["etl"]["attributes"]["columnMapping"] = '[{"Source":"amount","Sink":"amount"}]'

    errors = [record.left for record in source_obj._lineage_from("orders", table_match(orders), lineage) if record.left]

    assert errors == []
    (call,) = source_obj.metadata.add_lineage.call_args_list
    details = call.args[0].edge.lineageDetails
    assert details.description == "Lineage drawn in Microsoft Purview; Through the Microsoft Purview process etl"
    assert [model_str(column.toColumn) for column in details.columnsLineage] == [
        "sql.db.dbo.archive.id",
        "sql.db.dbo.archive.amount",
    ]


def test_lineage_back_to_the_same_asset_is_not_written():
    orders = named_table("orders")
    source_obj = lineage_source(orders)
    lineage = lineage_of(("orders", "orders", None), ("orders", "etl", None), ("etl", "orders", None), etl="my_etl")
    source_obj.classic_matches = {"other-guid": table_match(orders)}
    lineage["relations"].append({"fromEntityId": "orders", "toEntityId": "other-guid"})

    assert list(source_obj._lineage_from("orders", table_match(orders), lineage)) == []
    source_obj.metadata.add_lineage.assert_not_called()


def test_an_ambiguous_column_drops_only_that_column_pair():
    orders = named_table("orders", columns=("id", "id", "amount"))
    ledger = named_table("ledger")
    source_obj = lineage_source(orders, ledger)
    lineage = lineage_of(
        ("orders", "ledger", '[{"Source":"id","Sink":"id"},{"Source":"amount","Sink":"amount"}]'),
        ledger="azure_sql_table",
    )

    errors = [record.left for record in source_obj._lineage_from("orders", table_match(orders), lineage) if record.left]

    assert errors == []
    (column_lineage,) = source_obj.metadata.add_lineage.call_args.args[0].edge.lineageDetails.columnsLineage
    assert model_str(column_lineage.toColumn) == "sql.db.dbo.ledger.amount"
    assert any("ambiguous" in warning for warning in warnings(source_obj))


def test_an_edge_openmetadata_already_holds_keeps_its_details_and_gains_purviews_columns():
    orders, ledger = named_table("orders"), named_table("ledger")
    source_obj = lineage_source(orders, ledger)
    sdk = OpenMetadata.__new__(OpenMetadata)
    sdk.client = MagicMock()
    sdk.client.get.return_value = {
        "edge": {
            "source": "ViewLineage",
            "sqlQuery": "create view ledger as select id from orders",
            "columnsLineage": [{"fromColumns": ["sql.db.dbo.orders.id"], "toColumn": "sql.db.dbo.ledger.id"}],
        }
    }
    source_obj.metadata.add_lineage = sdk.add_lineage
    lineage = lineage_of(("orders", "ledger", '[{"Source":"amount","Sink":"amount"}]'), ledger="azure_sql_table")

    errors = [record.left for record in source_obj._lineage_from("orders", table_match(orders), lineage) if record.left]

    assert errors == []
    sdk.client.put.assert_not_called()
    operations = json.loads(sdk.client.patch.call_args.kwargs["data"])
    assert {operation["path"].split("/")[1] for operation in operations} == {"columnsLineage"}
    assert {operation["value"]["toColumn"] for operation in operations if operation["op"] == "add"} == {
        "sql.db.dbo.ledger.amount"
    }
    assert source_obj.report["lineage_edges_added"] == 1


@pytest.mark.parametrize("mapping", ["not json", "[]", '{"Source":"a"}', '[{"Source":"gone","Sink":"amount"}]'])
def test_unusable_column_mappings_still_write_the_table_edge(mapping):
    orders, ledger = named_table("orders"), named_table("ledger")
    source_obj = lineage_source(orders, ledger)
    lineage = lineage_of(("orders", "ledger", mapping), ledger="azure_sql_table")

    errors = [record.left for record in source_obj._lineage_from("orders", table_match(orders), lineage) if record.left]

    assert errors == []
    assert source_obj.metadata.add_lineage.call_args.args[0].edge.lineageDetails.columnsLineage is None


def test_lineage_to_a_non_table_asset_has_no_column_lineage():
    orders = named_table("orders")
    source_obj = lineage_source(orders)
    dashboard = Dashboard.model_construct(
        id=uuid4(), name=EntityName("sales"), fullyQualifiedName=FullyQualifiedEntityName("bi.sales"), displayName=None
    )
    source_obj.classic_matches = {"dash": AssetMatch(Dashboard, "bi.sales", None, dashboard)}
    lineage = lineage_of(("orders", "dash", '[{"Source":"id","Sink":"id"}]'), dash="powerbi_dashboard")

    list(source_obj._lineage_from("orders", table_match(orders), lineage))

    edge = source_obj.metadata.add_lineage.call_args.args[0].edge
    assert model_str(edge.toEntity.fullyQualifiedName) == "bi.sales"
    assert edge.lineageDetails.columnsLineage is None


def membership_source(*tables: Table) -> PurviewSource:
    source_obj = product_source()
    by_id = {model_str(entity.name): entity for entity in tables}
    source_obj.purview_client.get_unified_asset.side_effect = lambda identifier: UnifiedAsset.model_validate(
        {"id": identifier, "name": identifier, "source": {"assetType": "azure_sql_table", "fqn": identifier}}
    )
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.match.side_effect = lambda kind, qualified_name, identifier: AssetMatch(
        Table, qualified_name, None
    )
    source_obj.asset_matcher.lookup.side_effect = lambda match: AssetMatch(
        Table, match.fqn, None, by_id[match.fqn.split("#")[0]]
    )
    source_obj.metadata.add_assets_to_data_product.return_value = {"status": "success", "numberOfRowsPassed": 1}
    return source_obj


def test_an_asset_listed_twice_in_a_product_is_added_once():
    orders = named_table("orders")
    source_obj = membership_source(orders)
    source_obj.purview_client.iter_relationships.return_value = iter(
        [Relationship(entityId="orders"), Relationship(entityId="orders#again")]
    )

    list(source_obj._add_product_assets(UnifiedDataProduct(id="p", name="Orders", domain="domain"), "Finance.Orders"))

    assert len(source_obj.metadata.add_assets_to_data_product.call_args.kwargs["assets"]) == 1
    assert len(source_obj._product_assets) == 1


def test_a_failed_membership_batch_does_not_stop_the_next(monkeypatch):
    tables = [named_table(f"t{index}") for index in range(150)]
    source_obj = membership_source(*tables)
    source_obj.purview_client.iter_relationships.return_value = iter(
        [Relationship(entityId=f"t{index}") for index in range(150)]
    )
    source_obj.metadata.add_assets_to_data_product.side_effect = [
        RuntimeError("timeout"),
        {"status": "success", "numberOfRowsPassed": 50},
    ]

    errors = [
        record.left.name
        for record in source_obj._add_product_assets(
            UnifiedDataProduct(id="p", name="Orders", domain="domain"), "Finance.Orders"
        )
        if record.left
    ]

    assert errors == ["Data product assets:Finance.Orders:0"]
    assert source_obj.report["data_product_assets"] == 50
    assert source_obj.report["failed"] == 100


def test_a_data_contract_failure_does_not_keep_assets_out_of_the_product():
    orders = named_table("orders")
    source_obj = membership_source(orders)
    source_obj.purview_client.iter_relationships.side_effect = lambda collection, identifier, kind: iter(
        [Relationship(entityId="orders")]
    )
    source_obj.purview_client.get_data_product_policies.return_value = {"managerApprovalRequired": True}
    source_obj.metadata.get_by_name.side_effect = [None, RuntimeError("contract lookup failed")]

    errors = [
        record.left.name
        for record in source_obj._migrate_data_product(
            UnifiedDataProduct(id="p", name="Orders", domain="domain", endorsed=False)
        )
        if record.left
    ]

    assert errors == ["Data contract:Orders"]
    source_obj.metadata.add_assets_to_data_product.assert_called_once()


def test_a_product_in_an_unmigrated_domain_fails_with_its_reason():
    source_obj = product_source()

    with pytest.raises(ValueError, match="unknown domain elsewhere"):
        list(source_obj._migrate_data_product(UnifiedDataProduct(id="p", name="Orders", domain="elsewhere")))
    source_obj.metadata.create_or_update.assert_not_called()


def test_a_contract_written_by_this_migration_is_updated_on_rerun():
    source_obj = contract_source(
        existing_contract=SimpleNamespace(name=EntityName("purview_p1")), policies={"dataCopyPermitted": False}
    )

    list(source_obj._migrate_data_contract(PRODUCT, "Finance.Orders"))

    (request,) = created(source_obj)
    assert isinstance(request, CreateDataContractRequest)
    assert "- Copying the data is permitted: no" in model_str(request.termsOfUse)


def test_a_product_with_no_terms_or_policy_gets_no_contract():
    source_obj = contract_source(policies={})

    product = UnifiedDataProduct(id="p2", name="Bare", domain="domain")

    assert list(source_obj._migrate_data_contract(product, "Finance.Bare")) == []
    source_obj.metadata.create_or_update.assert_not_called()


def test_one_unreadable_cde_column_does_not_stop_the_others():
    orders = named_table("orders")
    source_obj = cde_source(orders)
    source_obj.metadata.get_by_name.return_value = None
    source_obj.purview_client.iter_relationships.side_effect = lambda collection, identifier, kind: iter(
        [Relationship(entityId="broken"), Relationship(entityId="column")] if kind == "DATACOLUMN" else []
    )
    good = source_obj.purview_client.get_data_column.return_value
    source_obj.purview_client.get_data_column.side_effect = lambda identifier: (
        (_ for _ in ()).throw(PurviewApiError("server error", status_code=500)) if identifier == "broken" else good
    )

    errors = [
        record.left.name
        for record in source_obj._migrate_critical_data_element(
            CriticalDataElement(id="cde", name="Revenue amount", domain="domain")
        )
        if record.left
    ]

    assert errors == ["Critical data element column:Revenue amount:broken"]
    source_obj.metadata.patch.assert_called_once()


def test_a_cde_column_without_a_source_asset_is_unmatched():
    orders = named_table("orders")
    source_obj = cde_source(orders)
    source_obj.purview_client.get_data_column.return_value = DataColumn.model_validate({"id": "c", "name": "amount"})

    assert list(source_obj._tag_cde_column(CriticalDataElement(id="cde", name="x", domain="domain"), "c", "g.x")) == []
    assert source_obj.report["unmatched_assets"] == 1


def test_unified_terms_that_would_share_a_collate_name_keep_the_first_and_report_the_rest():
    source_obj = classic_source()
    source_obj.domain_fqns = {"finance": "Finance", "sales": "Sales"}
    source_obj.purview_client.iter_unified_terms.return_value = iter(
        [
            UnifiedTerm(id="a", name="Revenue", domain="finance"),
            UnifiedTerm(id="b", name="REVENUE", domain="finance"),
            UnifiedTerm(id="b-child", name="Net", domain="finance", parentId="b"),
            UnifiedTerm(id="c", name="Revenue", domain="sales"),
        ]
    )
    source_obj.purview_client.iter_relationships.return_value = iter([])

    errors = [record.left for record in source_obj._migrate_unified_terms() if record.left]

    assert errors == []
    assert source_obj.unified_term_fqns == {
        "a": "Purview Unified - Finance.Revenue",
        "c": "Purview Unified - Sales.Revenue",
    }
    assert source_obj.report["duplicate_names"] == 1
    assert source_obj.report["skipped_orphans"] == 1
    terms = [model_str(record.name) for record in created(source_obj) if isinstance(record, CreateGlossaryTermRequest)]
    assert terms == ["Revenue", "Revenue"]


def test_classic_terms_and_categories_that_collide_are_reported_not_overwritten():
    source_obj = classic_source()
    glossary = ClassicGlossary.model_validate(
        {
            "guid": "g",
            "name": "Business",
            "terms": [{"termGuid": "t1"}, {"termGuid": "t2"}, {"termGuid": "t3"}, {"termGuid": "t4"}],
            "categories": [{"categoryGuid": "c1"}, {"categoryGuid": "c2"}],
        }
    )
    source_obj.purview_client.get_classic_category.side_effect = lambda guid: ClassicCategory.model_validate(
        {"guid": guid, "displayName": "Finance"}
    )
    names = {"t1": "Revenue", "t2": "revenue", "t3": "Revenue", "t4": "Margin"}
    homes = {"t3": [{"categoryGuid": "c1"}], "t4": [{"categoryGuid": "c2"}]}
    source_obj.purview_client.get_classic_term.side_effect = lambda guid: ClassicTerm.model_validate(
        {"guid": guid, "name": names[guid], "categories": homes.get(guid, [])}
    )

    errors = [record.left for record in source_obj._migrate_classic_glossary(glossary) if record.left]

    assert errors == []
    assert source_obj.classic_term_fqns == {
        "t1": "Purview Classic - Business.Revenue",
        "t3": "Purview Classic - Business.Category: Finance.Revenue",
        "t4": "Purview Classic - Business.Margin",
    }
    assert source_obj.report["duplicate_names"] == 2


def test_classic_aliases_that_repeat_the_name_or_each_other_become_one_synonym():
    source_obj = classic_source()
    glossary = ClassicGlossary.model_validate({"guid": "g", "name": "Business", "terms": [{"termGuid": "t"}]})
    source_obj.purview_client.get_classic_term.return_value = ClassicTerm.model_validate(
        {"guid": "t", "name": "Revenue", "abbreviation": "REV", "nickName": "REV"}
    )

    list(source_obj._migrate_classic_glossary(glossary))

    (term,) = [record for record in created(source_obj) if isinstance(record, CreateGlossaryTermRequest)]
    assert [model_str(synonym) for synonym in term.synonyms] == ["REV"]


def test_classic_term_with_a_term_template_is_migrated_with_its_contacts():
    """A term's `attributes` holds term-template values, not Atlas attributes carrying contacts."""
    source_obj = classic_source()
    glossary = ClassicGlossary.model_validate({"guid": "g", "name": "Business", "terms": [{"termGuid": "t"}]})
    source_obj.purview_client.get_classic_term.return_value = ClassicTerm.model_validate(
        {
            "guid": "t",
            "name": "Gross Revenue",
            "attributes": {"Finance_Term": {"SourceSystem": "Azure SQL"}},
            "contacts": {"Owner": [{"id": "owner-id"}]},
        }
    )

    errors = [record.left for record in source_obj._migrate_classic_glossary(glossary) if record.left]

    assert errors == []
    assert source_obj.classic_term_fqns == {"t": "Purview Classic - Business.Gross Revenue"}
    assert source_obj._classic_contacts(source_obj.purview_client.get_classic_term.return_value) == {
        "Owner": [Contact(id="owner-id")]
    }


def test_an_empty_classic_glossary_is_still_migrated():
    source_obj = classic_source()

    list(source_obj._migrate_classic_glossary(ClassicGlossary.model_validate({"guid": "g", "name": "Empty"})))

    assert [model_str(record.name) for record in created(source_obj)] == ["Purview Classic - Empty"]
    source_obj.purview_client.get_classic_term.assert_not_called()


def test_term_names_with_dots_and_quotes_keep_a_valid_fqn():
    source_obj = classic_source()
    source_obj.domain_fqns = {"domain": "Finance"}

    list(source_obj._migrate_unified_term(UnifiedTerm(id="t", name="U.S. Revenue", domain="domain"), requests={}))

    assert source_obj.unified_term_fqns["t"] == 'Purview Unified - Finance."U.S. Revenue"'
    assert fqn.split(source_obj.unified_term_fqns["t"]) == ["Purview Unified - Finance", '"U.S. Revenue"']


def test_a_rerun_can_claim_the_same_names_again():
    source_obj = classic_source()
    source_obj.domain_fqns = {"domain": "Finance"}
    term = UnifiedTerm(id="t", name="Revenue", domain="domain")

    list(source_obj._migrate_unified_term(term, requests={}))
    source_obj._init_run_state()
    source_obj.domain_fqns = {"domain": "Finance"}
    list(source_obj._migrate_unified_term(term, requests={}))

    assert source_obj.report["duplicate_names"] == 0


def test_term_assignments_in_a_real_bulk_read_become_glossary_labels():
    """Purview returns assignments under relationshipAttributes.meanings, not at the top of the entity."""
    source_obj = source()
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [])
    source_obj.classic_term_fqns = {real_payloads.TERM_GUID: "Purview Classic - Glossary.Customer"}
    source_obj.asset_matcher = MagicMock()
    original = table()
    source_obj.asset_matcher.match.return_value = AssetMatch(Table, original.fullyQualifiedName.root, None)
    source_obj.asset_matcher.lookup.return_value = AssetMatch(Table, original.fullyQualifiedName.root, None, original)
    entity = ClassicEntity.model_validate(real_payloads.TABLE_BULK["entities"][0])

    records = list(source_obj._enrich_classic_asset(entity))

    assert records == []
    assert [label.tagFQN.root for label in patched(source_obj).new_entity.tags] == [
        "Purview Classic - Glossary.Customer"
    ]
    assert warnings(source_obj) == []


def glossary_term_with_status(status) -> GlossaryTerm:
    return GlossaryTerm.model_construct(
        id=uuid4(),
        name=EntityName("Revenue"),
        fullyQualifiedName=FullyQualifiedEntityName("Purview Classic - Glossary.Revenue"),
        entityStatus=status,
    )


def test_glossary_term_status_is_reported_for_review_not_patched():
    """OpenMetadata's glossary approval workflow owns a term's lifecycle and rejects a direct status patch."""
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = glossary_term_with_status("Approved")

    records = list(source_obj._status_patch(GlossaryTerm, "Purview Classic - Glossary.Revenue", "Draft"))

    assert records == []
    source_obj.metadata.patch.assert_not_called()
    assert source_obj.report["manual_review"] == 1
    assert source_obj.report["failed"] == 0
    assert any("Draft" in warning and "approval workflow" in warning for warning in warnings(source_obj))


@pytest.mark.parametrize("status", ["Approved", EntityStatus.Approved])
def test_glossary_term_already_in_the_purview_status_needs_no_review(status):
    """The server returns the status as an enum; a plain string must compare the same way."""
    source_obj = source()
    source_obj.metadata.get_by_name.return_value = glossary_term_with_status(status)

    assert list(source_obj._status_patch(GlossaryTerm, "Purview Classic - Glossary.Customer", "Approved")) == []
    assert source_obj.report["manual_review"] == 0
    assert warnings(source_obj) == []


def test_lineage_is_read_through_the_registered_process_types():
    orders = named_table("orders")
    source_obj = lineage_source(orders)
    source_obj.classic_matches = {"orders": table_match(orders)}
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.get_lineage.return_value = {"guidEntityMap": {}, "relations": []}

    list(source_obj._migrate_classic_lineage())

    source_obj.purview_client.get_lineage.assert_called_once_with("orders", through={"Process", "my_etl"})


# Include switches: each one leaves out its kind of metadata and nothing else.

ASSET_CURATION = {
    "includeDescriptions": lambda entity: entity.description is not None,
    "includeOwners": lambda entity: bool(entity.owners and entity.owners.root),
    "includeTags": lambda entity: any(label.tagFQN.root.startswith("Purview.") for label in entity.tags or []),
    "includeGlossaries": lambda entity: any(
        label.tagFQN.root.startswith("Purview Classic") for label in entity.tags or []
    ),
    "includeCustomProperties": lambda entity: bool(entity.extension),
}


@pytest.mark.parametrize("switched_off", [None, *ASSET_CURATION])
def test_classic_asset_curation_leaves_out_only_the_switched_off_metadata(switched_off):
    source_obj = source(**({switched_off: False} if switched_off else {}))
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj.identity_resolver = MagicMock()
    owner = EntityReference(id=uuid4(), type="user", name="owner")
    source_obj.identity_resolver.resolve_roles.return_value = ([owner], [])
    source_obj.classic_term_fqns = {"term-1": "Purview Classic - Business.Revenue"}
    original = table()
    original.description = None
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.match.return_value = AssetMatch(Table, original.fullyQualifiedName.root, None)
    source_obj.asset_matcher.lookup.return_value = AssetMatch(Table, original.fullyQualifiedName.root, None, original)
    entity = ClassicEntity.model_validate(
        {
            "guid": "asset",
            "typeName": "azure_sql_table",
            "attributes": {
                "qualifiedName": "qn",
                "userDescription": "Curated in Purview",
                "customAttributes": {"Retention days": "365"},
            },
            "contacts": {"Owner": [{"id": "entra-user"}]},
            "classifications": [{"typeName": "MICROSOFT.PERSONAL.EMAIL"}],
            "meanings": [{"termGuid": "term-1", "displayText": "Revenue"}],
        }
    )

    errors = [record.left for record in source_obj._enrich_classic_asset(entity) if record.left]

    assert errors == []
    destination = patched(source_obj).new_entity
    assert {name: present(destination) for name, present in ASSET_CURATION.items()} == {
        name: name != switched_off for name in ASSET_CURATION
    }
    assert source_obj.identity_resolver.resolve_roles.called is (switched_off != "includeOwners")


def test_unified_asset_skips_term_lookups_and_tags_that_are_switched_off():
    source_obj = source(includeTags=False, includeGlossaries=False, includeDescriptions=False)
    source_obj.identity_resolver = MagicMock()
    source_obj.identity_resolver.resolve_roles.return_value = ([], [])
    source_obj.purview_client = MagicMock()
    source_obj.purview_client.iter_relationships.return_value = iter([])
    original = table()
    original.description = None
    source_obj.asset_matcher = MagicMock()
    source_obj.asset_matcher.lookup.return_value = AssetMatch(Table, original.fullyQualifiedName.root, None, original)
    asset = UnifiedAsset.model_validate(
        {
            "id": "asset",
            "name": "orders",
            "description": "Curated",
            "classifications": ["PII"],
            "source": {"assetId": "classic-asset", "assetType": "azure_sql_table", "fqn": "qn"},
        }
    )

    errors = [record.left for record in source_obj._enrich_unified_asset(asset) if record.left]

    assert errors == []
    source_obj.metadata.patch.assert_not_called()
    assert [call.args[2] for call in source_obj.purview_client.iter_relationships.call_args_list] == ["DOMAIN"]


@pytest.mark.parametrize("switched_off", INCLUDE_SWITCHES)
def test_governance_objects_drop_owners_and_custom_properties_only_when_switched_off(switched_off):
    source_obj = source(**{switched_off: False})
    source_obj.metadata.get_property_type_ref.return_value = PropertyType(EntityReference(id=uuid4(), type="type"))
    source_obj.identity_resolver = MagicMock()
    owner = EntityReference(id=uuid4(), type="user", name="owner")
    source_obj.identity_resolver.resolve_roles.return_value = ([owner], [])

    owners, _ = source_obj._resolve_roles({"Owner": []}, "term")
    _, extension = source_obj._custom_properties(GlossaryTerm, {"Business note": "value"})

    assert bool(owners) is (switched_off != "includeOwners")
    assert bool(extension) is (switched_off != "includeCustomProperties")


RUN_AREAS = (
    "_migrate_unified_domains",
    "_migrate_unified_terms",
    "_migrate_critical_data_elements",
    "_migrate_data_products",
    "_load_type_definitions",
    "_migrate_classic_glossaries",
    "_enrich_classic_assets",
    "_migrate_classic_lineage",
    "_enrich_unified_assets",
    "_migrate_quality_rules",
    "_report_unsupported",
)


@pytest.mark.parametrize(
    ("switched_off", "skipped"),
    [
        (None, set()),
        ("includeGlossaries", {"_migrate_unified_terms", "_migrate_classic_glossaries"}),
        ("includeLineage", {"_migrate_classic_lineage"}),
    ],
)
def test_switched_off_areas_are_not_read_from_purview(switched_off, skipped):
    source_obj = source(**({switched_off: False} if switched_off else {}))
    source_obj.service_connection.enableClassicCatalog = True
    ran: list[str] = []
    for area in RUN_AREAS:
        setattr(source_obj, area, lambda area=area: ran.append(area) or iter([]))

    errors = [record.left for record in source_obj._iter() if record.left]

    assert errors == []
    assert set(RUN_AREAS) - set(ran) == skipped
