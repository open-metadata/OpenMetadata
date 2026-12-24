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
"""
Unit tests for ClassificationRunManager.
"""

import logging
from unittest.mock import Mock, create_autospec

import pytest

from metadata.generated.schema.entity.classification.classification import (
    Classification,
    ConflictResolution,
)
from metadata.generated.schema.entity.classification.tag import Tag
from metadata.ingestion.api.status import Status
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.pii.classification_manager import ClassificationManager


class TestClassificationRunManager:
    """Tests for ClassificationRunManager."""

    @pytest.fixture
    def metadata(self) -> Mock:
        mock = create_autospec(OpenMetadata, instance=True, spec_set=True)

        return mock  # noqa: RET504

    def test_get_enabled_classifications(
        self,
        metadata,
        pii_classification: Classification,
        general_classification: Classification,
        disabled_classification: Classification,
    ):
        """Test fetching enabled classifications."""
        metadata.list_all_entities.return_value = [
            pii_classification,
            general_classification,
            disabled_classification,
        ]

        manager = ClassificationManager(metadata)
        enabled = manager.get_enabled_classifications()

        # Should return only enabled classifications (PII and General)
        assert len(enabled) == 2
        classification_names = [c.name.root for c in enabled]
        assert "PII" in classification_names
        assert "General" in classification_names
        assert "Disabled" not in classification_names

        # Verify configs are populated correctly
        pii_config = next(c.autoClassificationConfig for c in enabled if c.name.root == "PII")
        assert pii_config.minimumConfidence == 0.7
        assert pii_config.conflictResolution == ConflictResolution.highest_confidence
        assert pii_config.enabled is True

    def test_get_enabled_classifications_with_filter(
        self,
        metadata,
        pii_classification: Classification,
        general_classification: Classification,
    ):
        """Test fetching enabled classifications with name filter."""
        metadata.list_all_entities.return_value = [
            pii_classification,
            general_classification,
        ]

        manager = ClassificationManager(metadata)
        enabled = manager.get_enabled_classifications(filter_names=["PII"])

        # Should return only PII
        assert len(enabled) == 1
        assert enabled[0].name.root == "PII"

    def test_get_enabled_classifications_caching(self, metadata, pii_classification: Classification):
        """Test that classifications are cached."""
        metadata.list_all_entities.return_value = [pii_classification]

        manager = ClassificationManager(metadata)

        # First call
        enabled1 = manager.get_enabled_classifications()
        # Second call
        enabled2 = manager.get_enabled_classifications()

        # Should only call API once
        assert metadata.list_all_entities.call_count == 1
        assert enabled1 == enabled2

    def test_get_enabled_tags(
        self,
        metadata,
        pii_classification: Classification,
        email_tag_pii: Tag,
        phone_tag_pii: Tag,
        disabled_tag: Tag,
        tag_without_recognizers: Tag,
    ):
        """Test fetching enabled tags with recognizers."""
        metadata.list_all_entities.return_value = [
            email_tag_pii,
            phone_tag_pii,
            disabled_tag,
            tag_without_recognizers,
        ]

        manager = ClassificationManager(metadata)
        tags = manager.get_enabled_tags(classifications=[pii_classification])

        # Should return only enabled tags with recognizers
        assert len(tags) == 2
        tag_names = [t.name.root for t in tags]
        assert "Email" in tag_names
        assert "Phone" in tag_names
        assert "DisabledTag" not in tag_names
        assert "NoRecognizers" not in tag_names

    def test_get_enabled_tags_multiple_classifications(
        self,
        metadata,
        pii_classification: Classification,
        general_classification: Classification,
        email_tag_pii: Tag,
        credit_card_tag_general: Tag,
    ):
        """Test fetching tags from multiple classifications."""

        def list_entities_side_effect(
            entity, fields, params, skip_on_failure=False, on_skip=None, log_skipped_entities=True
        ):
            if params.get("parent") == "PII":
                return [email_tag_pii]
            elif params.get("parent") == "General":  # noqa: RET505
                return [credit_card_tag_general]
            return []

        metadata.list_all_entities.side_effect = list_entities_side_effect

        manager = ClassificationManager(metadata)
        tags = manager.get_enabled_tags(classifications=[pii_classification, general_classification])

        # Should return tags from both classifications
        assert len(tags) == 2
        tag_fqns = {t.fullyQualifiedName for t in tags}
        assert "PII.Email" in tag_fqns
        assert "General.CreditCard" in tag_fqns

    def test_get_enabled_tags_caching(self, metadata, pii_classification: Classification, email_tag_pii: Tag):
        """Test that tags are cached."""
        metadata.list_all_entities.return_value = [email_tag_pii]

        manager = ClassificationManager(metadata)

        # First call
        tags1 = manager.get_enabled_tags(classifications=[pii_classification])
        # Second call
        tags2 = manager.get_enabled_tags(classifications=[pii_classification])

        # Should only call API once
        assert metadata.list_all_entities.call_count == 1
        assert tags1 == tags2

    def test_clear_cache(self, metadata, pii_classification: Classification, email_tag_pii: Tag):
        """Test clearing the cache."""
        metadata.list_all_entities.return_value = [pii_classification]

        manager = ClassificationManager(metadata)

        # First call
        manager.get_enabled_classifications()
        assert metadata.list_all_entities.call_count == 1

        # Clear cache
        manager.clear_cache()

        # Second call should hit API again
        manager.get_enabled_classifications()
        assert metadata.list_all_entities.call_count == 2

    def test_get_enabled_classifications_api_error(self, metadata):
        """Test handling of API errors."""
        metadata.list_all_entities.side_effect = Exception("API Error")

        manager = ClassificationManager(metadata)
        enabled = manager.get_enabled_classifications()

        # Should return empty list on error
        assert enabled == []

    def test_get_enabled_tags_api_error(self, metadata, pii_classification: Classification):
        """Test handling of API errors when fetching tags."""
        metadata.list_all_entities.side_effect = Exception("API Error")

        manager = ClassificationManager(metadata)
        tags = manager.get_enabled_tags(classifications=[pii_classification])

        # Should return empty list on error
        assert tags == []


