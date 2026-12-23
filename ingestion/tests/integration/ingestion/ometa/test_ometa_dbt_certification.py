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
"""
A dbt model's meta.openmetadata.certification is the badge the table shows after the whole dbt
run, even when the same model still lists another Certification tag in meta.openmetadata.tags (#35322)
"""

import json
from pathlib import Path
from unittest.mock import patch

import pytest

from ingestion.tests.integration.integration_base import get_create_entity
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Table
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.dbt.metadata import DbtSource
from metadata.ingestion.source.database.dbt.models import DbtFiles
from metadata.utils import fqn

from .conftest import _safe_delete  # noqa: TID252

MANIFEST = Path(__file__).parents[3] / "unit" / "resources" / "datasets" / "manifest_source_identifier.json"
MODEL_KEY = "model.jaffle_shop.orders"


@pytest.fixture
def dbt_table(metadata, database_service):
    database = metadata.create_or_update(
        data=get_create_entity(entity=Database, reference=database_service.fullyQualifiedName)
    )
    try:
        schema = metadata.create_or_update(
            data=get_create_entity(entity=DatabaseSchema, reference=database.fullyQualifiedName)
        )
        yield metadata.create_or_update(data=get_create_entity(entity=Table, reference=schema.fullyQualifiedName))
    finally:
        _safe_delete(metadata, entity=Database, entity_id=database.id, recursive=True, hard_delete=True)


def _manifest_for(table, meta_tags):
    _, database, schema, name = fqn.split(model_str(table.fullyQualifiedName))
    with MANIFEST.open(encoding="utf-8") as manifest_file:
        payload = json.load(manifest_file)
    model = payload["nodes"][MODEL_KEY]
    model.update(database=database, schema=schema, alias=name, tags=None)
    model["meta"] = {"openmetadata": {"certification": "Certification.Gold", "tags": meta_tags}}
    return payload


def _run_dbt(metadata, table, meta_tags):
    """Every dbt step that writes the table: the certification patch, then the data model write."""
    source = DbtSource.create(
        {
            "type": "dbt",
            "serviceName": fqn.split(model_str(table.fullyQualifiedName))[0],
            "sourceConfig": {
                "config": {
                    "type": "DBT",
                    "dbtConfigSource": {"dbtConfigType": "local", "dbtManifestFilePath": "/dbt/manifest.json"},
                }
            },
        },
        metadata,
    )
    source.context.get().dbt_file = DbtFiles(dbt_manifest=_manifest_for(table, meta_tags))
    objects = next(source.get_dbt_objects())

    # The search index lags behind the table the fixture just created, so resolve by name instead
    def _by_name(database, schema, name, **_kwargs):
        service = fqn.split(model_str(table.fullyQualifiedName))[0]
        return metadata.get_by_name(
            entity=Table, fqn=fqn._build(service, database, schema, name), fields=["sourceHash", "certification"]
        )

    with patch.object(source, "_resolve_table", side_effect=_by_name):
        links = [either.right for either in source.yield_data_models(objects) if either.right]
    assert [model_str(link.table_entity.fullyQualifiedName) for link in links] == [model_str(table.fullyQualifiedName)]
    for link in links:
        metadata.ingest_table_data_model(table=link.table_entity, data_model=link.datamodel)
    return metadata.get_by_name(entity=Table, fqn=table.fullyQualifiedName, fields=["certification", "tags"])


@pytest.mark.parametrize(
    "meta_tags",
    [["Certification.Bronze"], ["Certification.Gold"], ["Certification.Bronze", "Certification.Gold"]],
)
def test_declared_certification_is_the_badge_after_the_dbt_run(metadata, dbt_table, meta_tags):
    first_run = _run_dbt(metadata, dbt_table, meta_tags)

    assert model_str(first_run.certification.tagLabel.tagFQN) == "Certification.Gold"
    assert not any(model_str(tag.tagFQN).startswith("Certification.") for tag in first_run.tags or [])

    second_run = _run_dbt(metadata, dbt_table, meta_tags)

    assert model_str(second_run.certification.tagLabel.tagFQN) == "Certification.Gold"
    assert second_run.certification.expiryDate == first_run.certification.expiryDate
