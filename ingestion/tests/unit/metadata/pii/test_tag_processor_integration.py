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
Integration tests for TagProcessor with multi-classification support.
Tests scenarios from AUTO_CLASSIFICATION_REFACTOR_SOLUTION.md
"""

import datetime
import json
from collections.abc import Sequence
from pathlib import Path
from typing import Any
from unittest.mock import Mock, create_autospec
from uuid import uuid4

import pytest
from presidio_analyzer import RecognizerResult
from presidio_analyzer.nlp_engine import NlpEngine

from _openmetadata_testutils.factories.metadata.generated.schema.entity.classification.classification import (
    ClassificationFactory,
)
from _openmetadata_testutils.factories.metadata.generated.schema.entity.classification.tag import (
    TagFactory,
)
from _openmetadata_testutils.factories.metadata.generated.schema.entity.data.table import (
    ColumnFactory,
)
from _openmetadata_testutils.factories.metadata.generated.schema.type.recognizer import (
    PatternFactory,
    PatternRecognizerFactory,
    PredefinedRecognizerFactory,
    RecognizerFactory,
)
from _openmetadata_testutils.factories.metadata.generated.schema.type.tag_label import (
    TagLabelFactory,
)
from _openmetadata_testutils.pii.fake_classification_manager import (
    FakeClassificationManager,
)
from metadata.generated.schema.entity.classification.classification import (
    Classification,
    ConflictResolution,
)
from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.generated.schema.metadataIngestion.workflow import (
    OpenMetadataWorkflowConfig,
    SourceConfig,
)
from metadata.generated.schema.type.classificationLanguages import ClassificationLanguage
from metadata.generated.schema.type.predefinedRecognizer import Name
from metadata.generated.schema.type.recognizer import Recognizer, Target
from metadata.generated.schema.type.tagLabel import LabelType, State, TagSource
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.pii.algorithms.presidio_utils import load_nlp_engine
from metadata.pii.models import ScoredTag
from metadata.pii.tag_analyzer import TagAnalyzer
from metadata.pii.tag_processor import TagProcessor


def _load_shipped_pii(test_path: Path) -> dict[str, Any]:
    relative_path = Path("openmetadata-service/src/main/resources/json/data/tags/piiTagsWithRecognizers.json")
    for parent in test_path.resolve().parents:
        resource = parent / relative_path
        if resource.is_file():
            return json.loads(resource.read_text())
    pytest.skip("Shipped PII recognizers require the OpenMetadata monorepo resource: " + str(relative_path))


@pytest.fixture(scope="session")
def shipped_pii() -> dict[str, Any]:
    return _load_shipped_pii(Path(__file__))


def _processor(
    classification: Classification,
    tags: list[Tag],
    language: ClassificationLanguage = ClassificationLanguage.en,
    **kwargs,
) -> TagProcessor:
    config = Mock(spec=OpenMetadataWorkflowConfig)
    config.source = Mock(spec=SourceConfig)
    config.source.sourceConfig = Mock()
    config.source.sourceConfig.config = Mock(confidence=80, classificationLanguage=language)
    return TagProcessor(
        config=config,
        metadata=create_autospec(OpenMetadata, spec_set=True, instance=True),
        classification_manager=FakeClassificationManager((classification, tags)),
        **kwargs,
    )


def _shipped_classification(shipped_pii: dict[str, Any]) -> Classification:
    settings = shipped_pii["createClassification"]
    config = settings["autoClassificationConfig"]
    return ClassificationFactory.create(
        fqn="PII",
        mutuallyExclusive=settings["mutuallyExclusive"],
        autoClassificationConfig__enabled=config["enabled"],
        autoClassificationConfig__conflictResolution=ConflictResolution(config["conflictResolution"]),
        autoClassificationConfig__minimumConfidence=config["minimumConfidence"],
        autoClassificationConfig__requireExplicitMatch=config["requireExplicitMatch"],
    )


def _shipped_tag(
    shipped_pii: dict[str, Any], classification: Classification, tag_name: str, recognizer_names: set[str] | None = None
) -> Tag:
    tag_data = next(tag for tag in shipped_pii["createTags"] if tag["name"] == tag_name)
    return TagFactory.create(
        tag_name=tag_name,
        tag_classification=classification,
        autoClassificationEnabled=True,
        autoClassificationPriority=tag_data["autoClassificationPriority"],
        recognizers=[
            Recognizer.model_validate({**config, "id": str(uuid4())})
            for config in tag_data["recognizers"]
            if recognizer_names is None or config["name"] in recognizer_names
        ],
    )


def test_shipped_resource_absence_does_not_prevent_module_collection(tmp_path):
    import runpy

    relocated = tmp_path / "test_tag_processor_integration.py"
    relocated.write_text(Path(__file__).read_text())
    module = runpy.run_path(str(relocated))
    assert "TestTagProcessorMultiClassification" in module
    with pytest.raises(pytest.skip.Exception, match="require the OpenMetadata monorepo resource"):
        module["_load_shipped_pii"](relocated)


@pytest.mark.parametrize(
    "language, recognizer_name",
    [
        ("en", "EnglishCreditCardRecognizer"),
        ("es", "SpanishCreditCardRecognizer"),
        ("it", "ItalianCreditCardRecognizer"),
        ("pl", "PolishCreditCardRecognizer"),
    ],
)
@pytest.mark.parametrize(
    "card",
    [
        pytest.param("4111-1111-1111-1111", id="visa-dashes"),
        pytest.param("3056 930902 5904", id="diners-spaces"),
        pytest.param("3056-930902-5904", id="diners-dashes"),
        pytest.param("3056  930902  5904", id="diners-repeated-spaces"),
        pytest.param("3056  930902   5904", id="diners-uneven-spaces"),
        pytest.param("4111  1111   1111    1111", id="visa-uneven-spaces"),
        pytest.param("3782  822463   10005", id="amex-uneven-spaces"),
        pytest.param("4322  7148   2639    4388  390", id="visa-19-uneven-spaces"),
    ],
)
def test_shipped_card_evidence_and_default_tagging(shipped_pii, language, recognizer_name, card):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "Sensitive", {recognizer_name})
    column = Column(
        name="customer_card", fullyQualifiedName="db.schema.table.customer_card", dataType=DataType.VARCHAR, tags=[]
    )
    value = f"Card {card} issued"
    language_enum = ClassificationLanguage(language)
    analyzer = TagAnalyzer(tag, column, load_nlp_engine(classification_language=language_enum), language_enum)

    analysis = analyzer.analyze([value])
    assert [(value[result.start : result.end], result.score) for result in analysis.recognizer_results] == [(card, 1.0)]

    processor = _processor(classification, [tag], language_enum)
    labels = processor.create_column_tag_labels(column, [value])
    assert [label.tagFQN.root for label in labels] == ["PII.Sensitive"]
    assert labels[0].labelType == LabelType.Generated
    assert labels[0].state == State.Suggested


@pytest.mark.parametrize(
    "value",
    [
        pytest.param("3056  930902   5905", id="diners-wrong-checksum"),
        pytest.param("+ 3056  930902   5904", id="diners-plus-phone"),
        pytest.param("1234  3056  930902   5904", id="diners-numeric-prefix"),
        pytest.param("5018  000000   0009", id="maestro-14-grouping-not-expanded"),
    ],
)
def test_full_shipped_recognizers_reject_invalid_card_groupings(shipped_pii, value):
    classification = _shipped_classification(shipped_pii)
    tags = [_shipped_tag(shipped_pii, classification, tag_name) for tag_name in ("Sensitive", "NonSensitive")]
    column = Column(name="payload", fullyQualifiedName="db.schema.table.payload", dataType=DataType.VARCHAR, tags=[])
    nlp_engine = load_nlp_engine(classification_language=ClassificationLanguage.en)
    evidence = [
        result for tag in tags for result in TagAnalyzer(tag, column, nlp_engine).analyze([value]).recognizer_results
    ]
    assert all(result.entity_type != "CREDIT_CARD" for result in evidence)


@pytest.mark.parametrize(
    "tag_name, recognizer_name, value, expected, expected_labels",
    [
        ("NonSensitive", "UrlRecognizer", "Visit https://example.org/a?x=1", "https://example.org/a?x=1", []),
        ("Sensitive", "IpRecognizer", "2001:db8::1", "2001:db8::1", []),
        ("NonSensitive", "UrlRecognizer", "http://app.internal.local/path", None, []),
        ("Sensitive", "IpRecognizer", "2001:db8::1g", None, []),
    ],
)
def test_shipped_network_evidence_and_default_tagging(
    shipped_pii, tag_name, recognizer_name, value, expected, expected_labels
):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, tag_name, {recognizer_name})
    column = Column(
        name="service_value", fullyQualifiedName="db.schema.table.service_value", dataType=DataType.VARCHAR, tags=[]
    )
    analyzer = TagAnalyzer(tag, column, load_nlp_engine(classification_language=ClassificationLanguage.en))
    analysis = analyzer.analyze([value])
    assert [value[result.start : result.end] for result in analysis.recognizer_results] == (
        [expected] if expected else []
    )

    processor = _processor(classification, [tag], ClassificationLanguage.en)
    assert [label.tagFQN.root for label in processor.create_column_tag_labels(column, [value])] == expected_labels


@pytest.mark.parametrize(
    ("tag_name", "recognizer_name", "column_name", "value", "expected_tag"),
    [
        ("NonSensitive", "UrlRecognizer", "service_url", "https://example.company/path", "PII.NonSensitive"),
        ("Sensitive", "IpRecognizer", "session_ip", "2001:db8::1", "PII.Sensitive"),
        ("NonSensitive", "UrlRecognizer", "service_url", "'example.com,'", "PII.NonSensitive"),
        ("NonSensitive", "UrlRecognizer", "service_url", "<https://example.com.>", "PII.NonSensitive"),
    ],
)
def test_network_configured_context_preserves_recognizer_metadata(
    shipped_pii, tag_name, recognizer_name, column_name, value, expected_tag
):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, tag_name, {recognizer_name})
    column = Column(
        name=column_name, fullyQualifiedName=f"db.schema.table.{column_name}", dataType=DataType.VARCHAR, tags=[]
    )
    processor = _processor(classification, [tag], ClassificationLanguage.en)

    labels = processor.create_column_tag_labels(column, [value])
    assert [label.tagFQN.root for label in labels] == [expected_tag]
    assert labels[0].metadata is not None
    assert labels[0].metadata.recognizer.recognizerId == tag.recognizers[0].id
    assert labels[0].metadata.recognizer.recognizerName == recognizer_name


@pytest.mark.parametrize(
    ("value", "expected_card"),
    [
        ("é 2024-01-15 4111111111111111", "4111111111111111"),
        ("2024-02-29   4111 1111 1111 1111", "4111 1111 1111 1111"),
        ("2000-02-29 4111-1111-1111-1111", "4111-1111-1111-1111"),
        ("Qty 2 4111 1111 1111 1111", "4111 1111 1111 1111"),
        ("qTy 002 3056  930902   5904", "3056  930902   5904"),
        ("QUANTITY 12 4322 7148 2639 4388 390", "4322 7148 2639 4388 390"),
        ("Quantity\t2 4111111111111111", "4111111111111111"),
        ("2024-01-15\n4111111111111111", "4111111111111111"),
        ("2023-02-29\t4111111111111111", "4111111111111111"),
        ("2023-02-29 4111111111111111", None),
        ("1900-02-29 4111111111111111", None),
        ("2024-13-01 4111111111111111", None),
        ("2024-01-15 4111111111111112", None),
        ("Qty 2 4111111111111112", None),
        ("2 4111111111111111", None),
        ("xQty 2 4111111111111111", None),
        ("Qty +2 4111111111111111", None),
        ("Phone +49 1512 3456787", None),
        ("Qty 2 41 12 34 56 78 90 12 38", None),
        ("4111111111111111 123", None),
        ("4111 1111 1111 1111 123", None),
        ("2024-01-15 4111111111111111 123", None),
        ("Qty 2 4111 1111 1111 1111 123", None),
        ("Qty 2 4111111111111111 2025", None),
    ],
)
def test_shipped_card_prefix_recovery_preserves_spans_and_label_metadata(shipped_pii, value, expected_card):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "Sensitive", {"EnglishCreditCardRecognizer"})
    column = Column(name="payload", fullyQualifiedName="db.schema.table.payload", dataType=DataType.VARCHAR, tags=[])
    analysis = TagAnalyzer(tag, column, load_nlp_engine(classification_language=ClassificationLanguage.en)).analyze(
        [value]
    )
    assert [(result.start, result.end, result.score) for result in analysis.recognizer_results] == (
        [(value.index(expected_card), value.index(expected_card) + len(expected_card), 1.0)] if expected_card else []
    )
    labels = _processor(classification, [tag]).create_column_tag_labels(column, [value])
    assert [label.tagFQN.root for label in labels] == (["PII.Sensitive"] if expected_card else [])
    if expected_card:
        assert labels[0].metadata is not None
        metadata = labels[0].metadata.recognizer
        assert metadata.recognizerId == tag.recognizers[0].id
        assert metadata.recognizerName == "CreditCardRecognizer"
        assert metadata.score == 1.0
        assert metadata.patterns
        assert [(pattern.name, pattern.score) for pattern in metadata.patterns] == [("Credit Card Number", 1.0)]


def test_luhn_valid_operational_lookalike_receives_conservative_sensitive_tag(shipped_pii):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "Sensitive", {"EnglishCreditCardRecognizer"})
    column = Column(
        name="batch_reference", fullyQualifiedName="db.schema.table.batch_reference", dataType=DataType.VARCHAR, tags=[]
    )
    value = "Batch 4111111111111111 processed"
    analyzer = TagAnalyzer(tag, column, load_nlp_engine(classification_language=ClassificationLanguage.en))
    analysis = analyzer.analyze([value])
    assert [(value[result.start : result.end], result.score) for result in analysis.recognizer_results] == [
        ("4111111111111111", 1.0)
    ]

    processor = _processor(classification, [tag], ClassificationLanguage.en)
    assert [label.tagFQN.root for label in processor.create_column_tag_labels(column, [value])] == ["PII.Sensitive"]


@pytest.mark.parametrize(
    ("value", "expected_entities", "expected_labels"),
    [
        ("Card 3056 930902 5904 issued", {"CREDIT_CARD": "3056 930902 5904"}, ["PII.Sensitive"]),
        ("Card 3056-930902-5904 issued", {"CREDIT_CARD": "3056-930902-5904"}, ["PII.Sensitive"]),
        ("Card 3056  930902   5904 issued", {"CREDIT_CARD": "3056  930902   5904"}, ["PII.Sensitive"]),
        ("Card 4111  1111   1111    1111 issued", {"CREDIT_CARD": "4111  1111   1111    1111"}, ["PII.Sensitive"]),
        ("Card 4111111111111111 issued", {"CREDIT_CARD": "4111111111111111"}, ["PII.Sensitive"]),
        ("Reference 4939323083746 recorded", {"CREDIT_CARD": "4939323083746"}, ["PII.Sensitive"]),
        ("Reference 4924867307503760 recorded", {"CREDIT_CARD": "4924867307503760"}, ["PII.Sensitive"]),
        ("Reference 4930582239178 recorded", {"CREDIT_CARD": "4930582239178"}, ["PII.Sensitive"]),
        ("Card 4000000000000000006 issued", {"CREDIT_CARD": "4000000000000000006"}, ["PII.Sensitive"]),
        ("user@example.com", {"EMAIL_ADDRESS": "user@example.com"}, ["PII.Sensitive"]),
        (
            "https://example.org/4111111111111111",
            {"URL": "https://example.org/4111111111111111", "CREDIT_CARD": "4111111111111111"},
            ["PII.Sensitive"],
        ),
        ("http://192.168.1.1:8080/123", {"IP_ADDRESS": "192.168.1.1"}, []),
        ("10.0.0.5:8080/health", {"IP_ADDRESS": "10.0.0.5"}, []),
        ("192.168.1.1/index.html", {"IP_ADDRESS": "192.168.1.1"}, []),
        ("ftp://10.0.0.1/file", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("smb://10.0.0.1/share", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("src_ip:10.0.0.1", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("client_ip:10.0.0.1", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("dead_key:10.0.0.1:65535/health", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("10.0.0.0/abc", {"IP_ADDRESS": "10.0.0.0"}, []),
        ("10.1.2.3:51234/abc", {"IP_ADDRESS": "10.1.2.3"}, []),
        ('He said "visit https://example.com."', {"URL": "https://example.com"}, []),
        ("'example.com,'", {}, []),
        ("<https://example.com.>", {"URL": "https://example.com"}, []),
        ('"https://example.com/?x=1."', {"URL": "https://example.com/?x=1."}, []),
        ("<https://example.com#part,>", {"URL": "https://example.com#part,"}, []),
        ("ftp://10.0.0.1/123", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("smb://10.0.0.1/123", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("10.0.0.1/24foo", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("10.0.0.1/2025.json", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("10.0.0.1/8.1", {"IP_ADDRESS": "10.0.0.1"}, []),
        ("http://app.internal.local/path", {}, []),
    ],
    ids=[
        "diners-spaces",
        "diners-dashes",
        "diners-uneven-spaces",
        "visa-uneven-spaces",
        "card-compact",
        "card-phone-collision-13",
        "card-phone-collision-16",
        "card-phone-collision-alt-13",
        "card-visa-19",
        "email-address",
        "url-nested-card",
        "http-ipv4-port-numeric-path-no-context",
        "ipv4-port-health-no-context",
        "ipv4-html-path-no-context",
        "ftp-ipv4-path-no-context",
        "smb-ipv4-path-no-context",
        "ipv4-src-label-no-context",
        "ipv4-client-label-no-context",
        "ipv4-label-port-path-no-context",
        "ipv4-nonnumeric-path-no-context",
        "ipv4-port-nonnumeric-path-no-context",
        "url-quoted-prose-bare-host-dot",
        "url-quoted-bare-host-below-threshold",
        "url-delimited-bare-host-dot",
        "url-quoted-query-dot",
        "url-delimited-fragment-comma",
        "ftp-ipv4-numeric-path-no-context",
        "smb-ipv4-numeric-path-no-context",
        "ipv4-numeric-word-path",
        "cidr-looking-json-path-competing-date",
        "ipv4-decimal-path",
        "url-internal-host-rejected",
    ],
)
def test_full_shipped_recognizer_interactions(shipped_pii, value, expected_entities, expected_labels):
    classification = _shipped_classification(shipped_pii)
    tags = [_shipped_tag(shipped_pii, classification, tag_name) for tag_name in ("Sensitive", "NonSensitive")]
    column = Column(name="payload", fullyQualifiedName="db.schema.table.payload", dataType=DataType.VARCHAR, tags=[])
    nlp_engine = load_nlp_engine(classification_language=ClassificationLanguage.en)
    evidence = [
        result for tag in tags for result in TagAnalyzer(tag, column, nlp_engine).analyze([value]).recognizer_results
    ]
    for entity, expected_slice in expected_entities.items():
        assert any(
            result.entity_type == entity and value[result.start : result.end] == expected_slice for result in evidence
        )
    if not expected_entities:
        assert all(result.entity_type != "URL" for result in evidence)

    processor = _processor(classification, tags, ClassificationLanguage.en)
    assert [label.tagFQN.root for label in processor.create_column_tag_labels(column, [value])] == expected_labels


@pytest.mark.parametrize(
    ("column_name", "value", "expected_card", "expected_ip", "expected_labels"),
    [
        ("description", "Card 3056  930902   5904   2025", "3056  930902   5904", None, ["PII.Sensitive"]),
        ("description", "3056-930902 5904", None, None, []),
        ("description", "4111  1111   1111  1111  123", None, None, []),
        ("description", "Scores 41  12   34 56 78 90 12 38 final", None, None, []),
        ("description", "Batch 5  312   34567 8901233 done", None, None, []),
        ("phone", "+49 1512 3456787", None, None, ["PII.NonSensitive"]),
        ("notes", "Call me on +49 1512 3456787 tomorrow", None, None, []),
        ("phone", "4991123456788", "4991123456788", None, ["PII.Sensitive"]),
        ("notes", "Scores 41 12 34 56 78 90 12 38 final", None, None, []),
        ("description", "Batch 5 312 34567 8901233 done", None, None, []),
        ("description", "Card 4111111111111111 2025", "4111111111111111", None, ["PII.Sensitive"]),
        ("description", "4111 1111 1111 1111 123", None, None, []),
        ("description", "4322 7148 2639 4388 390", "4322 7148 2639 4388 390", None, ["PII.Sensitive"]),
        ("ip_address", "10.1.2.3:51234", None, "10.1.2.3", ["PII.Sensitive"]),
        ("ip_address", "10.0.0.0/8", None, "10.0.0.0", ["PII.Sensitive"]),
        ("ip_address", "10.0.0.5:8080/health", None, "10.0.0.5", ["PII.Sensitive"]),
        ("ip_address", "src_ip:10.0.0.1", None, "10.0.0.1", ["PII.Sensitive"]),
        ("ip_address", "ftp://user@10.0.0.1/123", None, "10.0.0.1", ["PII.Sensitive"]),
        ("ip_address", "ftp://@10.0.0.1/123", None, "10.0.0.1", ["PII.Sensitive"]),
        ("ip_address", "smb://@10.0.0.1:8080/123", None, "10.0.0.1", ["PII.Sensitive"]),
        ("ip_address", "ftp://" + "u" * 1000 + "@10.0.0.1/123", None, "10.0.0.1", ["PII.Sensitive"]),
        ("ip_address", "smb://user:pass@10.0.0.1:8080/123", None, "10.0.0.1", ["PII.Sensitive"]),
        ("ip_address", "client_ip:10.0.0.1", None, "10.0.0.1", ["PII.Sensitive"]),
        ("ip_address", "::ffff:999.10.0.0.1", None, None, []),
    ],
)
def test_shipped_recognizers_preserve_numeric_family_boundaries(
    shipped_pii, column_name, value, expected_card, expected_ip, expected_labels
):
    classification = _shipped_classification(shipped_pii)
    tags = [_shipped_tag(shipped_pii, classification, tag_name) for tag_name in ("Sensitive", "NonSensitive")]
    column = Column(
        name=column_name,
        fullyQualifiedName=f"db.schema.table.{column_name}",
        dataType=DataType.VARCHAR,
        tags=[],
    )
    nlp_engine = load_nlp_engine(classification_language=ClassificationLanguage.en)
    evidence = [
        result for tag in tags for result in TagAnalyzer(tag, column, nlp_engine).analyze([value]).recognizer_results
    ]
    for entity, expected in (("CREDIT_CARD", expected_card), ("IP_ADDRESS", expected_ip)):
        spans = [value[result.start : result.end] for result in evidence if result.entity_type == entity]
        assert spans == ([expected] if expected else [])

    processor = _processor(classification, tags, ClassificationLanguage.en)
    assert [label.tagFQN.root for label in processor.create_column_tag_labels(column, [value])] == expected_labels


class FakeScoreTagsForColumn:
    def __init__(self, scored_tags: list[ScoredTag]) -> None:
        self.scored_tags = scored_tags

    def __call__(self, column: Column, data: Sequence[Any], tags_to_analyze: list[Tag]) -> list[ScoredTag]:
        return self.scored_tags


class TestTagProcessorMultiClassification:
    """
    Integration tests for multi-classification scenarios.
    """

    @pytest.fixture
    def workflow_config(self):
        """Mock workflow configuration."""
        config = Mock(spec=OpenMetadataWorkflowConfig)
        config.source = Mock(spec=SourceConfig)
        config.source.sourceConfig = Mock()
        config.source.sourceConfig.config = Mock()
        config.source.sourceConfig.config.confidence = 70  # 70% confidence threshold
        return config

    @pytest.fixture
    def metadata(self) -> Mock:
        return create_autospec(OpenMetadata, spec_set=True, instance=True)

    @pytest.fixture
    def nlp_engine(self) -> Mock:
        return create_autospec(NlpEngine, spec_set=True, instance=True)

    @pytest.fixture
    def pii_classification_mutually_exclusive(self):
        """
        PII Classification (Mutually Exclusive)
        - Only 1 tag can be assigned
        - Uses highest_confidence resolution
        - Minimum confidence: 0.7
        """
        return ClassificationFactory.create(
            fqn="PII",
            mutuallyExclusive=True,
            autoClassificationConfig__enabled=True,
            autoClassificationConfig__conflictResolution=ConflictResolution.highest_confidence,
            autoClassificationConfig__minimumConfidence=0.7,
            autoClassificationConfig__requireExplicitMatch=True,
            description="Personal Identifiable Information",
        )

    @pytest.fixture
    def general_classification_non_exclusive(self):
        """
        General Classification (Non-Mutually Exclusive)
        - Multiple tags can be assigned
        - Minimum confidence: 0.6
        """
        return ClassificationFactory.create(
            fqn="General",
            mutuallyExclusive=False,
            autoClassificationConfig__enabled=True,
            autoClassificationConfig__conflictResolution=ConflictResolution.highest_confidence,
            autoClassificationConfig__minimumConfidence=0.6,
            autoClassificationConfig__requireExplicitMatch=True,
            description="General data classifications",
        )

    @pytest.fixture
    def techdetail_classification(self):
        """
        TechDetail Classification (Custom, Non-Mutually Exclusive)
        - Uses highest_priority resolution
        - Minimum confidence: 0.5
        """
        return ClassificationFactory.create(
            fqn="TechDetail",
            mutuallyExclusive=False,
            autoClassificationConfig__enabled=True,
            autoClassificationConfig__conflictResolution=ConflictResolution.highest_priority,
            autoClassificationConfig__minimumConfidence=0.5,
            autoClassificationConfig__requireExplicitMatch=True,
            description="Technical details",
        )

    @pytest.fixture
    def pii_sensitive_tag(self, pii_classification_mutually_exclusive: Classification):
        """PII.Sensitive tag - high priority."""
        email_recognizer = PredefinedRecognizerFactory.create(name=Name.EmailRecognizer)
        recognizer = RecognizerFactory.create(
            name="email_recognizer",
            recognizerConfig=email_recognizer,
        )
        return TagFactory.create(
            tag_name="Sensitive",
            tag_classification=pii_classification_mutually_exclusive,
            autoClassificationEnabled=True,
            autoClassificationPriority=90,
            recognizers=[recognizer],
            description="Sensitive data",
        )

    @pytest.fixture
    def general_email_tag(self, general_classification_non_exclusive: Classification):
        """General.Email tag."""
        email_recognizer = PredefinedRecognizerFactory.create(name=Name.EmailRecognizer)
        recognizer = RecognizerFactory.create(
            name="email_recognizer",
            recognizerConfig=email_recognizer,
        )
        return TagFactory.create(
            tag_name="Email",
            tag_classification=general_classification_non_exclusive,
            autoClassificationEnabled=True,
            autoClassificationPriority=95,
            recognizers=[recognizer],
            description="General email classifications",
        )

    @pytest.fixture
    def general_password_tag(self, general_classification_non_exclusive: Classification):
        """General.Password tag."""
        pwd_pattern = PatternFactory.create(name="pwd-pattern", regex="^password$")
        password_pattern_recognizer = PatternRecognizerFactory.create(
            patterns=[pwd_pattern],
            context=[],
            supportedLanguage="en",
        )
        recognizer = RecognizerFactory.create(
            name="password_recognizer",
            recognizerConfig=password_pattern_recognizer,
            target=Target.column_name,
        )
        return TagFactory.create(
            tag_name="Password",
            tag_classification=general_classification_non_exclusive,
            autoClassificationEnabled=True,
            autoClassificationPriority=95,
            recognizers=[recognizer],
            description="General password classifications",
        )

    @pytest.fixture
    def techdetail_secret_tag(self, techdetail_classification: Classification):
        """TechDetail.Secret tag - highest priority."""
        secret_pattern = PatternFactory.create(name="secret-pattern", regex="^secret$")
        secret_pattern_recognizer = PatternRecognizerFactory.create(
            patterns=[secret_pattern],
            context=[],
            supportedLanguage="en",
        )
        recognizer = RecognizerFactory.create(
            name="secret_recognizer",
            recognizerConfig=secret_pattern_recognizer,
        )
        return TagFactory.create(
            tag_name="Secret",
            tag_classification=techdetail_classification,
            autoClassificationEnabled=True,
            autoClassificationPriority=95,
            recognizers=[recognizer],
            description="Secret data",
        )

    @pytest.fixture
    def sample_column(self):
        """Sample column with credit card-like data."""
        return Column(
            name="password",
            fullyQualifiedName="database.schema.table.password",
            dataType=DataType.VARCHAR,
            tags=[],
        )

    @pytest.fixture
    def sample_email_password_data(self) -> Sequence[Any]:
        """
        Sample data that could match multiple tags:
        - Contains emails (General.Email)
        - Column name suggests password (General.Password)
        - Contains sensitive data (PII.Sensitive)
        - Could contain secrets (TechDetail.Secret)
        """
        return ["user:12dfwef23t1", "foo:124dff4y6h44", "foobar:9798sfdgs"]

    def test_pii_general_multi_classification(
        self,
        metadata: Mock,
        workflow_config,
        pii_classification_mutually_exclusive,
        general_classification_non_exclusive,
        pii_sensitive_tag,
        general_email_tag,
        general_password_tag,
        sample_column,
        sample_email_password_data,
    ):
        """
        Test Example 1 from document: PII + General Multi-Classification

        Expected Result:
        - 1 PII tag (mutually exclusive): PII.Sensitive
        - 2 General tags (non-mutually exclusive): General.Email, General.Password
        """
        classification_manager = FakeClassificationManager(
            (pii_classification_mutually_exclusive, [pii_sensitive_tag]),
            (
                general_classification_non_exclusive,
                [general_email_tag, general_password_tag],
            ),
        )

        # Simulate scores: all tags score above threshold
        mock_scores = [
            ScoredTag(
                tag=pii_sensitive_tag,
                score=0.85,
                reason="Detected by Sensitive recognizer: content match",
            ),
            ScoredTag(
                tag=general_email_tag,
                score=0.75,
                reason="Detected by Email recognizer: content match",
            ),
            ScoredTag(
                tag=general_password_tag,
                score=0.80,
                reason="Detected by Password recognizer: column name match",
            ),
        ]

        # Create TagProcessor
        processor = TagProcessor(
            config=workflow_config,
            metadata=metadata,
            classification_manager=classification_manager,
            score_tags_for_column=FakeScoreTagsForColumn(mock_scores),
            max_tags_per_column=10,
        )

        # Process column
        tag_labels = processor.create_column_tag_labels(column=sample_column, sample_data=sample_email_password_data)

        # Verify results
        assert len(tag_labels) == 3, (
            f"Should return 3 tags (1 PII + 2 General), got {len(tag_labels)}: {[l.tagFQN for l in tag_labels]}"  # noqa: E741
        )

        tag_fqns = [label.tagFQN for label in tag_labels]

        # Should have exactly 1 PII tag (mutually exclusive)
        pii_tags = [fqn.root for fqn in tag_fqns if fqn.root.startswith("PII")]
        assert len(pii_tags) == 1, f"Should have exactly 1 PII tag, got {pii_tags}"
        assert "PII.Sensitive" in pii_tags

        # Should have 2 General tags (non-mutually exclusive)
        general_tags = [fqn.root for fqn in tag_fqns if fqn.root.startswith("General")]
        assert len(general_tags) == 2, f"Should have 2 General tags, got {general_tags}"
        assert "General.Email" in general_tags
        assert "General.Password" in general_tags

        # Verify tag properties
        for label in tag_labels:
            assert label.source == TagSource.Classification
            assert label.state == State.Suggested
            assert label.labelType == LabelType.Generated

    def test_custom_classification_techdetail(
        self,
        metadata: Mock,
        workflow_config,
        pii_classification_mutually_exclusive,
        general_classification_non_exclusive,
        techdetail_classification,
        pii_sensitive_tag,
        general_password_tag,
        techdetail_secret_tag,
        sample_column,
        sample_email_password_data,
    ):
        """
        Test Example 2 from document: Custom Classification (TechDetail)

        Expected Result:
        - 1 PII tag: PII.Sensitive
        - 1 General tag: General.Password
        - 1 TechDetail tag: TechDetail.Secret

        Total: 3 tags from 3 different classifications
        """
        classification_manager = FakeClassificationManager(
            (pii_classification_mutually_exclusive, [pii_sensitive_tag]),
            (general_classification_non_exclusive, [general_password_tag]),
            (techdetail_classification, [techdetail_secret_tag]),
        )

        mock_scores = [
            ScoredTag(
                tag=pii_sensitive_tag,
                score=0.85,
                reason="Sensitive data detected",
            ),
            ScoredTag(
                tag=general_password_tag,
                score=0.80,
                reason="Password field detected",
            ),
            ScoredTag(
                tag=techdetail_secret_tag,
                score=0.75,
                reason="Secret pattern detected",
            ),
        ]

        # Create TagProcessor
        processor = TagProcessor(
            config=workflow_config,
            metadata=metadata,
            classification_manager=classification_manager,
            score_tags_for_column=FakeScoreTagsForColumn(mock_scores),
            max_tags_per_column=10,
        )

        # Process column
        tag_labels = processor.create_column_tag_labels(column=sample_column, sample_data=sample_email_password_data)

        # Verify results
        assert len(tag_labels) == 3, (
            f"Should return 3 tags (1 from each classification), got {len(tag_labels)}: {[l.tagFQN for l in tag_labels]}"  # noqa: E741
        )

        tag_fqns = [label.tagFQN.root for label in tag_labels]

        # Verify each classification contributed 1 tag
        assert "PII.Sensitive" in tag_fqns
        assert "General.Password" in tag_fqns
        assert "TechDetail.Secret" in tag_fqns

    def test_classification_filter(
        self,
        metadata: Mock,
        workflow_config,
        pii_classification_mutually_exclusive,
        general_classification_non_exclusive,
        pii_sensitive_tag,
        general_password_tag,
        sample_column,
        sample_email_password_data,
    ):
        """
        Test classification filtering - only process specified classifications.
        """

        classification_manager = FakeClassificationManager(
            (pii_classification_mutually_exclusive, [pii_sensitive_tag]),
            (general_classification_non_exclusive, [general_password_tag]),
        )

        # Only PII tag will score (General is filtered out)
        mock_scores = [
            ScoredTag(
                tag=pii_sensitive_tag,
                score=0.85,
                reason="Sensitive data",
            ),
        ]

        # Create TagProcessor with filter - only PII
        processor = TagProcessor(
            config=workflow_config,
            metadata=metadata,
            classification_filter=["PII"],  # Only process PII
            max_tags_per_column=10,
            classification_manager=classification_manager,
            score_tags_for_column=FakeScoreTagsForColumn(mock_scores),
        )

        # Process column
        tag_labels = processor.create_column_tag_labels(column=sample_column, sample_data=sample_email_password_data)

        # Should only have PII tag
        assert len(tag_labels) == 1, (
            f"Should only return PII tag, got {len(tag_labels)}: {[l.tagFQN for l in tag_labels]}"  # noqa: E741
        )
        assert tag_labels[0].tagFQN.root == "PII.Sensitive"

    def test_max_tags_per_column_limit(
        self,
        metadata: Mock,
        workflow_config,
        general_classification_non_exclusive,
        sample_column,
        sample_email_password_data,
    ):
        """
        Test that max_tags_per_column limit is enforced.
        """
        # Create 5 General tags
        general_tags = []
        for i in range(5):
            email_recognizer = PredefinedRecognizerFactory.create(name=Name.EmailRecognizer)
            recognizer = RecognizerFactory.create(
                name="email_recognizer",
                recognizerConfig=email_recognizer,
            )
            tag = TagFactory.create(
                tag_name=f"Tag_{i}",
                tag_classification=general_classification_non_exclusive,
                autoClassificationEnabled=True,
                autoClassificationPriority=80 - i,
                recognizers=[recognizer],
                description=f"Tag {i}'s description",
            )
            general_tags.append(tag)

        classification_manager = FakeClassificationManager(
            (general_classification_non_exclusive, general_tags),
        )

        # All 5 tags score above threshold
        mock_scores = [
            ScoredTag(
                tag=tag,
                score=0.70 + i * 0.02,  # Scores: 0.70, 0.72, 0.74, 0.76, 0.78
                reason=f"Tag{i} detected",
            )
            for i, tag in enumerate(general_tags)
        ]

        # Create TagProcessor with limit of 3 tags
        processor = TagProcessor(
            config=workflow_config,
            metadata=metadata,
            max_tags_per_column=3,  # Limit to 3 tags
            classification_manager=classification_manager,
            score_tags_for_column=FakeScoreTagsForColumn(mock_scores),
        )

        # Process column
        tag_labels = processor.create_column_tag_labels(column=sample_column, sample_data=sample_email_password_data)

        # Should only return top 3 tags by score
        assert len(tag_labels) == 3, f"Should limit to 3 tags, got {len(tag_labels)}"

        # Should be the highest scoring tags (Tag4, Tag3, Tag2)
        tag_fqns = [label.tagFQN.root for label in tag_labels]
        assert "General.Tag_4" in tag_fqns  # Highest score: 0.78
        assert "General.Tag_3" in tag_fqns  # Score: 0.76
        assert "General.Tag_2" in tag_fqns  # Score: 0.74

    def test_skip_already_tagged_columns(
        self,
        metadata: Mock,
        workflow_config,
        pii_classification_mutually_exclusive,
        pii_sensitive_tag,
        sample_email_password_data,
    ):
        """
        Test that already-applied tags are not re-suggested.
        """

        classification_manager = FakeClassificationManager(
            (pii_classification_mutually_exclusive, [pii_sensitive_tag]),
        )

        # Column already has PII.Sensitive tag - mock tagFQN properly
        column_with_tag = ColumnFactory.create(
            column_name="user_password",
            dataType=DataType.VARCHAR,
            tags=[
                TagLabelFactory.create(
                    parent="PII",
                    name="Sensitive",
                )
            ],
        )

        score_tags_for_column = Mock()
        processor = TagProcessor(
            config=workflow_config,
            metadata=metadata,
            classification_manager=classification_manager,
            score_tags_for_column=score_tags_for_column,
            max_tags_per_column=10,
        )

        tag_labels = processor.create_column_tag_labels(column=column_with_tag, sample_data=sample_email_password_data)

        assert len(tag_labels) == 0, (
            f"Should not re-suggest existing tags, got {len(tag_labels)}: {[l.tagFQN for l in tag_labels]}"  # noqa: E741
        )
        score_tags_for_column.assert_not_called()

    def test_idempotent_mutually_exclusive_tags(
        self,
        metadata: Mock,
        workflow_config,
        sample_email_password_data,
    ):
        """
        Test that ensures idempotency across runs with mutually exclusive classifications.
        """
        # Create mutually exclusive classification with Date and Birthday tags
        classification = ClassificationFactory.create(
            fqn="General",
            mutuallyExclusive=True,
            autoClassificationConfig__enabled=True,
            autoClassificationConfig__conflictResolution=ConflictResolution.highest_confidence,
            autoClassificationConfig__minimumConfidence=0.7,
            autoClassificationConfig__requireExplicitMatch=True,
            description="General classifications",
        )

        # Date recognizers
        date_recognizer = RecognizerFactory.create(
            name="date_recognizer",
            recognizerConfig=PredefinedRecognizerFactory.create(
                name=Name.DateRecognizer,
            ),
        )

        # Create Date tag
        date_tag = TagFactory.create(
            tag_name="Date",
            tag_classification=classification,
            autoClassificationEnabled=True,
            autoClassificationPriority=90,
            recognizers=[date_recognizer],
            description="Date field",
        )

        # Create Birthday tag
        birthday_tag = TagFactory.create(
            tag_name="Birthday",
            tag_classification=classification,
            autoClassificationEnabled=True,
            autoClassificationPriority=85,
            recognizers=[
                date_recognizer,
            ],
            description="Birthday field",
        )

        classification_manager = FakeClassificationManager(
            (classification, [date_tag, birthday_tag]),
        )

        # Create column with name that matches both patterns
        column = ColumnFactory.create(
            column_name="birth_date",
            dataType=DataType.VARCHAR,
            tags=[],
        )

        # FIRST RUN: Both tags score above threshold
        first_run_scores = [
            ScoredTag(
                tag=date_tag,
                score=0.9,
                reason="Date pattern matched column name",
            ),
            ScoredTag(
                tag=birthday_tag,
                score=0.8,
                reason="Birthday pattern matched column name",
            ),
        ]

        processor_first_run = TagProcessor(
            config=workflow_config,
            metadata=metadata,
            classification_manager=classification_manager,
            score_tags_for_column=FakeScoreTagsForColumn(first_run_scores),
            max_tags_per_column=10,
        )

        # First run: Should apply only Date (highest score)
        first_run_labels = processor_first_run.create_column_tag_labels(
            column=column, sample_data=sample_email_password_data
        )

        assert len(first_run_labels) == 1, (
            f"First run should return 1 tag (Date), got {len(first_run_labels)}: {[l.tagFQN for l in first_run_labels]}"  # noqa: E741
        )
        assert first_run_labels[0].tagFQN.root == "General.Date"

        # Simulate column now having Date tag applied
        column_with_date = ColumnFactory.create(
            column_name="birth_date",
            dataType=DataType.VARCHAR,
            tags=[
                TagLabelFactory.create(
                    parent="General",
                    name="Date",
                    source=TagSource.Classification,
                )
            ],
        )

        # SECOND RUN: Only Birthday scores (Date is filtered out)
        second_run_scores = [
            ScoredTag(
                tag=birthday_tag,
                score=0.8,
                reason="Birthday pattern matched column name",
            ),
            # Date is not in scored tags because it's already applied
        ]

        processor_second_run = TagProcessor(
            config=workflow_config,
            metadata=metadata,
            classification_manager=classification_manager,
            score_tags_for_column=FakeScoreTagsForColumn(second_run_scores),
            max_tags_per_column=10,
        )

        # Second run: Should return empty list (mutually exclusive classification
        # already has a tag)
        second_run_labels = processor_second_run.create_column_tag_labels(
            column=column_with_date, sample_data=sample_email_password_data
        )

        # Expected: 0 tags (Date already applied from mutually exclusive classification)
        # Actual: 1 tag (Birthday gets suggested, violating mutual exclusivity)
        assert len(second_run_labels) == 0, (
            f"Second run should return 0 tags (mutually exclusive "
            f"classification already has Date tag applied), but got {len(second_run_labels)}: "
            f"{[l.tagFQN for l in second_run_labels]}"  # noqa: E741
        )


@pytest.fixture(scope="module")
def shipped_pii_tags() -> tuple[Classification, list[Tag]]:
    seed = (
        Path(__file__).resolve().parents[5]
        / "openmetadata-service/src/main/resources/json/data/tags/piiTagsWithRecognizers.json"
    )
    config = json.loads(seed.read_text())
    classification = ClassificationFactory.create(
        fqn="PII",
        mutuallyExclusive=config["createClassification"]["mutuallyExclusive"],
        autoClassificationConfig__enabled=True,
        autoClassificationConfig__conflictResolution=ConflictResolution.highest_priority,
        autoClassificationConfig__minimumConfidence=0.6,
        autoClassificationConfig__requireExplicitMatch=True,
    )
    tags = [
        TagFactory.create(
            tag_name=tag["name"],
            tag_classification=classification,
            autoClassificationEnabled=tag["autoClassificationEnabled"],
            autoClassificationPriority=tag["autoClassificationPriority"],
            recognizers=[Recognizer.model_validate(rec) for rec in tag["recognizers"]],
        )
        for tag in config["createTags"]
    ]
    return classification, tags


# F2601815M is a synthetic FIN checksum fixture.
@pytest.mark.parametrize(
    "language,column_name,value",
    [
        (ClassificationLanguage.en, "iban", "gb82 west 1234 5698 7654 32"),
        (ClassificationLanguage.es, "nif", "12345678z"),
        (ClassificationLanguage.es, "nie", "x1234567l"),
        (ClassificationLanguage.en, "uen", "t15lp0010d"),
        (ClassificationLanguage.en, "abn", "51-824-753-556"),
        (ClassificationLanguage.en, "acn", "004-085-616"),
        (ClassificationLanguage.en, "sg_nric", "F2601815M"),
    ],
)
@pytest.mark.parametrize("use_context", [False, True])
def test_new_identifier_variants_require_column_context_for_sensitive_tag(
    shipped_pii_tags, language, column_name, value, use_context
):
    classification, tags = shipped_pii_tags
    original = [tag.model_copy(deep=True) for tag in tags]
    name = column_name if use_context else "sku"
    column = Column(name=name, fullyQualifiedName=f"database.schema.table.{name}", dataType=DataType.VARCHAR)
    labels = _processor(classification, tags, language).create_column_tag_labels(column, [value])
    assert [label.tagFQN.root for label in labels] == (["PII.Sensitive"] if use_context else [])
    assert tags == original


@pytest.mark.parametrize("column_name", ["sku", "ticket_id", "sg_nric"])
def test_one_valid_fin_among_synthetic_codes_still_requires_column_context(shipped_pii_tags, column_name):
    classification, tags = shipped_pii_tags
    column = Column(
        name=column_name, fullyQualifiedName=f"database.schema.table.{column_name}", dataType=DataType.VARCHAR
    )
    # These other FIN-shaped codes deliberately all have incorrect check letters.
    sample = ["F2601815M", *(["F1234567M"] * 39)]
    labels = _processor(classification, tags, ClassificationLanguage.en).create_column_tag_labels(column, sample)
    assert [label.tagFQN.root for label in labels] == (["PII.Sensitive"] if column_name == "sg_nric" else [])


@pytest.mark.parametrize(
    "language,column_name,value,valid_value,recognizer_name",
    [
        (
            ClassificationLanguage.en,
            "iban",
            "gb83 west 1234 5698 7654 32",
            "gb82 west 1234 5698 7654 32",
            Name.IbanRecognizer,
        ),
        (ClassificationLanguage.es, "nif", "12345678a", "12345678z", Name.EsNifRecognizer),
        (ClassificationLanguage.es, "nie", "x1234567a", "x1234567l", Name.EsNieRecognizer),
        (ClassificationLanguage.en, "uen", "t15lp0010x", "t15lp0010d", Name.SgUenRecognizer),
        (ClassificationLanguage.en, "abn", "51-824-753-557", "51-824-753-556", Name.AuAbnRecognizer),
        (ClassificationLanguage.en, "acn", "004-085-617", "004-085-616", Name.AuAcnRecognizer),
        (ClassificationLanguage.it, "partita_iva", "IT12345678904", "IT12345678903", Name.ItVatCodeRecognizer),
        (ClassificationLanguage.en, "sg_nric", "S1234567E", "S1234567D", Name.SgFinRecognizer),
        (ClassificationLanguage.en, "sg_nric", "A1234567D", "S1234567D", Name.SgFinRecognizer),
    ],
)
def test_invalid_identifiers_cannot_receive_tag_from_checksum_adapter(
    shipped_pii_tags, language, column_name, value, valid_value, recognizer_name
):
    classification, tags = shipped_pii_tags
    column = Column(
        name=column_name, fullyQualifiedName=f"database.schema.table.{column_name}", dataType=DataType.VARCHAR
    )
    tag = next(tag for tag in tags if model_str(tag.fullyQualifiedName) == "PII.Sensitive")
    analyzer = TagAnalyzer(tag, column, load_nlp_engine(classification_language=language), language)
    positive = analyzer.analyze([valid_value]).recognizer_results
    assert any(
        result.recognition_metadata[RecognizerResult.RECOGNIZER_NAME_KEY] == recognizer_name.value
        and valid_value[result.start : result.end] == valid_value
        for result in positive
    )
    negative = analyzer.analyze([value]).recognizer_results
    assert all(
        result.recognition_metadata[RecognizerResult.RECOGNIZER_NAME_KEY] != recognizer_name.value
        for result in negative
    )
    processor = _processor(classification, tags, language)
    expected_reason = f"Detected by `{recognizer_name.value}`"
    assert any(
        expected_reason in (label.reason or "") for label in processor.create_column_tag_labels(column, [valid_value])
    )
    assert all(
        expected_reason not in (label.reason or "") for label in processor.create_column_tag_labels(column, [value])
    )


@pytest.mark.parametrize("column_name", ["sku", "partita_iva"])
def test_attached_italian_vat_receives_sensitive_tag_without_column_context(shipped_pii_tags, column_name):
    classification, tags = shipped_pii_tags
    column = Column(
        name=column_name, fullyQualifiedName=f"database.schema.table.{column_name}", dataType=DataType.VARCHAR
    )
    value = "IT12345678903"
    tag = next(tag for tag in tags if model_str(tag.fullyQualifiedName) == "PII.Sensitive")
    analyzer = TagAnalyzer(
        tag, column, load_nlp_engine(classification_language=ClassificationLanguage.it), ClassificationLanguage.it
    )
    matches = [
        result
        for result in analyzer.analyze([value]).recognizer_results
        if result.recognition_metadata[RecognizerResult.RECOGNIZER_NAME_KEY] == Name.ItVatCodeRecognizer.value
    ]
    assert [(result.start, result.end, result.score) for result in matches] == [(0, len(value), 1.0)]
    assert matches[0].analysis_explanation.pattern_name
    labels = _processor(classification, tags, ClassificationLanguage.it).create_column_tag_labels(column, [value])
    assert [label.tagFQN.root for label in labels] == ["PII.Sensitive"]
    assert f"Detected by `{Name.ItVatCodeRecognizer.value}`" in (labels[0].reason or "")


@pytest.mark.parametrize(
    "family,column_name,value",
    [
        (Name.AuAbnRecognizer, "abn", "51-824-753-556"),
        (Name.AuAcnRecognizer, "acn", "004-085-616"),
        (Name.SgUenRecognizer, "uen", "t15lp0010d"),
        (Name.SgFinRecognizer, "nric", "S1234567D"),
    ],
)
@pytest.mark.parametrize("classification_name", ["Operations", "General"])
def test_identifier_variants_keep_custom_tag_assignments_with_context(family, column_name, value, classification_name):
    classification = ClassificationFactory.create(
        fqn=classification_name,
        mutuallyExclusive=False,
        autoClassificationConfig__enabled=True,
        autoClassificationConfig__minimumConfidence=0.8,
    )
    entry = Recognizer.model_validate(
        {
            "name": family.value,
            "enabled": True,
            "target": "content",
            "confidenceThreshold": 0.6,
            "recognizerConfig": {"type": "predefined", "name": family.value, "supportedLanguage": "en"},
        }
    )
    tag = TagFactory.create(tag_name="Identifier", tag_classification=classification, recognizers=[entry])
    processor = _processor(
        classification, [tag], ClassificationLanguage.en, classification_filter=[classification_name]
    )
    neutral = Column(name="reference", fullyQualifiedName="database.schema.table.reference", dataType=DataType.VARCHAR)
    assert processor.create_column_tag_labels(neutral, [value]) == []
    column = Column(
        name=column_name, fullyQualifiedName=f"database.schema.table.{column_name}", dataType=DataType.VARCHAR
    )
    labels = processor.create_column_tag_labels(column, [value])
    assert [label.tagFQN.root for label in labels] == [f"{classification_name}.Identifier"]


@pytest.mark.parametrize(
    "column_name, value, expected_labels",
    [
        ("birth_date", "1990-04-12", ["PII.NonSensitive"]),
        ("birth.date", "1990-04-12", ["PII.NonSensitive"]),
        ("date.of.birth", "1990-04-12", ["PII.NonSensitive"]),
        ("birth_timestamp", "1990-04-12", ["PII.NonSensitive"]),
        ("birth_dt", "1990-04-12", ["PII.NonSensitive"]),
        ("userDob", "1990-04-12", ["PII.NonSensitive"]),
        ("notes", "date of birth: 1990-04-12", ["PII.NonSensitive"]),
        ("notes", "1990-04-12", []),
        ("event_timestamp", "1990-04-12", []),
        ("event_start_date", "1990-04-12", []),
        ("job_start_date", "1990-04-12", []),
        ("adobe_timestamp", "1990-04-12", []),
        ("created_at", "2024-01-01T10:30:45Z", []),
        ("updated_at", "2024-01-01 10:30:45", []),
        ("modified_date", "2024-01-01", []),
        ("address_updated_at", "2024-01-01", []),
        ("state_changed_date", "2024-01-01", []),
    ],
)
def test_shipped_recognizers_tag_only_personal_dates(shipped_pii, column_name, value, expected_labels):
    classification = _shipped_classification(shipped_pii)
    tags = [_shipped_tag(shipped_pii, classification, tag_name) for tag_name in ("Sensitive", "NonSensitive")]
    column = Column(
        name=column_name,
        fullyQualifiedName=f"db.schema.table.{column_name}",
        dataType=DataType.VARCHAR,
        tags=[],
    )

    processor = _processor(classification, tags, ClassificationLanguage.en)
    assert [label.tagFQN.root for label in processor.create_column_tag_labels(column, [value])] == expected_labels


@pytest.mark.parametrize(
    "samples,expected",
    [
        ([{"dob": "1990-04-12"}], True),
        ([{"birth": {"date": "1990-04-12"}}], True),
        ([{"dob": {"updated_at": "1990-04-12"}}], True),
        ([{"people": [{"dob": "1990-04-12"}]}], True),
        ([{"dob": None, "created_at": "1990-04-12"}], False),
        ([{"dob": "unavailable", "created_at": "1990-04-12"}], False),
        ([{"dob": ""}, {"created_at": "1990-04-12"}], False),
        (["DOB unavailable", "1990-04-12"], False),
        (["DOB unavailable; created_at: 2025-01-01"], False),
        (['{"dob":null,"created_at":"2025-01-01"}'], False),
        (['{"dob":{"updated_at":"2024-01-01"}}'], False),
        ([{"created_at": "1990-04-12", "dob": "1990-04-12"}], True),
        ([{"dob": "1990-04-12", "created_at": "1990-04-12"}], True),
        ([{"dobby": "1990-04-12"}], False),
        (["date of birth: 1990-04-12; created_at: 2025-01-01"], True),
    ],
)
def test_default_personal_date_processor_isolates_each_leaf(shipped_pii, samples, expected):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive", {"PersonalDateRecognizer"})
    assert tag.recognizers and tag.recognizers[0].recognizerConfig.root.name == Name.PersonalDateRecognizer
    column = Column(name="payload", fullyQualifiedName="db.schema.table.payload", dataType=DataType.JSON, tags=[])
    labels = _processor(classification, [tag]).create_column_tag_labels(column, samples)
    assert [label.tagFQN.root for label in labels] == (["PII.NonSensitive"] if expected else [])
    if expected:
        assert labels[0].metadata.recognizer.recognizerName == "PersonalDateRecognizer"
        assert labels[0].metadata.recognizer.recognizerId == tag.recognizers[0].id


@pytest.mark.parametrize("classification_name", ["PII", "General"])
def test_explicit_generic_date_configuration_still_tags_operational_date(classification_name):
    classification = ClassificationFactory.create(
        fqn=classification_name,
        autoClassificationConfig__enabled=True,
        autoClassificationConfig__minimumConfidence=0.5,
        autoClassificationConfig__requireExplicitMatch=True,
    )
    tag = TagFactory.create(
        tag_name="Date",
        tag_classification=classification,
        autoClassificationEnabled=True,
        recognizers=[
            RecognizerFactory.create(
                name="DateRecognizer",
                recognizerConfig=PredefinedRecognizerFactory.create(name=Name.DateRecognizer, context=[]),
                target=Target.content,
            )
        ],
    )
    column = Column(name="created_at", fullyQualifiedName="db.schema.table.created_at", dataType=DataType.STRING)
    labels = _processor(classification, [tag]).create_column_tag_labels(column, ["1990-04-12"])
    assert [label.tagFQN.root for label in labels] == [f"{classification_name}.Date"]


@pytest.mark.parametrize("language", [ClassificationLanguage.en, ClassificationLanguage.any, ClassificationLanguage.de])
def test_configured_personal_date_language_reuses_nlp_parse_across_keyed_leaves(shipped_pii, language, monkeypatch):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive", {"PersonalDateRecognizer"})
    config = tag.recognizers[0].recognizerConfig.root
    config.supportedLanguage = language
    config.context = ["geburtsdatum"]
    effective = ClassificationLanguage.en if language is ClassificationLanguage.any else language
    engine = load_nlp_engine(classification_language=effective)
    engine_class = type(engine)
    original = engine_class.process_text
    calls = []

    def process(self, text, lang):
        calls.append((text, lang))
        return original(self, text, lang)

    monkeypatch.setattr(engine_class, "process_text", process)
    column = Column(name="payload", fullyQualifiedName="db.schema.table.payload", dataType=DataType.JSON)
    processor = _processor(classification, [tag], language)
    labels = processor.create_column_tag_labels(column, [{"created_at": "1990-04-12", "geburtsdatum": "1990-04-12"}])
    assert [label.tagFQN.root for label in labels] == ["PII.NonSensitive"]
    assert calls == [("1990-04-12", effective.value)]


@pytest.mark.parametrize("language", [ClassificationLanguage.en, ClassificationLanguage.any])
@pytest.mark.parametrize("first_key", ["dob", "created_at"])
def test_shared_nlp_memo_preserves_each_leaf_personal_context(shipped_pii, language, first_key, monkeypatch):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive", {"PersonalDateRecognizer"})
    tag.recognizers[0].recognizerConfig.root.supportedLanguage = language
    column = Column(name="payload", fullyQualifiedName="db.schema.table.payload", dataType=DataType.JSON)
    engine = load_nlp_engine(classification_language=ClassificationLanguage.en)
    engine_class = type(engine)
    original = engine_class.process_text
    calls = []

    def process(self, text, lang):
        calls.append((text, lang))
        return original(self, text, lang)

    monkeypatch.setattr(engine_class, "process_text", process)
    memo = {}
    text = "1990-04-12T01:02:03Z"
    second_key = "created_at" if first_key == "dob" else "dob"
    base_trace = None
    for keys in [(first_key,), (second_key,), (), (first_key,), (second_key,)]:
        analyzer = TagAnalyzer(tag, column, engine, language, nlp_artifacts_memo=memo)
        analysis = analyzer.analyze([text], value_contexts=[keys])
        assert bool(analysis.recognizer_results) == (keys == ("dob",))
        base = memo[("en", text)]
        assert not hasattr(base, "mapping_keys")
        if base_trace is None:
            base_trace = base.to_json()
        assert base.to_json() == base_trace
    assert calls == [(text, "en")]


@pytest.mark.parametrize(
    "value",
    [
        datetime.date(1990, 4, 12),
        datetime.datetime(1990, 4, 12, 1, 2, 3),
        datetime.datetime(1990, 4, 12, 1, 2, 3, tzinfo=datetime.timezone.utc),
        "April 12, 1990",
        "March 1990",
        "1990-04-12T01:02:03Z",
    ],
)
def test_default_processor_accepts_actual_personal_date_formats(shipped_pii, value):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive", {"PersonalDateRecognizer"})
    column = Column(name="dob", fullyQualifiedName="db.schema.table.dob", dataType=DataType.STRING)
    labels = _processor(classification, [tag]).create_column_tag_labels(column, [value])
    assert [label.tagFQN.root for label in labels] == ["PII.NonSensitive"]


@pytest.mark.parametrize("column_name,expected", [("geburtsdatum", []), ("dob", ["PII.NonSensitive"])])
def test_other_recognizer_context_does_not_qualify_personal_date(shipped_pii, column_name, expected):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive")
    for entry in tag.recognizers:
        if entry.recognizerConfig.root.name == Name.SpacyRecognizer:
            entry.recognizerConfig.root.context.append("geburtsdatum")
    column = Column(name=column_name, fullyQualifiedName=f"db.schema.table.{column_name}", dataType=DataType.STRING)
    labels = _processor(classification, [tag]).create_column_tag_labels(column, ["1990-04-12"])
    assert [label.tagFQN.root for label in labels] == expected


def test_custom_spacy_date_configuration_remains_generic():
    classification = ClassificationFactory.create(
        fqn="General",
        autoClassificationConfig__enabled=True,
        autoClassificationConfig__minimumConfidence=0.5,
        autoClassificationConfig__requireExplicitMatch=True,
    )
    tag = TagFactory.create(
        tag_name="Date",
        tag_classification=classification,
        autoClassificationEnabled=True,
        recognizers=[
            RecognizerFactory.create(
                name="SpacyRecognizer",
                target=Target.content,
                recognizerConfig=PredefinedRecognizerFactory.create(
                    name=Name.SpacyRecognizer, supportedEntities=["DATE_TIME"], context=[]
                ),
            )
        ],
    )
    column = Column(name="created_at", fullyQualifiedName="db.schema.table.created_at", dataType=DataType.STRING)
    labels = _processor(classification, [tag]).create_column_tag_labels(column, ["April 12, 1990"])
    assert [label.tagFQN.root for label in labels] == ["General.Date"]
    assert labels[0].metadata.recognizer.recognizerName == "SpacyRecognizer"


@pytest.mark.parametrize("column_name,expected", [("payload", []), ("secret", ["General.Code"])])
def test_mapping_keys_do_not_enter_other_recognizers_flat_context(column_name, expected):
    classification = ClassificationFactory.create(
        fqn="General",
        autoClassificationConfig__enabled=True,
        autoClassificationConfig__minimumConfidence=0.8,
        autoClassificationConfig__requireExplicitMatch=True,
    )
    tag = TagFactory.create(
        tag_name="Code",
        tag_classification=classification,
        autoClassificationEnabled=True,
        recognizers=[
            RecognizerFactory.create(
                name="CodePattern",
                target=Target.content,
                confidenceThreshold=0.8,
                recognizerConfig=PatternRecognizerFactory.create(
                    patterns=[PatternFactory.create(name="code", regex=r"ABC-123", score=0.6)],
                    context=["secret"],
                    supportedLanguage=ClassificationLanguage.en,
                ),
            )
        ],
    )
    column = Column(name=column_name, fullyQualifiedName=f"db.schema.table.{column_name}", dataType=DataType.JSON)
    labels = _processor(classification, [tag]).create_column_tag_labels(column, [{"secret": "ABC-123"}])
    assert [label.tagFQN.root for label in labels] == expected


def test_personal_date_keeps_relative_cardinality_projection(shipped_pii):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive", {"PersonalDateRecognizer"})
    column = Column(name="dob", fullyQualifiedName="db.schema.table.dob", dataType=DataType.JSON)
    processor = _processor(classification, [tag])
    assert processor.create_column_tag_labels(column, [{"dob": "1990-04-12"}] * 101) == []
    assert processor.create_column_tag_labels(column, ["1990-04-12"] * 101) == []


@pytest.mark.parametrize("language", [ClassificationLanguage.en, ClassificationLanguage.any])
def test_keyed_dates_preserve_original_spans_and_runtime_identity(shipped_pii, language):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive", {"PersonalDateRecognizer"})
    tag.recognizers[0].recognizerConfig.root.supportedLanguage = language
    column = Column(name="payload", fullyQualifiedName="db.schema.table.payload", dataType=DataType.JSON)
    analyzer = TagAnalyzer(tag, column, load_nlp_engine(), language)
    text = "1990-04-12T01:02:03Z"
    analysis = analyzer.analyze([text, text], value_contexts=[("created_at",), ("dob",)])
    assert analysis.recognizer_results
    assert {text[r.start : r.end] for r in analysis.recognizer_results} == {text}
    assert {r.recognition_metadata["recognizer_name"] for r in analysis.recognizer_results} == {
        "PersonalDateRecognizer"
    }
    assert all(r.analysis_explanation.recognizer == "PersonalDateRecognizer" for r in analysis.recognizer_results)


def test_invalid_personal_date_entity_configuration_does_not_abort_other_rules():
    classification = ClassificationFactory.create(
        fqn="General",
        autoClassificationConfig__enabled=True,
        autoClassificationConfig__minimumConfidence=0.5,
        autoClassificationConfig__requireExplicitMatch=True,
    )
    tag = TagFactory.create(
        tag_name="Contact",
        tag_classification=classification,
        autoClassificationEnabled=True,
        recognizers=[
            RecognizerFactory.create(
                name=name.value,
                target=Target.content,
                recognizerConfig=PredefinedRecognizerFactory.create(name=name, context=[], supportedEntities=entities),
            )
            for name, entities in [(Name.PersonalDateRecognizer, ["PERSON"]), (Name.EmailRecognizer, [])]
        ],
    )
    column = Column(name="notes", fullyQualifiedName="db.schema.table.notes", dataType=DataType.STRING)
    labels = _processor(classification, [tag]).create_column_tag_labels(column, ["alice@example.com"])
    assert [label.tagFQN.root for label in labels] == ["General.Contact"]
    assert labels[0].metadata.recognizer.recognizerName == "EmailRecognizer"


@pytest.mark.parametrize(
    "timestamp",
    [
        "1990-04-12T01:02:xx",
        "1990-04-12T01:02:03.abc",
        "1990-04-12T01:02:03Z.invalid",
        "1990-04-12 01:02:xx",
        "1990-04-12T01:02:.abc",
        "1990-04-12T01:02:dob",
    ],
)
@pytest.mark.parametrize("evidence_source", ["label", "column", "mapping"])
def test_default_personal_date_processor_rejects_malformed_timestamp_tokens(shipped_pii, timestamp, evidence_source):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive", {"PersonalDateRecognizer"})
    column_name = "dob" if evidence_source == "column" else "notes"
    sample = (
        {"dob": timestamp}
        if evidence_source == "mapping"
        else (f"dob: {timestamp}" if evidence_source == "label" else timestamp)
    )
    column = Column(name=column_name, fullyQualifiedName=f"db.schema.table.{column_name}", dataType=DataType.STRING)
    assert _processor(classification, [tag]).create_column_tag_labels(column, [sample]) == []


@pytest.mark.parametrize(
    "text",
    [
        "1990-04-12:dob",
        "1990-04-12:date of birth",
        "1990-04-12=dob",
        "dob:1990-04-12",
        "date of birth:1990-04-12",
        "dob=1990-04-12",
    ],
)
def test_default_personal_date_processor_accepts_unspaced_label_separators(shipped_pii, text):
    classification = _shipped_classification(shipped_pii)
    tag = _shipped_tag(shipped_pii, classification, "NonSensitive", {"PersonalDateRecognizer"})
    column = Column(name="notes", fullyQualifiedName="db.schema.table.notes", dataType=DataType.STRING)
    labels = _processor(classification, [tag]).create_column_tag_labels(column, [text])
    assert [label.tagFQN.root for label in labels] == ["PII.NonSensitive"]
    assert labels[0].metadata.recognizer.recognizerName == "PersonalDateRecognizer"