@pytest.mark.parametrize("bad_first", [True, False])
def test_malformed_classification_preserves_enabled_selection(
    pii_classification, general_classification, disabled_classification, bad_first
):
    invalid = pii_classification.model_dump(mode="json", exclude_none=True)
    invalid.pop("description")
    valid = pii_classification.model_dump(mode="json", exclude_none=True)
    selected = [invalid, valid] if bad_first else [valid, invalid]
    sdk = object.__new__(OpenMetadata)
    sdk.client = Mock()
    sdk._use_raw_data = False
    sdk.client.get.side_effect = [
        {"data": selected, "paging": {"total": 4, "after": "next"}},
        {
            "data": [
                general_classification.model_dump(mode="json", exclude_none=True),
                disabled_classification.model_dump(mode="json", exclude_none=True),
            ],
            "paging": {"total": 4},
        },
    ]

    status = Status()
    enabled = ClassificationManager(sdk, status=status).get_enabled_classifications(["PII", "Disabled"])

    assert [classification.name.root for classification in enabled] == ["PII"]
    assert status.warnings == [
        {"PII": "Could not load classification PII for auto-classification. Review its definition."}
    ]


def test_invalid_middle_page_preserves_later_tags_and_other_classification(
    pii_classification, general_classification, email_tag_pii, phone_tag_pii, credit_card_tag_general, caplog
):
    invalid = email_tag_pii.model_dump(mode="json", exclude_none=True)
    invalid["name"] = "SPI"
    invalid["fullyQualifiedName"] = "PII.SPI"
    invalid["recognizers"][0]["recognizerConfig"].pop("supportedLanguage")
    invalid["recognizers"][0]["recognizerConfig"]["patterns"][0]["regex"] = "PRIVATE_PATTERN_MARKER"
    invalid["autoClassificationPriority"] = "PRIVATE_VALUE_MARKER"
    sdk = object.__new__(OpenMetadata)
    sdk.client = Mock()
    sdk._use_raw_data = False
    sdk.client.get.side_effect = [
        {
            "data": [email_tag_pii.model_dump(mode="json", exclude_none=True), invalid],
            "paging": {"total": 4, "after": "middle"},
        },
        {"data": [invalid], "paging": {"total": 4, "after": "last"}},
        {"data": [phone_tag_pii.model_dump(mode="json", exclude_none=True)], "paging": {"total": 4}},
        {"data": [credit_card_tag_general.model_dump(mode="json", exclude_none=True)], "paging": {"total": 1}},
    ]

    status = Status()
    with caplog.at_level("DEBUG", logger="metadata.OMetaAPI"):
        tags = ClassificationManager(sdk, status=status).get_enabled_tags([pii_classification, general_classification])

    assert [tag.fullyQualifiedName for tag in tags] == ["PII.Email", "PII.Phone", "General.CreditCard"]
    message = "Could not load auto-classification tag PII.SPI. Review its definition."
    assert status.warnings == [{"PII.SPI": message}]
    assert caplog.messages.count(message) == 1
    assert "PRIVATE_PATTERN_MARKER" not in caplog.text
    assert "PRIVATE_VALUE_MARKER" not in caplog.text
    assert "PRIVATE_PATTERN_MARKER" not in str(status.warnings)
    assert "PRIVATE_VALUE_MARKER" not in str(status.warnings)


