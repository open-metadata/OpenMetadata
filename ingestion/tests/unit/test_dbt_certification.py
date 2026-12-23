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
dbt meta.openmetadata.certification lands on exactly one table and is not overridden by tags of
the declared certification's classification in the model's ordinary tags (#35322)
"""

from unittest.mock import patch

import pytest

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.glossaryTerm import GlossaryTerm
from metadata.generated.schema.type.tagLabel import LabelType, State, TagLabel, TagSource
from metadata.ingestion.ometa.utils import model_str
from metadata.utils import fqn

from . import test_dbt as dbt_cases  # noqa: TID252

MODEL_KEY = dbt_cases.TestDbtSourceIdentifiers.MODEL_KEY
MODEL_FQN = dbt_cases.TestDbtSourceIdentifiers.MODEL_FQN
PHYSICAL_FQN = dbt_cases.TestDbtSourceIdentifiers.PHYSICAL_FQN
# catalogMapping is what sends the lookup to any service once the configured one misses
CATALOG_MAPPING = {"RAW_DB": "WH_DB"}
MAPPED_MODEL_FQN = "trino_svc.WH_DB.RAW.stg_orders"
OTHER_SERVICE_MODEL_FQN = "other_svc.WH_DB.RAW.stg_orders"
THIRD_SERVICE_MODEL_FQN = "third_svc.WH_DB.RAW.stg_orders"
OTHER_DATABASE_MODEL_FQN = "trino_svc.OTHER_DB.RAW.stg_orders"
UNKNOWN_TAG = "Missing"
DBT_METADATA = "metadata.ingestion.source.database.dbt.metadata"


def _label(tag_fqn, source=TagSource.Classification):
    return TagLabel(tagFQN=tag_fqn, labelType=LabelType.Automated, state=State.Suggested, source=source)


def _known_tag(*_args, tag_name, classification_name=None, tag_type=None, **_kwargs):
    if tag_type is GlossaryTerm:
        return _label(tag_name, TagSource.Glossary)
    return (
        None
        if tag_name == UNKNOWN_TAG
        else _label(fqn.build(None, Tag, classification_name=classification_name, tag_name=tag_name))
    )


def _payload(certification="Certification.Gold", meta_tags=None, model_tags=None, glossary=None, database="RAW_DB"):
    payload = dbt_cases.TestDbtSourceIdentifiers._payload()
    model = payload["nodes"][MODEL_KEY]
    openmetadata = {key: value for key, value in (("tags", meta_tags), ("glossary", glossary)) if value}
    if certification:
        openmetadata["certification"] = certification
    model["meta"] = {"openmetadata": openmetadata}
    model["tags"] = model_tags
    model["database"] = database
    return payload


def _run(*table_fqns, payload, catalog_mapping=None):
    source = dbt_cases.TestDbtSourceIdentifiers._source(*table_fqns, catalog_mapping=catalog_mapping)
    source.metadata.get_settings_by_name.side_effect = PermissionError("System settings require admin")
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


def _model_tags(links, table_fqn=MODEL_FQN):
    return [model_str(tag.tagFQN) for tag in links[table_fqn].datamodel.tags]


def _certification_warnings(source):
    return [str(warning) for warning in source.status.warnings if "certification" in str(warning).lower()]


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
        assert len(_certification_warnings(source)) == 1

    def test_certification_is_patched_when_a_reference_without_database_matches_once(self):
        source, _ = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(database=None))

        assert _certification_patches(source) == [(MODEL_FQN, "Certification.Gold")]

    @pytest.mark.parametrize("tables", [(MODEL_FQN, OTHER_DATABASE_MODEL_FQN), (OTHER_DATABASE_MODEL_FQN, MODEL_FQN)])
    def test_certification_is_skipped_when_a_reference_without_database_matches_twice(self, tables):
        source, _ = _run(PHYSICAL_FQN, *tables, payload=_payload(database=None))

        assert _certification_patches(source) == []
        assert len(_certification_warnings(source)) == 1

    def test_certification_is_skipped_when_the_uniqueness_search_fails(self):
        source = dbt_cases.TestDbtSourceIdentifiers._source(PHYSICAL_FQN, MODEL_FQN)
        table = next(iter(source.metadata.es_search_from_fqn(fqn_search_string=MODEL_FQN)))
        source.metadata.es_search_from_fqn.side_effect = None
        source.metadata.es_search_from_fqn.return_value = None

        assert source._is_only_table_with_its_name(table, database_name=None, schema_name="RAW") is False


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

        assert _model_tags(links) == ["dbtTags.pii"]
        assert _certification_patches(source) == [(MODEL_FQN, "Certification.Gold")]

    def test_certification_tags_are_dropped_when_the_declared_certification_is_not_applied(self):
        source, links = _run(
            PHYSICAL_FQN,
            MODEL_FQN,
            payload=_payload(certification=f"Certification.{UNKNOWN_TAG}", meta_tags=["Certification.Bronze"]),
        )

        assert _model_tags(links) == []
        assert _certification_patches(source) == []

    def test_certification_tags_are_kept_when_no_certification_is_declared(self):
        source, links = _run(
            PHYSICAL_FQN, MODEL_FQN, payload=_payload(certification=None, meta_tags=["Certification.Bronze"])
        )

        assert _model_tags(links) == ["Certification.Bronze"]
        assert _certification_patches(source) == []

    @pytest.mark.parametrize("declared", ["Gold", "Certification..Gold", '"Certification.Gold'])
    def test_an_unqualified_or_malformed_declaration_keeps_ordinary_tags(self, declared):
        source, links = _run(
            PHYSICAL_FQN,
            MODEL_FQN,
            payload=_payload(certification=declared, meta_tags=["Certification.Bronze", "Quality.Silver"]),
        )

        assert _model_tags(links) == ["Certification.Bronze", "Quality.Silver"]
        assert _certification_patches(source) == []
        assert len(_certification_warnings(source)) == 1

    def test_a_glossary_term_named_like_the_classification_is_kept(self):
        _, links = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(glossary=["Certification.Customer"]))

        assert _model_tags(links) == ["Certification.Customer"]

    @pytest.mark.parametrize(
        ("declared", "competing", "canonical"),
        [
            ("Tier.Tier1", "Tier.Tier2", "Tier.Tier1"),
            ('"Tier".Tier1', "Tier.Tier2", "Tier.Tier1"),
            ('"Custom.Tier".Tier1', '"Custom.Tier".Tier2', '"Custom.Tier".Tier1'),
        ],
    )
    def test_only_tags_of_the_declared_certification_classification_are_dropped(self, declared, competing, canonical):
        source, links = _run(
            PHYSICAL_FQN,
            MODEL_FQN,
            payload=_payload(certification=declared, meta_tags=["Certification.Bronze", competing]),
        )

        assert _model_tags(links) == ["Certification.Bronze"]
        assert _certification_patches(source) == [(MODEL_FQN, canonical)]


class TestDbtCertificationValue:
    @pytest.mark.parametrize("declared", ["Certification.Gold", "Quality.Gold", "Tier.Tier1"])
    def test_the_full_tag_name_is_looked_up_as_written(self, declared):
        source, _ = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(certification=declared))

        assert _certification_patches(source) == [(MODEL_FQN, declared)]

    @pytest.mark.parametrize("declared", ["Gold", f"Certification.{UNKNOWN_TAG}"])
    def test_a_tag_that_is_not_found_is_skipped_with_one_warning_naming_tag_and_table(self, declared):
        source, _ = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(certification=declared))

        assert _certification_patches(source) == []
        warnings = _certification_warnings(source)
        assert len(warnings) == 1
        assert declared in warnings[0]
        assert MODEL_FQN in warnings[0]

    def test_a_removed_certification_does_not_clear_the_stored_one(self):
        source, _ = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload(certification=None))

        assert source.metadata.patch.call_args_list == []

    def test_the_placeholder_dates_are_epoch_milliseconds(self):
        source, _ = _run(PHYSICAL_FQN, MODEL_FQN, payload=_payload())

        certification = source.metadata.patch.call_args.kwargs["destination"].certification
        applied, expiry = certification.appliedDate.root, certification.expiryDate.root
        assert applied > 10**12
        assert 85 <= (expiry - applied) / 86_400_000 <= 93
