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
Tests for PresidioRecognizerFactory and RecognizerRegistry
"""

import re
from unittest.mock import patch
from uuid import uuid4

import pytest
from presidio_analyzer import EntityRecognizer, PatternRecognizer
from presidio_analyzer.nlp_engine import NlpArtifacts

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.type.classificationLanguages import (
    ClassificationLanguage,
)
from metadata.generated.schema.type.contextRecognizer import ContextRecognizer
from metadata.generated.schema.type.customRecognizer import CustomRecognizer
from metadata.generated.schema.type.exactTermsRecognizer import ExactTermsRecognizer
from metadata.generated.schema.type.patternRecognizer import (
    PatternRecognizer as PatternRecognizerConfig,
)
from metadata.generated.schema.type.predefinedRecognizer import (
    Name as PredefinedRecognizerName,
)
from metadata.generated.schema.type.predefinedRecognizer import PredefinedRecognizer
from metadata.generated.schema.type.recognizer import Recognizer, RecognizerConfig
from metadata.generated.schema.type.recognizers.patterns import Pattern
from metadata.generated.schema.type.recognizers.regexFlags import RegexFlags
from metadata.pii.algorithms.presidio_recognizer_factory import (
    PresidioRecognizerFactory,
    RecognizerRegistry,
)


class TestPresidioRecognizerFactory:
    def test_create_recognizer_disabled(self):
        """Test that disabled recognizers return None"""
        recognizer_config = Recognizer(
            name="test_recognizer",
            enabled=False,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage="en",
                )
            ),
        )

        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Test")
        assert result is None

    def test_create_pattern_recognizer(self):
        """Test creating a pattern recognizer"""
        patterns = [
            Pattern(
                name="email_pattern",
                regex=r"[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}",
                score=0.9,
            )
        ]

        recognizer_config = Recognizer(
            name="email_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=patterns,
                    supportedLanguage=ClassificationLanguage.en,
                    regexFlags=RegexFlags(),
                    context=[],
                )
            ),
        )

        tag_fqn = "PII.EmailAddress"
        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, tag_fqn)

        assert isinstance(result, PatternRecognizer)
        assert result.supported_entities == [tag_fqn]
        assert result.supported_language == ClassificationLanguage.en.value
        assert result.name == "email_recognizer"
        assert len(result.patterns) == 1
        assert result.patterns[0].name == "email_pattern"
        assert result.patterns[0].score == 0.9
        assert result.global_regex_flags == re.IGNORECASE | re.DOTALL | re.MULTILINE

    def test_create_exact_terms_recognizer(self):
        """Test creating an exact terms recognizer"""
        exact_terms = ["secret123", "api-key-456", "token789"]

        recognizer_config = Recognizer(
            name="exact_terms_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=ExactTermsRecognizer(
                    type="exact_terms",
                    exactTerms=exact_terms,
                    supportedLanguage=ClassificationLanguage.en,
                    regexFlags=RegexFlags(),
                )
            ),
        )

        tag_fqn = "PII.Sensitive"
        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, tag_fqn)

        assert isinstance(result, PatternRecognizer)
        assert result.supported_entities == [tag_fqn]
        assert len(result.patterns) == 3

        for value, pattern in zip(exact_terms, result.patterns):  # noqa: B905
            assert pattern.name == f"exact_term_{value}"
            assert pattern.regex == re.escape(value)
            assert pattern.score == 0.9

    def test_create_context_recognizer(self):
        """Test creating a context recognizer"""
        context_words = ["password", "secret", "credential"]

        recognizer_config = Recognizer(
            name="context_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=ContextRecognizer(
                    type="context",
                    contextWords=context_words,
                    supportedLanguage=ClassificationLanguage.en,
                    minScore=0.4,
                    maxScore=0.8,
                )
            ),
        )

        tag_fqn = "PII.Sensitive"
        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, tag_fqn)

        assert isinstance(result, PatternRecognizer)
        assert result.supported_entities == [tag_fqn]
        assert len(result.patterns) == 3

        for word, pattern in zip(context_words, result.patterns):  # noqa: B905
            assert pattern.name == f"context_{word}"
            assert abs(pattern.score - 0.6) < 0.0001  # (0.4 + 0.8) / 2

    @pytest.mark.parametrize(
        ("context_word", "text", "expected_match"),
        [
            ("c++", "c++ developer", "c++ developer"),
            ("id (internal", "id (internal 42", "id (internal 42"),
            ("a.k.a", "aXkXa smith", None),
        ],
    )
    def test_context_words_are_matched_literally(self, context_word, text, expected_match):
        recognizer_config = Recognizer(
            name="context_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=ContextRecognizer(
                    type="context",
                    contextWords=[context_word],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Sensitive")

        assert isinstance(result, PatternRecognizer)
        matches = [text[r.start : r.end] for r in result.analyze(text, entities=["PII.Sensitive"])]
        assert matches == ([expected_match] if expected_match else [])

    def test_context_recognizer_keeps_zero_min_score(self):
        recognizer_config = Recognizer(
            name="context_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=ContextRecognizer(
                    type="context",
                    contextWords=["secret"],
                    supportedLanguage=ClassificationLanguage.en,
                    minScore=0.0,
                    maxScore=0.4,
                )
            ),
        )

        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Sensitive")

        assert isinstance(result, PatternRecognizer)
        assert result.patterns[0].score == pytest.approx(0.2)

    @pytest.mark.parametrize(
        "patterns",
        [
            pytest.param([Pattern(name="badge", regex=r"EMP-(\d{6}", score=0.8)], id="invalid-regex"),
            pytest.param([], id="no-patterns"),
        ],
    )
    def test_pattern_recognizer_presidio_cannot_build_is_skipped(self, patterns):
        recognizer_config = Recognizer(
            name="badge_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=patterns,
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage="en",
                )
            ),
        )

        assert PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Sensitive") is None

    def test_create_custom_recognizer(self):
        """Test that custom recognizers return None with a warning"""
        recognizer_config = Recognizer(
            name="custom_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=CustomRecognizer(
                    type="custom",
                    validatorFunction="def validate(text): return True",
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Person")
        assert result is None

    def test_create_predefined_recognizer(self):
        """Test creating a predefined recognizer"""
        recognizer_config = Recognizer(
            name="email_predefined",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=PredefinedRecognizer(
                    type="predefined",
                    name=PredefinedRecognizerName.EmailRecognizer,
                    supportedLanguage=ClassificationLanguage.en,
                    context=["email", "mail"],
                )
            ),
        )

        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "Some.Tag")

        assert isinstance(result, EntityRecognizer)
        assert result.supported_entities == ["EMAIL_ADDRESS"]
        assert result.supported_language == "en"
        assert result.context == ["email", "mail"]

    @pytest.mark.parametrize(
        ("name", "language", "text", "expected", "entity", "expected_score"),
        [
            (
                PredefinedRecognizerName.CreditCardRecognizer,
                ClassificationLanguage.es,
                "Card 4111-1111-1111-1111 issued",
                "4111-1111-1111-1111",
                "CREDIT_CARD",
                1.0,
            ),
            (
                PredefinedRecognizerName.UrlRecognizer,
                ClassificationLanguage.en,
                "Visit https://example.org/a?x=1",
                "https://example.org/a?x=1",
                "URL",
                0.6,
            ),
            (
                PredefinedRecognizerName.IpRecognizer,
                ClassificationLanguage.en,
                "IP 2001:db8::1",
                "2001:db8::1",
                "IP_ADDRESS",
                0.6,
            ),
        ],
    )
    def test_configured_predefined_candidate_spans(self, name, language, text, expected, entity, expected_score):
        config = Recognizer(
            name=f"configured_{name.value}",
            enabled=True,
            confidenceThreshold=0.6,
            recognizerConfig=RecognizerConfig(
                root=PredefinedRecognizer(
                    type="predefined",
                    name=name,
                    supportedLanguage=language,
                    context=["customer"],
                )
            ),
        )
        recognizer = PresidioRecognizerFactory.create_recognizer(config, "PII.Test")

        assert recognizer is not None
        assert recognizer.supported_language == language.value
        assert recognizer.context == ["customer"]
        assert recognizer.supported_entities == [entity]
        results = recognizer.analyze(text, [entity])
        assert [(text[result.start : result.end], result.score) for result in results] == [(expected, expected_score)]

    def test_create_predefined_recognizer_invalid_name(self):
        """Test that invalid predefined recognizer names return None"""
        recognizer_config = Recognizer(
            name="invalid_predefined",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=PredefinedRecognizer(
                    type="predefined",
                    name=PredefinedRecognizerName.EmailRecognizer,
                )
            ),
        )

        recognizer_config.recognizerConfig.root.name = "InvalidRecognizer"

        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "Some.Tag")
        assert result is None

    @pytest.mark.parametrize(
        "regex_flags, expected",
        (
            (
                RegexFlags(
                    ignoreCase=True,
                    dotAll=True,
                    multiline=True,
                ),
                re.IGNORECASE | re.DOTALL | re.MULTILINE,
            ),
            (
                None,
                re.IGNORECASE | re.DOTALL | re.MULTILINE,
            ),
            (
                RegexFlags(
                    ignoreCase=True,
                    dotAll=True,
                    multiline=False,
                ),
                re.IGNORECASE | re.DOTALL,
            ),
            (
                RegexFlags(
                    ignoreCase=True,
                    dotAll=False,
                    multiline=True,
                ),
                re.IGNORECASE | re.MULTILINE,
            ),
            (
                RegexFlags(
                    ignoreCase=False,
                    dotAll=True,
                    multiline=True,
                ),
                re.DOTALL | re.MULTILINE,
            ),
            (
                RegexFlags(
                    ignoreCase=True,
                    dotAll=False,
                    multiline=False,
                ),
                re.IGNORECASE,
            ),
            (
                RegexFlags(
                    ignoreCase=False,
                    dotAll=True,
                    multiline=False,
                ),
                re.DOTALL,
            ),
            (
                RegexFlags(
                    ignoreCase=False,
                    dotAll=False,
                    multiline=True,
                ),
                re.MULTILINE,
            ),
            (
                RegexFlags(
                    ignoreCase=False,
                    dotAll=False,
                    multiline=False,
                ),
                0,
            ),
        ),
    )
    def test_get_regex_flags_custom(self, regex_flags: RegexFlags, expected: int):
        """Test custom regex flags"""
        assert PresidioRecognizerFactory._get_regex_flags(regex_flags) is expected

    def test_create_recognizers_for_tag_disabled(self):
        """Test that disabled tags return empty list"""
        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            autoClassificationEnabled=False,
            recognizers=[],
        )

        recognizers = PresidioRecognizerFactory.create_recognizers_for_tag(tag)
        assert recognizers == []

    def test_create_recognizers_for_tag_no_recognizers(self):
        """Test that tags without recognizers return empty list"""
        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            autoClassificationEnabled=True,
            recognizers=None,
        )

        recognizers = PresidioRecognizerFactory.create_recognizers_for_tag(tag)
        assert recognizers == []

    def test_create_recognizers_for_tag_multiple(self):
        """Test creating multiple recognizers for a tag"""
        recognizer1 = Recognizer(
            name="recognizer1",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="test", regex=r"test@example\.com", score=0.8)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        recognizer2 = Recognizer(
            name="recognizer2",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=ExactTermsRecognizer(
                    type="exact_terms",
                    exactTerms=["secret"],
                    supportedLanguage=ClassificationLanguage.en,
                    regexFlags=RegexFlags(),
                )
            ),
        )

        recognizer3 = Recognizer(
            name="recognizer3",
            enabled=False,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            fullyQualifiedName="test_tag",
            autoClassificationEnabled=True,
            recognizers=[recognizer1, recognizer2, recognizer3],
        )

        recognizers = PresidioRecognizerFactory.create_recognizers_for_tag(tag)

        assert len(recognizers) == 2
        assert all(isinstance(r, EntityRecognizer) for r in recognizers)

    def test_create_recognizer_always_applies_enhance_using_context(self):
        """enhance_using_context is called for every enabled recognizer regardless of threshold"""
        recognizer_config = Recognizer(
            name="pattern_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="token", regex=r"TOKEN-\d+", score=0.7)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        with patch(
            "metadata.pii.algorithms.presidio_recognizer_factory.enhance_using_context",
            wraps=lambda r: r,
        ) as mock_enhance:
            result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Token")

        assert result is not None
        mock_enhance.assert_called_once()

    def test_create_recognizer_applies_confidence_threshold_after_content_enhancement(
        self,
    ):
        """Results with a score below confidenceThreshold are filtered out by analyze"""
        recognizer_config = Recognizer(
            name="low_score_recognizer",
            enabled=True,
            confidenceThreshold=0.8,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="token", regex=r"TOKEN-\d+", score=0.5)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Token")

        assert result is not None
        nlp_artifacts = NlpArtifacts(
            entities=[],
            tokens=[],
            tokens_indices=[],
            lemmas=[],
            nlp_engine=None,
            language="en",
        )
        matches = result.analyze("TOKEN-123", ["PII.Token"], nlp_artifacts)
        assert len(matches) == 1

        matches = result.enhance_using_context("TOKEN-123", matches, [], nlp_artifacts, [])
        assert matches == []

    def test_create_recognizer_no_threshold_filtering_when_not_set(self):
        """When confidenceThreshold is None, analyze returns all pattern matches regardless of score"""
        recognizer_config = Recognizer(
            name="low_score_recognizer",
            enabled=True,
            confidenceThreshold=None,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="token", regex=r"TOKEN-\d+", score=0.3)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Token")

        assert result is not None
        nlp_artifacts = NlpArtifacts(
            entities=[],
            tokens=[],
            tokens_indices=[],
            lemmas=[],
            nlp_engine=None,
            language="en",
        )
        matches = result.analyze("TOKEN-123", ["PII.Token"], nlp_artifacts)
        assert len(matches) == 1
        assert matches[0].score == pytest.approx(0.3)

    def test_create_recognizer_disabled_returns_none_without_decorating(self):
        """Disabled recognizers return None before any decorators are applied"""
        recognizer_config = Recognizer(
            name="disabled_recognizer",
            enabled=False,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="token", regex=r"TOKEN-\d+", score=0.9)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        with (
            patch("metadata.pii.algorithms.presidio_recognizer_factory.enhance_using_context") as mock_enhance,
            patch("metadata.pii.algorithms.presidio_recognizer_factory.decorate_recognizer") as mock_decorate,
        ):
            result = PresidioRecognizerFactory.create_recognizer(recognizer_config, "PII.Token")

        assert result is None
        mock_enhance.assert_not_called()
        mock_decorate.assert_not_called()


class TestRecognizerRegistry:
    def test_register_tag_recognizers_disabled(self):
        """Test that disabled tags are not registered"""
        registry = RecognizerRegistry()

        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            fullyQualifiedName="category.test_tag",
            autoClassificationEnabled=False,
        )

        registry.register_tag_recognizers(tag)

        assert "category.test_tag" not in registry.recognizers
        assert "category.test_tag" not in registry.tag_priority
        assert "category.test_tag" not in registry.tag_confidence_threshold

    def test_register_tag_recognizers_enabled(self):
        """Test registering recognizers for an enabled tag"""
        registry = RecognizerRegistry()

        recognizer = Recognizer(
            name="test_recognizer",
            enabled=True,
            confidenceThreshold=0.7,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="email", regex=r"[\w\.]+@example\.com", score=0.9)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            fullyQualifiedName="category.test_tag",
            autoClassificationEnabled=True,
            autoClassificationPriority=60,
            recognizers=[recognizer],
        )

        registry.register_tag_recognizers(tag)

        assert "category.test_tag" in registry.recognizers
        assert len(registry.recognizers["category.test_tag"]) == 1
        assert registry.tag_priority["category.test_tag"] == 60
        assert registry.tag_confidence_threshold["category.test_tag"] == 0.7

    def test_get_recognizers_for_tag(self):
        """Test getting recognizers for a specific tag"""
        registry = RecognizerRegistry()

        recognizer = Recognizer(
            name="test_recognizer",
            enabled=True,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="test", regex=r"test", score=0.8)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            fullyQualifiedName="category.test_tag",
            autoClassificationEnabled=True,
            recognizers=[recognizer],
        )

        registry.register_tag_recognizers(tag)

        recognizers = registry.get_recognizers_for_tag("category.test_tag")
        assert len(recognizers) == 1
        assert isinstance(recognizers[0], EntityRecognizer)

        empty_recognizers = registry.get_recognizers_for_tag("nonexistent.tag")
        assert empty_recognizers == []

    def test_get_all_recognizers(self):
        """Test getting all recognizers from registry"""
        registry = RecognizerRegistry()

        tag1 = Tag(
            id=str(uuid4()),
            name="tag1",
            description="Tag 1",
            fullyQualifiedName="category.tag1",
            autoClassificationEnabled=True,
            recognizers=[
                Recognizer(
                    name="recognizer1",
                    enabled=True,
                    recognizerConfig=RecognizerConfig(
                        root=PatternRecognizerConfig(
                            type="pattern",
                            patterns=[Pattern(name="test1", regex=r"test1", score=0.8)],
                            regexFlags=RegexFlags(),
                            context=[],
                            supportedLanguage=ClassificationLanguage.en,
                        )
                    ),
                )
            ],
        )

        tag2 = Tag(
            id=str(uuid4()),
            name="tag2",
            description="Tag 2",
            fullyQualifiedName="category.tag2",
            autoClassificationEnabled=True,
            recognizers=[
                Recognizer(
                    name="recognizer2",
                    enabled=True,
                    recognizerConfig=RecognizerConfig(
                        root=PatternRecognizerConfig(
                            type="pattern",
                            patterns=[Pattern(name="test2", regex=r"test2", score=0.8)],
                            regexFlags=RegexFlags(),
                            context=[],
                            supportedLanguage=ClassificationLanguage.en,
                        )
                    ),
                )
            ],
        )

        registry.register_tag_recognizers(tag1)
        registry.register_tag_recognizers(tag2)

        all_recognizers = registry.get_all_recognizers()
        assert len(all_recognizers) == 2
        assert all(isinstance(r, EntityRecognizer) for r in all_recognizers)

    def test_get_tag_priority(self):
        """Test getting tag priority"""
        registry = RecognizerRegistry()

        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            fullyQualifiedName="category.test_tag",
            autoClassificationEnabled=True,
            autoClassificationPriority=75,
            recognizers=[],
        )

        registry.register_tag_recognizers(tag)

        priority = registry.get_tag_priority("category.test_tag")
        assert priority == 75

        default_priority = registry.get_tag_priority("nonexistent.tag")
        assert default_priority == 50

    def test_get_tag_confidence_threshold(self):
        """Test getting minimum confidence threshold for a tag"""
        registry = RecognizerRegistry()

        recognizer1 = Recognizer(
            name="recognizer1",
            enabled=True,
            confidenceThreshold=0.8,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="test", regex=r"test", score=0.8)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        recognizer2 = Recognizer(
            name="recognizer2",
            enabled=True,
            confidenceThreshold=0.5,
            recognizerConfig=RecognizerConfig(
                root=PatternRecognizerConfig(
                    type="pattern",
                    patterns=[Pattern(name="test", regex=r"test", score=0.8)],
                    regexFlags=RegexFlags(),
                    context=[],
                    supportedLanguage=ClassificationLanguage.en,
                )
            ),
        )

        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            fullyQualifiedName="category.test_tag",
            autoClassificationEnabled=True,
            recognizers=[recognizer1, recognizer2],
        )

        registry.register_tag_recognizers(tag)

        threshold = registry.get_tag_confidence_threshold("category.test_tag")
        assert threshold == 0.5

        default_threshold = registry.get_tag_confidence_threshold("nonexistent.tag")
        assert default_threshold == 0.6

    def test_confidence_threshold_no_recognizers(self):
        """Test confidence threshold when tag has no recognizers"""
        registry = RecognizerRegistry()

        tag = Tag(
            id=str(uuid4()),
            name="test_tag",
            description="Test tag",
            fullyQualifiedName="category.test_tag",
            autoClassificationEnabled=True,
            recognizers=[],
        )

        registry.register_tag_recognizers(tag)

        threshold = registry.get_tag_confidence_threshold("category.test_tag")
        assert threshold == 1.0


@pytest.mark.parametrize("language", [ClassificationLanguage.en, ClassificationLanguage.any, ClassificationLanguage.de])
def test_local_personal_date_factory_preserves_configuration(language):
    from metadata.pii.algorithms.personal_date_recognizer import PersonalDateRecognizer

    config = Recognizer(
        name="personal-date",
        enabled=True,
        confidenceThreshold=0.8,
        recognizerConfig=RecognizerConfig(
            root=PredefinedRecognizer(
                type="predefined",
                name=PredefinedRecognizerName.PersonalDateRecognizer,
                context=["geburtsdatum"],
                supportedLanguage=language,
                supportedEntities=["DATE_TIME"],
            )
        ),
    )
    rec = PresidioRecognizerFactory.create_recognizer(config)
    assert isinstance(rec, PersonalDateRecognizer)
    assert rec.name == "PersonalDateRecognizer"
    assert rec.supported_language == language.value
    assert rec.context == ["geburtsdatum"]
    assert rec.supported_entities == ["DATE_TIME"]


def test_generic_date_factory_remains_independent():
    from metadata.pii.algorithms.presidio_utils import ValidatedDateRecognizer

    config = Recognizer(
        name="generic-date",
        enabled=True,
        recognizerConfig=RecognizerConfig(
            root=PredefinedRecognizer(type="predefined", name=PredefinedRecognizerName.DateRecognizer)
        ),
    )
    rec = PresidioRecognizerFactory.create_recognizer(config)
    assert type(rec) is ValidatedDateRecognizer
    assert rec.name == "DateRecognizer"
    assert rec.supported_entities == ["DATE_TIME"]


@pytest.mark.parametrize("entities", [["PERSON"], ["DATE_TIME", "PERSON"]])
def test_factory_skips_unsupported_local_personal_date_entities(entities, caplog):
    config = Recognizer(
        name="invalid-personal-date",
        enabled=True,
        recognizerConfig=RecognizerConfig(
            root=PredefinedRecognizer(
                type="predefined", name=PredefinedRecognizerName.PersonalDateRecognizer, supportedEntities=entities
            )
        ),
    )
    assert PresidioRecognizerFactory.create_recognizer(config) is None
    assert "DATE_TIME" in caplog.text