@pytest.mark.parametrize(
    ("fields", "warning"),
    [
        ({}, False),
        ({"autoClassificationConfig": None}, False),
        ({"autoClassificationConfig": {"enabled": None}}, False),
        ({"autoClassificationConfig": {"enabled": "off"}}, False),
        ({"autoClassificationConfig": {"enabled": True}, "name": "Other"}, False),
        ({"autoClassificationConfig": {"enabled": "unknown"}, "name": "Other"}, False),
        ({"autoClassificationConfig": []}, True),
        ({"autoClassificationConfig": {"enabled": "unknown"}}, True),
        ({"autoClassificationConfig": {"enabled": True}, "name": ["Other"]}, True),
    ],
)
def test_skipped_classification_warns_only_if_relevant(fields, warning):
    sdk = object.__new__(OpenMetadata)
    sdk._use_raw_data = False
    sdk.client = Mock()
    sdk.client.get.return_value = {"data": [{"name": "PII", **fields}], "paging": {"total": 1}}
    status = Status()

    assert ClassificationManager(sdk, status=status).get_enabled_classifications(["PII"]) == []
    assert len(status.warnings) == int(warning)


@pytest.mark.parametrize(
    ("fields", "label"),
    [
        ({}, None),
        ({"autoClassificationEnabled": None}, None),
        ({"autoClassificationEnabled": "no"}, None),
        ({"autoClassificationEnabled": "unknown", "fullyQualifiedName": "Other.SPI"}, None),
        ({"autoClassificationEnabled": True, "fullyQualifiedName": '"Other.SPI'}, '"Private.Data".SPI'),
        ({"autoClassificationEnabled": True, "fullyQualifiedName": '"Private.Data"."S.PI"'}, '"Private.Data"."S.PI"'),
        ({"autoClassificationEnabled": True, "name": "S\nPI\u202e"}, "unknown tag"),
    ],
)
def test_tag_skip_warnings_use_quoted_names_and_preserve_parent_query(pii_classification, fields, label, caplog):
    parent = pii_classification.model_dump(mode="json")
    parent.update(name="Private.Data", fullyQualifiedName='"Private.Data"')
    classification = Classification.model_validate(parent)
    sdk = object.__new__(OpenMetadata)
    sdk._use_raw_data = False
    sdk.client = Mock()
    sdk.client.get.side_effect = [
        {"data": [], "paging": {"total": 1, "after": "next"}},
        {"data": [{"name": "SPI", **fields}], "paging": {"total": 1}},
    ]
    status = Status()

    assert ClassificationManager(sdk, status=status).get_enabled_tags([classification]) == []
    assert [call.kwargs["data"] for call in sdk.client.get.call_args_list] == [
        {"parent": "Private.Data"},
        {"parent": "Private.Data"},
    ]
    if label is None:
        assert status.warnings == []
    else:
        warning = status.warnings[0]
        assert list(warning) == [label]
        warning_messages = [record.getMessage() for record in caplog.records if record.levelno >= logging.WARNING]
        assert warning_messages == list(warning.values())
        assert len(status.warnings) == 1
        assert "\u202e" not in str(warning) + caplog.text
        assert all("\n" not in message for message in caplog.messages)


