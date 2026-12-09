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
dbt meta.openmetadata.certification lands on exactly one table and is not overridden by
Certification.* entries in the model's ordinary tags (#35322)
"""

from unittest.mock import patch

import pytest

from metadata.generated.schema.type.tagLabel import LabelType, State, TagLabel, TagSource
from metadata.ingestion.ometa.utils import model_str

from . import test_dbt as dbt_cases  # noqa: TID252

MODEL_KEY = dbt_cases.TestDbtSourceIdentifiers.MODEL_KEY
MODEL_FQN = dbt_cases.TestDbtSourceIdentifiers.MODEL_FQN
PHYSICAL_FQN = dbt_cases.TestDbtSourceIdentifiers.PHYSICAL_FQN
# catalogMapping is what sends the lookup to any service once the configured one misses
CATALOG_MAPPING = {"RAW_DB": "WH_DB"}
MAPPED_MODEL_FQN = "trino_svc.WH_DB.RAW.stg_orders"
OTHER_SERVICE_MODEL_FQN = "other_svc.WH_DB.RAW.stg_orders"
THIRD_SERVICE_MODEL_FQN = "third_svc.WH_DB.RAW.stg_orders"
DBT_METADATA = "metadata.ingestion.source.database.dbt.metadata"


def _label(tag_fqn):
    return TagLabel(
        tagFQN=tag_fqn,
        labelType=LabelType.Automated,
        state=State.Suggested,
        source=TagSource.Classification,
    )


def _known_tag(*_args, tag_name, classification_name, **_kwargs):
    return _label(f"{classification_name}.{tag_name}")


def _payload(certification="Certification.Gold", meta_tags=None, model_tags=None):
    payload = dbt_cases.TestDbtSourceIdentifiers._payload()
    model = payload["nodes"][MODEL_KEY]
    openmetadata = {"tags": meta_tags} if meta_tags else {}
    if certification:
        openmetadata["certification"] = certification
    model["meta"] = {"openmetadata": openmetadata}
    model["tags"] = model_tags
    return payload


def _run(*table_fqns, payload, catalog_mapping=None):
    source = dbt_cases.TestDbtSourceIdentifiers._source(*table_fqns, catalog_mapping=catalog_mapping)
    with (
        patch(f"{DBT_METADATA}.get_tag_label", side_effect=_known_tag),
        patch("metadata.utils.tag_utils.get_tag_label", side_effect=_known_tag),
    ):
        objects = dbt_cases.TestDbtSourceIdentifiers._objects(source, payload)
        links = dbt_cases.TestDbtSourceIdentifiers._links(source, objects)
    return source, links


def _certification_patches(source):
    return [
        (
            model_str(call.kwargs["source"].fullyQualifiedName),
            model_str(call.kwargs["destination"].certification.tagLabel.tagFQN),
        )
        for call in source.metadata.patch.call_args_list
        if call.kwargs["destination"].certification is not None
    ]


class TestDbtCertificationTarget:
    def test_certification_is_patched_on_the_table_in_the_configured_service(self):
        source, _ = _run(
            PHYSICAL_FQN,
            MAPPED_MODEL_FQN,
            OTHER_SERVICE_MODEL_FQN,
            payload=_payload(),
            catalog_mapping=CATALOG_MAPPING,
        )

        assert _certification_patches(source) == [(MAPPED_MODEL_FQN, "Certification.Gold")]

    def test_certification_is_patched_on_a_single_match_in_another_service(self):
        source, _ = _run(PHYSICAL_FQN, OTHER_SERVICE_MODEL_FQN, payload=_payload(), catalog_mapping=CATALOG_MAPPING)

        assert _certification_patches(source) == [(OTHER_SERVICE_MODEL_FQN, "Certification.Gold")]

    def test_certification_is_skipped_when_two_other_services_match(self):
        source, _ = _run(
            PHYSICAL_FQN,
            OTHER_SERVICE_MODEL_FQN,
            THIRD_SERVICE_MODEL_FQN,
            payload=_payload(),
            catalog_mapping=CATALOG_MAPPING,
        )

        assert _certification_patches(source) == []
        assert any("certification" in str(warning).lower() for warning in source.status.warnings)


class TestDbtCertificationWinsOverOrdinaryTags:
    @pytest.mark.parametrize(
        "meta_tags",
        [
            ["Certification.Bronze"],
            ["Certification.Gold"],
            ["Certification.Bronze", "Certification.Gold"],
        ],
    )
    def test_certification_tags_are_dropped_from_the_data_model_when_certification_is_declared(self, meta_tags):
        source, links = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(meta_tags=meta_tags, model_tags=["pii"]))

        assert [model_str(tag.tagFQN) for tag in links[MODEL_FQN].datamodel.tags] == ["dbtTags.pii"]
        assert _certification_patches(source) == [(MODEL_FQN, "Certification.Gold")]

    def test_certification_tags_are_kept_when_no_certification_is_declared(self):
        source, links = _run(
            PHYSICAL_FQN, MODEL_FQN, payload=_payload(certification=None, meta_tags=["Certification.Bronze"])
        )

        assert [model_str(tag.tagFQN) for tag in links[MODEL_FQN].datamodel.tags] == ["Certification.Bronze"]
        assert _certification_patches(source) == []


class TestDbtCertificationValue:
    @pytest.mark.parametrize("declared", ["Gold", "Certification.Gold"])
    def test_a_name_with_or_without_the_classification_is_accepted(self, declared):
        source, _ = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(certification=declared))

        assert _certification_patches(source) == [(MODEL_FQN, "Certification.Gold")]

    @pytest.mark.parametrize("declared", ["Tier.Gold", "Tier.Tier1", "PII.Gold"])
    def test_a_tag_of_another_classification_is_not_applied(self, declared):
        source, _ = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(certification=declared))

        assert _certification_patches(source) == []

    def test_a_removed_certification_does_not_clear_the_stored_one(self):
        source, _ = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(certification=None))

        assert source.metadata.patch.call_args_list == []