def test_non_object_rows_warn_individually_and_preserve_tag_candidates(
    pii_classification, email_tag_pii, phone_tag_pii
):
    sdk = object.__new__(OpenMetadata)
    sdk._use_raw_data = False
    sdk.client = Mock()
    sdk.client.get.return_value = {
        "data": [
            email_tag_pii.model_dump(mode="json"),
            None,
            "PRIVATE_VALUE_MARKER",
            phone_tag_pii.model_dump(mode="json"),
        ],
        "paging": {"total": 4},
    }
    status = Status()

    tags = ClassificationManager(sdk, status=status).get_enabled_tags([pii_classification])
    assert [tag.fullyQualifiedName for tag in tags] == ["PII.Email", "PII.Phone"]
    assert [list(warning) for warning in status.warnings] == [["unknown tag"], ["unknown tag"]]


def test_skip_display_removes_controls_without_merging_identities(pii_classification, caplog):
    sdk = object.__new__(OpenMetadata)
    sdk._use_raw_data = False
    sdk.client = Mock()
    sdk.client.get.return_value = {
        "data": [{"name": name, "autoClassificationEnabled": True} for name in ("SPI\u202e", "SPI", "SPI\u202e")],
        "paging": {"total": 3},
    }
    status = Status()

    assert ClassificationManager(sdk, status=status).get_enabled_tags([pii_classification]) == []
    message = "Could not load auto-classification tag PII.SPI. Review its definition."
    assert status.warnings == [{"PII.SPI": message}, {"PII.SPI": message}]
    warning_messages = [record.getMessage() for record in caplog.records if record.levelno >= logging.WARNING]
    assert warning_messages == [message, message]


def test_skip_history_is_bounded_and_cleared():
    sdk = object.__new__(OpenMetadata)
    sdk._use_raw_data = False
    sdk.client = Mock()
    status = Status()
    manager = ClassificationManager(sdk, status=status)

    def reload(*rows):
        sdk.client.get.return_value = {"data": rows, "paging": {"total": len(rows)}}
        assert manager.get_enabled_classifications() == []

    first = {
        "name": "Same",
        "id": "00000000-0000-0000-0000-000000000000",
        "autoClassificationConfig": {"enabled": True},
    }
    distinct = {**first, "id": "00000000-0000-0000-0000-000000000001"}
    reload(first, first, distinct, distinct)
    assert [list(warning) for warning in status.warnings] == [["Same"], ["Same"]]

    reload(*({"name": f"Definition{i}", "autoClassificationConfig": {"enabled": True}} for i in range(255)))
    assert len(status.warnings) == 257
    reload(distinct)
    assert len(status.warnings) == 257
    reload(first)
    assert len(status.warnings) == 258
    manager.clear_cache()
    reload(first)
    assert len(status.warnings) == 259
