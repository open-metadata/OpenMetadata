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
Unit tests for PII classifiers
"""

from collections import Counter
from contextlib import contextmanager
from unittest.mock import Mock, patch

import pytest
from dirty_equals import HasAttributes, IsFloat, IsInstance, IsNumeric
from presidio_analyzer import AnalysisExplanation, RecognizerResult
from presidio_analyzer.nlp_engine import NlpEngine

from _openmetadata_testutils.factories.metadata.generated.schema.entity.classification.tag import (
    TagFactory,
)
from _openmetadata_testutils.factories.metadata.generated.schema.type.recognizer import (
    PatternFactory,
    PatternRecognizerFactory,
    PredefinedRecognizerFactory,
    RecognizerFactory,
)
from metadata.generated.schema.entity.classification.classification import (
    Classification,
)
from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.table import Column, ColumnName, DataType
from metadata.generated.schema.type.basic import EntityName
from metadata.generated.schema.type.classificationLanguages import (
    ClassificationLanguage,
)
from metadata.generated.schema.type.piiEntity import PIIEntity
from metadata.generated.schema.type.predefinedRecognizer import Name
from metadata.generated.schema.type.recognizer import RecognizerException, Target
from metadata.pii.algorithms import presidio_constants
from metadata.pii.algorithms.presidio_utils import load_nlp_engine
from metadata.pii.algorithms.tag_scoring import ScoreTagsForColumnService, TagScorer
from metadata.pii.models import ScoredTag
from metadata.pii.tag_analyzer import TagAnalysis, TagAnalyzer


@contextmanager
def record_parses(engine):
    parsed = []
    engine_class = type(engine)
    process_text = engine_class.process_text
    process_batch = engine_class.process_batch

    def single(self, text, language):
        parsed.append(text)
        return process_text(self, text, language)

    def batch(self, texts, language, **kwargs):
        parsed.extend(texts)
        yield from process_batch(self, texts, language, **kwargs)

    with (
        patch.object(engine_class, "process_text", single),
        patch.object(engine_class, "process_batch", batch),
    ):
        yield parsed


class TestTagScorer:
    """Test the TagClassifier with TagAnalyzers"""

    @pytest.fixture
    def nlp_engine(self):
        """Create NLP engine for testing"""
        engine = Mock(spec=NlpEngine)
        engine.process_batch.side_effect = lambda texts, language, **kwargs: (
            (text, engine.process_text(text, language)) for text in texts
        )
        return engine

    @pytest.fixture
    def column_to_ignore(self) -> Column:
        return Column(
            name=ColumnName(root="ignore_column"),
            displayName="Ignore this column",
            dataType=DataType.STRING,
            fullyQualifiedName="test.table.ignore_column",
        )

    @pytest.fixture
    def column_to_analyze(self) -> Column:
        return Column(
            name=ColumnName(root="analyze_column"),
            displayName="Analyze this column",
            dataType=DataType.STRING,
            fullyQualifiedName="test.table.analyze_column",
        )

    @pytest.fixture
    def email_tag(self, column_to_ignore: Column, pii_classification: Classification) -> Tag:
        """Create email tag for testing"""
        email_pattern = PatternFactory.create(
            name="Email pattern",
            regex="[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}",
            score=0.9,
        )
        email_pattern_recognizer = PatternRecognizerFactory.create(
            patterns=[email_pattern],
            context=[],
            supportedLanguage=ClassificationLanguage.en,
        )
        email_recognizer = RecognizerFactory.create(
            name="EmailRecognizer",
            description="Recognizes email addresses",
            recognizerConfig=email_pattern_recognizer,
            confidenceThreshold=0.7,
            exceptionList=[
                RecognizerException(
                    entityLink="<#E::table::test.table::columns::ignore_column>",
                    reason="Not my style",
                )
            ],
            target=Target.content,
        )

        column_name_pattern = PatternFactory.create(
            name="Email pattern",
            regex="^email_address$",
            score=0.9,
        )
        column_name_pattern_recognizer = PatternRecognizerFactory.create(
            patterns=[column_name_pattern],
            context=[],
            supportedLanguage=ClassificationLanguage.en,
        )
        column_name_recognizer = RecognizerFactory.create(
            name="EmailColumnNameRecognizer",
            description="Recognizes email address columns",
            recognizerConfig=column_name_pattern_recognizer,
            confidenceThreshold=0.7,
            exceptionList=[],
            target=Target.column_name,
        )

        return TagFactory.create(
            tag_name="EmailTag",
            tag_classification=pii_classification,
            autoClassificationEnabled=True,
            recognizers=[email_recognizer, column_name_recognizer],
            description="Tag for email addresses",
        )

    @pytest.fixture
    def phone_tag(self, pii_classification: Classification) -> Tag:
        """Create phone tag for testing"""
        phone_pattern = PatternFactory.create(
            name="US Phone pattern",
            regex="\\b\\d{3}[-.]?\\d{3}[-.]?\\d{4}\\b",
            score=0.85,
        )
        phone_pattern_recognizer = PatternRecognizerFactory.create(
            patterns=[phone_pattern],
            context=[],
            supportedLanguage=ClassificationLanguage.en,
        )
        phone_recognizer = RecognizerFactory.create(
            name="PhoneRecognizer",
            description="Recognizes phone numbers",
            recognizerConfig=phone_pattern_recognizer,
            confidenceThreshold=0.6,
            exceptionList=[],
            target=Target.content,
        )

        return TagFactory.create(
            tag_name="PhoneTag",
            tag_classification=pii_classification,
            autoClassificationEnabled=True,
            recognizers=[phone_recognizer],
            description="Tag for phone numbers",
        )

    @pytest.fixture
    def tag_analyzers(self, email_tag, phone_tag, column_to_analyze, nlp_engine):
        """Create tag analyzers for testing"""
        return [
            TagAnalyzer(tag=email_tag, column=column_to_analyze, nlp_engine=nlp_engine),
            TagAnalyzer(tag=phone_tag, column=column_to_analyze, nlp_engine=nlp_engine),
        ]

    @pytest.fixture
    def classifier(self, tag_analyzers):
        """Create a TagClassifier instance with tag analyzers"""
        return TagScorer(
            tag_analyzers=tag_analyzers,
            score_cutoff=0.1,
            relative_cardinality_cutoff=0.01,
        )

    def test_classify_email_with_tag_analyzer(self, classifier, email_tag):
        """Test classification with email data using TagAnalyzer"""
        sample_data = [
            "john.doe@example.com",
            "jane.smith@test.org",
            "bob@company.co.uk",
        ]

        scores = classifier.predict_scores(sample_data, run_column_analysis=True)

        assert len(scores) == 1
        scored_tag = scores[0]

        # Should detect emails through tag analyzer
        assert scored_tag == IsInstance(ScoredTag) & HasAttributes(
            tag=IsInstance(Tag)
            & HasAttributes(
                name=EntityName(root="EmailTag"),
                fullyQualifiedName="PII.EmailTag",
            ),
            score=IsNumeric(gt=0.5),
        )

    def test_classify_phone_with_tag_analyzer(self, classifier, phone_tag):
        """Test classification with phone data using TagAnalyzer"""
        sample_data = ["555-123-4567", "555.987.6543", "5551234567"]

        scores = classifier.predict_scores(sample_data, run_column_analysis=True)

        assert len(scores) == 1
        scored_tag = scores[0]

        # Should detect emails through tag analyzer
        assert scored_tag == IsInstance(ScoredTag) & HasAttributes(
            tag=IsInstance(Tag)
            & HasAttributes(
                name=EntityName(root="PhoneTag"),
                fullyQualifiedName="PII.PhoneTag",
            ),
            score=IsNumeric(gt=0.5),
        )

    @pytest.mark.parametrize(
        "patterns, language",
        [
            pytest.param(
                [PatternFactory.build(name="Badge", regex=r"EMP-(\d{6}")],
                ClassificationLanguage.en,
                id="invalid-regex",
            ),
            pytest.param([], ClassificationLanguage.en, id="no-patterns"),
            # Too deeply nested to compile; the recognizer is not even for the language analyzed.
            pytest.param(
                [PatternFactory.build(name="Badge", regex="(" * 350 + "a" + ")" * 350)],
                ClassificationLanguage.de,
                id="too-deeply-nested-other-language",
            ),
            pytest.param(
                [PatternFactory.build(name="Badge", regex="(" * 350 + "a" + ")" * 350)],
                ClassificationLanguage.en,
                id="too-deeply-nested",
            ),
        ],
    )
    def test_broken_recognizer_does_not_drop_other_tags(
        self, email_tag, general_classification, column_to_analyze, nlp_engine, patterns, language
    ):
        broken_tag = TagFactory.create(
            tag_name="BadgeTag",
            tag_classification=general_classification,
            autoClassificationEnabled=True,
            recognizers=[
                RecognizerFactory.create(
                    name="BadgeRecognizer",
                    recognizerConfig=PatternRecognizerFactory.create(
                        patterns=patterns,
                        context=[],
                        supportedLanguage=language,
                    ),
                    target=Target.content,
                )
            ],
        )
        classifier = TagScorer(
            tag_analyzers=[
                TagAnalyzer(tag=email_tag, column=column_to_analyze, nlp_engine=nlp_engine),
                TagAnalyzer(tag=broken_tag, column=column_to_analyze, nlp_engine=nlp_engine),
            ],
        )

        scores = classifier.predict_scores(["john.doe@example.com", "jane.smith@test.org"])

        assert [scored_tag.tag.fullyQualifiedName for scored_tag in scores] == ["PII.EmailTag"]

    def test_empty_data_returns_empty(self, classifier):
        """Test that empty data returns empty scores"""
        scores = classifier.predict_scores([])
        assert scores == []

    def test_low_cardinality_returns_empty(self, classifier):
        """Test that low cardinality data returns empty scores"""
        sample_data = ["same_value"] * 100
        scores = classifier.predict_scores(sample_data)
        assert scores == []

    def test_mixed_data_detection(self, classifier):
        """Test detection of mixed PII types"""
        sample_data = [
            "Contact John at john@example.com",
            "Call Jane at 555-123-4567",
            "Email support@company.org or call 555.987.6543",
        ]

        scores = classifier.predict_scores(sample_data, run_column_analysis=True)

        # Should detect patterns through tag analyzers
        assert len(scores) > 0

    def test_score_cutoff_filtering(self, tag_analyzers):
        """Test that scores below cutoff are filtered"""
        high_cutoff_classifier = TagScorer(
            tag_analyzers=tag_analyzers,
            score_cutoff=0.95,
            relative_cardinality_cutoff=0.01,
        )

        sample_data = ["maybe an email@somewhere", "could be phone 123456"]
        scored_tags = high_cutoff_classifier.predict_scores(sample_data, run_column_analysis=True)

        # With such a high cutoff, weak matches should be filtered
        assert len(scored_tags) == 0 or all(scored_tag.score >= 0.95 for scored_tag in scored_tags)

    def test_column_name_only_classifies_independently(self, email_tag, nlp_engine):
        """Column name recognizer fires on its own without any sample data."""
        column = Column(
            name=ColumnName(root="email_address"),
            dataType=DataType.STRING,
            fullyQualifiedName="test.table.email_address",
        )
        analyzer = TagAnalyzer(tag=email_tag, column=column, nlp_engine=nlp_engine)
        scorer = TagScorer(tag_analyzers=[analyzer], score_cutoff=0.1)

        scores = scorer.predict_scores([], run_column_analysis=True)

        assert len(scores) == 1
        assert scores[0] == IsInstance(ScoredTag) & HasAttributes(
            tag=IsInstance(Tag) & HasAttributes(name=EntityName(root="EmailTag")),
            score=IsNumeric(gt=0.5),
        )

    @pytest.mark.parametrize("language", [ClassificationLanguage.en, ClassificationLanguage.any])
    def test_sample_values_are_parsed_once_across_tags(self, email_tag, phone_tag, column_to_analyze, language):
        nlp_engine = load_nlp_engine()
        sample_data = ["john@example.com", "555-123-4567", "john@example.com", "plain text"]

        with record_parses(nlp_engine) as parsed_texts:
            scored = ScoreTagsForColumnService(nlp_engine=nlp_engine, language=language)(
                column_to_analyze, sample_data, [email_tag, phone_tag]
            )

        assert {s.tag.name.root for s in scored} == {"EmailTag", "PhoneTag"}
        assert sorted(parsed_texts) == sorted({*sample_data, column_to_analyze.name.root})

    def test_list_valued_samples_are_parsed_once_per_element(self, email_tag, phone_tag, column_to_analyze):
        nlp_engine = load_nlp_engine()
        sample_data = [["john@example.com", "555-123-4567"], ["john@example.com"], None]

        with record_parses(nlp_engine) as parsed_texts:
            scored = ScoreTagsForColumnService(nlp_engine=nlp_engine)(
                column_to_analyze, sample_data, [email_tag, phone_tag]
            )

        assert {s.tag.name.root for s in scored} == {"EmailTag", "PhoneTag"}
        assert sorted(parsed_texts) == sorted({"john@example.com", "555-123-4567", column_to_analyze.name.root})

    def test_values_beyond_the_memo_cap_are_parsed_per_tag(self, email_tag, phone_tag, column_to_analyze):
        nlp_engine = load_nlp_engine()
        sample_data = [f"user{i}@example.com" for i in range(3)]

        with (
            patch("metadata.pii.tag_analyzer.NLP_ARTIFACTS_MEMO_MAX_SIZE", 2),
            record_parses(nlp_engine) as parsed_texts,
        ):
            ScoreTagsForColumnService(nlp_engine=nlp_engine)(column_to_analyze, sample_data, [email_tag, phone_tag])

        parse_counts = Counter(parsed_texts)
        assert [parse_counts[value] for value in sample_data] == [1, 1, 2]

    @pytest.mark.parametrize("language", [ClassificationLanguage.en, ClassificationLanguage.any])
    def test_batching_preserves_real_scores_and_metadata(self, email_tag, phone_tag, column_to_analyze, language):
        engine = load_nlp_engine()
        service = ScoreTagsForColumnService(nlp_engine=engine, language=language)
        values = ["john@example.com", "555-123-4567", "john@example.com", "plain text"]
        with patch.object(
            TagAnalyzer,
            "_nlp_artifacts_for_values",
            side_effect=lambda values, lang, nlp: ((value, nlp.process_text(value, lang)) for value in values),
        ):
            serial = service(column_to_analyze, values, [email_tag, phone_tag])
        batched = service(column_to_analyze, values, [email_tag, phone_tag])
        assert batched == serial

    def test_batches_bound_distinct_parses_and_keep_duplicate_evidence(self, email_tag, column_to_analyze):
        engine = load_nlp_engine()
        analyzer = TagAnalyzer(tag=email_tag, column=column_to_analyze, nlp_engine=engine)
        values = [f"user{i}@example.com" for i in range(120)]
        values.insert(1, values[0])
        with patch.object(engine, "process_batch", wraps=engine.process_batch) as batch:
            evidence = analyzer._analyze_with(values, analyzer.content_recognizers)
        assert [item.value for item in evidence] == values
        assert [len(call.args[0]) for call in batch.call_args_list] == [49, 50, 21]
        assert len(analyzer._nlp_artifacts_memo) == 120


class TestTagAnalyzer:
    """Test the TagAnalyzer class"""

    @pytest.fixture
    def nlp_engine(self):
        """Create NLP engine for testing"""
        engine = Mock(spec=NlpEngine)
        engine.process_batch.side_effect = lambda texts, language, **kwargs: (
            (text, engine.process_text(text, language)) for text in texts
        )
        return engine

    @pytest.fixture
    def column(self) -> Column:
        return Column(
            name=ColumnName(root="test_column"),
            displayName="Test Column",
            dataType=DataType.STRING,
            fullyQualifiedName="test.table.test_column",
        )

    @pytest.fixture
    def email_tag(self) -> Tag:
        """Create email tag for testing"""
        email_pattern = PatternFactory.create(
            name="Email pattern",
            regex="[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}",
            score=0.9,
        )
        email_pattern_recognizer = PatternRecognizerFactory.create(
            patterns=[email_pattern],
            context=[],
            supportedLanguage=ClassificationLanguage.en,
        )
        email_recognizer = RecognizerFactory.create(
            name="EmailRecognizer",
            description="Recognizes email addresses",
            recognizerConfig=email_pattern_recognizer,
            confidenceThreshold=0.7,
            exceptionList=[],
            target=Target.content,
        )

        return TagFactory.create(
            tag_name="EmailTag",
            autoClassificationEnabled=True,
            recognizers=[email_recognizer],
            description="Tag for email addresses",
        )

    @pytest.fixture
    def tag_analyzer(self, email_tag, column, nlp_engine):
        """Create a TagAnalyzer instance"""
        return TagAnalyzer(tag=email_tag, column=column, nlp_engine=nlp_engine)

    @pytest.fixture
    def date_tag_analyzer(self, column: Column) -> TagAnalyzer:
        spacy_recognizer = RecognizerFactory.create(
            name="SpacyRecognizer",
            recognizerConfig=PredefinedRecognizerFactory.create(
                name=Name.SpacyRecognizer,
                supportedEntities=[PIIEntity.DATE_TIME],
            ),
            target=Target.content,
        )
        date_tag = TagFactory.create(
            tag_name="Date",
            autoClassificationEnabled=True,
            recognizers=[spacy_recognizer],
            description="Date field",
        )
        return TagAnalyzer(
            tag=date_tag,
            column=column,
            nlp_engine=load_nlp_engine(),
        )

    @pytest.fixture
    def person_tag(self) -> Tag:
        spacy_recognizer = RecognizerFactory.create(
            name="SpacyRecognizer",
            recognizerConfig=PredefinedRecognizerFactory.create(
                name=Name.SpacyRecognizer,
                supportedEntities=[PIIEntity.PERSON],
                context=["name"],
            ),
            target=Target.content,
        )
        return TagFactory.create(
            tag_name="Person",
            autoClassificationEnabled=True,
            recognizers=[spacy_recognizer],
            description="Person name",
        )

    @pytest.fixture
    def person_tag_analyzer(self, person_tag: Tag, column: Column) -> TagAnalyzer:
        return TagAnalyzer(
            tag=person_tag,
            column=column,
            nlp_engine=load_nlp_engine(),
        )

    def test_analyze_content_rejects_epoch_timestamp_as_date(self, date_tag_analyzer: TagAnalyzer):
        analysis = date_tag_analyzer.analyze(str_values=["1760000000123"])

        assert analysis.score == 0.0
        assert analysis.recognizer_results == []

    def test_analyze_content_preserves_textual_date(self, date_tag_analyzer: TagAnalyzer):
        analysis = date_tag_analyzer.analyze(str_values=["2025-01-15"])

        assert analysis.score > 0.0
        assert [result.entity_type for result in analysis.recognizer_results] == [PIIEntity.DATE_TIME.value]

    @staticmethod
    def _pii_date_tag_analyzer(
        pii_classification: Classification,
        column_name: str,
        column_name_regex: str | None = None,
        context: list[str] | None = None,
    ) -> TagAnalyzer:
        recognizers = [
            RecognizerFactory.create(
                name="PersonalDateRecognizer",
                recognizerConfig=PredefinedRecognizerFactory.create(
                    name=Name.PersonalDateRecognizer, context=context or []
                ),
                target=Target.content,
            )
        ]
        if column_name_regex is not None:
            recognizers.append(
                RecognizerFactory.create(
                    name="BirthDateColumnRecognizer",
                    recognizerConfig=PatternRecognizerFactory.create(
                        patterns=[PatternFactory.create(name="birth date", regex=column_name_regex, score=0.9)],
                        context=[],
                        supportedLanguage=ClassificationLanguage.en,
                    ),
                    target=Target.column_name,
                )
            )
        tag = TagFactory.create(
            tag_name="NonSensitive",
            tag_classification=pii_classification,
            autoClassificationEnabled=True,
            recognizers=recognizers,
        )
        column = Column(
            name=ColumnName(root=column_name),
            dataType=DataType.STRING,
            fullyQualifiedName=f"test.table.{column_name}",
        )
        return TagAnalyzer(tag=tag, column=column, nlp_engine=load_nlp_engine())

    def test_pii_tag_drops_date_content_on_event_column(self, pii_classification: Classification):
        analysis = self._pii_date_tag_analyzer(pii_classification, "event_time").analyze(str_values=["1980-04-03"])

        assert analysis.score == 0.0
        assert analysis.recognizer_results == []

    def test_pii_tag_keeps_date_content_on_allowlisted_column(self, pii_classification: Classification):
        analysis = self._pii_date_tag_analyzer(pii_classification, "birth_date").analyze(str_values=["1980-04-03"])

        assert analysis.score > 0.0
        assert [r.entity_type for r in analysis.recognizer_results] == [PIIEntity.DATE_TIME.value]

    def test_column_recognizer_does_not_bypass_personal_date_content_gate(self, pii_classification: Classification):
        analysis = self._pii_date_tag_analyzer(
            pii_classification, "fecha_nacimiento", column_name_regex="^fecha_nacimiento$"
        ).analyze(str_values=["1980-04-03"])

        assert analysis.score == 0.0
        assert analysis.recognizer_results == []

    def test_pii_tag_keeps_date_content_when_configured_context_matches(self, pii_classification: Classification):
        analysis = self._pii_date_tag_analyzer(pii_classification, "geburtsdatum", context=["geburtsdatum"]).analyze(
            str_values=["1990-04-12"]
        )

        assert analysis.score > 0.0
        assert [r.entity_type for r in analysis.recognizer_results] == [PIIEntity.DATE_TIME.value]

    def test_pii_tag_ignores_generic_date_context(self, pii_classification: Classification):
        analysis = self._pii_date_tag_analyzer(
            pii_classification, "event_datetime", context=["date", "datetime", "timestamp"]
        ).analyze(str_values=["1990-04-12"])

        assert analysis.recognizer_results == []

    def test_pii_tag_keeps_date_content_named_in_sampled_value(self, pii_classification: Classification):
        analyzer = self._pii_date_tag_analyzer(pii_classification, "notes")

        personal = analyzer.analyze(str_values=["date of birth: 1990-04-12"])
        operational = analyzer.analyze(str_values=["2024-01-01"])

        assert [r.entity_type for r in personal.recognizer_results] == [PIIEntity.DATE_TIME.value]
        assert operational.recognizer_results == []

    @pytest.mark.parametrize(
        "values",
        [
            pytest.param(
                [
                    "Safari",
                    "Edge",
                    "Safari",
                    "Chrome",
                    "Chrome",
                    "Firefox",
                    "Firefox",
                    "Google Search App",
                    "Chrome",
                    "Edge",
                ],
                id="browser",
            ),
            pytest.param(
                [
                    "flickr",
                    "google_search",
                    "flickr",
                    "flickr",
                    "flickr",
                    "flickr",
                    "google_search",
                    "commons.m.wikimedia.org",
                    "google_search",
                    "google_search",
                ],
                id="channel-subtype",
            ),
        ],
    )
    def test_analyze_content_rejects_repeated_spacy_named_entity_guess(
        self,
        person_tag_analyzer: TagAnalyzer,
        values: list[str],
    ):
        analysis = person_tag_analyzer.analyze(str_values=values)

        assert analysis.score == 0.0
        assert analysis.recognizer_results == []

    def test_analyze_content_preserves_distinct_minority_names(self, person_tag_analyzer: TagAnalyzer):
        names = [
            "Geneviève",
            "François",
            "Mathieu",
            "Sylvie",
            "Nathalie",
            "Isabelle",
            "Céline",
            "Jean-Marc",
        ]
        analysis = person_tag_analyzer.analyze(str_values=names + [str(value) for value in range(42)])

        assert analysis.score >= 0.8

    def test_analyze_content_preserves_single_contextual_name(self, person_tag: Tag):
        name_column = Column(
            name=ColumnName(root="employee_name"),
            dataType=DataType.STRING,
            fullyQualifiedName="test.table.employee_name",
        )
        analyzer = TagAnalyzer(
            tag=person_tag,
            column=name_column,
            nlp_engine=load_nlp_engine(),
        )

        analysis = analyzer.analyze(str_values=["François"])

        assert analysis.score == 1.0

    def test_analyze_content_detects_upper_cased_names(self, person_tag_analyzer: TagAnalyzer):
        names = ["SERGE DUPONT", "GENEVIÈVE DURAND", "CÉLINE FOURNIER", "NATHALIE MERCIER"]

        analysis = person_tag_analyzer.analyze(str_values=names)

        assert analysis.score >= 0.8
        assert {result.entity_type for result in analysis.recognizer_results} == {PIIEntity.PERSON.value}

    def test_analyze_content_does_not_tag_upper_cased_status_values(self, person_tag_analyzer: TagAnalyzer):
        statuses = ["ACTIVE", "PENDING", "CLOSED", "ARCHIVED", "CANCELLED", "APPROVED", "REJECTED"]

        analysis = person_tag_analyzer.analyze(str_values=statuses)

        assert analysis.score == 0.0
        assert analysis.recognizer_results == []

    def test_analyze_content_skips_name_pass_without_spacy_recognizers(self, tag_analyzer: TagAnalyzer, nlp_engine):
        statuses = ["ACTIVE", "PENDING", "CLOSED"]

        tag_analyzer.analyze(str_values=statuses)

        assert [call.args[0] for call in nlp_engine.process_text.call_args_list] == statuses

    def test_batched_names_preserve_real_scores_and_metadata(self, person_tag: Tag, column: Column):
        engine = load_nlp_engine()
        service = ScoreTagsForColumnService(nlp_engine=engine)
        values = ["SERGE DUPONT", "GENEVIÈVE DURAND", "Céline Fournier", "Nathalie Mercier", "SERGE DUPONT"]
        with patch.object(
            TagAnalyzer,
            "_nlp_artifacts_for_values",
            side_effect=lambda values, lang, nlp: ((value, nlp.process_text(value, lang)) for value in values),
        ):
            serial = service(column, values, [person_tag])
        batched = service(column, values, [person_tag])
        assert serial
        assert batched == serial

    def test_analyze_content_reanalyzes_only_upper_cased_values(self, person_tag: Tag, column: Column):
        nlp_engine = load_nlp_engine()
        analyzer = TagAnalyzer(tag=person_tag, column=column, nlp_engine=nlp_engine)
        names = ["SERGE DUPONT", "GENEVIÈVE DURAND", "Céline Fournier", "Nathalie Mercier"]

        with record_parses(nlp_engine) as parsed_texts:
            analysis = analyzer.analyze(str_values=names)

        assert parsed_texts == names + ["Serge Dupont", "Geneviève Durand"]
        assert {result.entity_type for result in analysis.recognizer_results} == {PIIEntity.PERSON.value}

    def test_analyze_content_corroborates_each_spacy_entity_type_independently(self, column: Column):
        spacy_recognizer = RecognizerFactory.create(
            name="SpacyRecognizer",
            recognizerConfig=PredefinedRecognizerFactory.create(
                name=Name.SpacyRecognizer,
                supportedEntities=[PIIEntity.PERSON, PIIEntity.LOCATION],
            ),
            target=Target.content,
        )
        named_entity_tag = TagFactory.create(
            tag_name="NamedEntity",
            autoClassificationEnabled=True,
            recognizers=[spacy_recognizer],
            description="Named entity",
        )
        analyzer = TagAnalyzer(
            tag=named_entity_tag,
            column=column,
            nlp_engine=load_nlp_engine(),
        )

        analysis = analyzer.analyze(str_values=["François", "Paris"])

        assert analysis.score == 0.0
        assert analysis.recognizer_results == []

    def test_analyze_content_with_emails(self, tag_analyzer, email_tag: Tag):
        """Test content analysis with email data"""
        values = ["john@example.com", "jane@test.org", "bob@company.co.uk"]
        analysis = tag_analyzer.analyze(str_values=values)
        assert analysis == IsInstance(TagAnalysis) & HasAttributes(
            score=IsFloat(gt=0.8),
            tag=email_tag,
            explanation=(
                "Detected by `EmailRecognizer` 3 times with an average score of 0.90.\n"
                + "Patterns matched:\n"
                + "\t- `[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}` (scored: 0.90)\n\n"
            ),
        )

    def test_analyze_content_no_match(self, tag_analyzer, email_tag: Tag):
        """Test content analysis with non-matching data"""
        values = ["random text", "no patterns here", "just words"]
        analysis = tag_analyzer.analyze(str_values=values)
        assert analysis == IsInstance(TagAnalysis) & HasAttributes(
            score=0.0,
            tag=email_tag,
            explanation=None,
        )

    def test_analyze_content_minority_pii_not_diluted(self, tag_analyzer, email_tag: Tag):
        """A single PII value among many non-PII rows must not be diluted below threshold.

        Regression test for #32070: the old average-based aggregation divided the recogniser
        score by the total number of sampled values (e.g. 0.9 / 50 = 0.018), silently
        discarding minority PII.  The max-based approach returns the highest individual
        recogniser score regardless of batch size.
        """
        non_pii = ["random text"] * 49
        values = non_pii + ["john@example.com"]  # 1 PII hit in 50 values
        analysis = tag_analyzer.analyze(str_values=values)
        # Old average: 0.9 / 50 = 0.018 — below minimumConfidence → column silently untagged.
        # Max-based: 0.9 — correctly flags the column.
        assert analysis.score >= 0.8

    def test_analyze_column_name(self, email_tag, nlp_engine):
        """Test column name analysis fires independently via the unified analyze() method."""
        column = Column(
            name=ColumnName(root="email_address"),
            displayName="Email Address",
            dataType=DataType.STRING,
            fullyQualifiedName="test.table.email_address",
        )

        column_name_pattern = PatternFactory.create(
            name="Email column pattern",
            regex=".*email.*",
            score=0.8,
        )
        column_name_pattern_recognizer = PatternRecognizerFactory.create(
            patterns=[column_name_pattern],
            regexFlags__ignoreCase=True,
            context=[],
            supportedLanguage=ClassificationLanguage.en,
        )
        column_name_recognizer = RecognizerFactory.create(
            name="EmailColumnRecognizer",
            description="Recognizes email columns",
            recognizerConfig=column_name_pattern_recognizer,
            confidenceThreshold=0.6,
            exceptionList=[],
            target=Target.column_name,
        )
        email_tag.recognizers.append(column_name_recognizer)

        analyzer = TagAnalyzer(tag=email_tag, column=column, nlp_engine=nlp_engine)
        analysis = analyzer.analyze(str_values=[], run_column_analysis=True)
        assert analysis == IsInstance(TagAnalysis) & HasAttributes(
            score=IsFloat(gt=0.5),
            tag=email_tag,
            explanation=(
                "Detected by `EmailColumnRecognizer` 1 time with an average score of 0.80.\n"
                + "Patterns matched:\n"
                + "\t- `.*email.*` (scored: 0.80)\n\n"
            ),
        )

    def test_get_recognizers_by_target(self, tag_analyzer, email_tag):
        """Test getting recognizers by target"""
        content_recognizers = tag_analyzer.get_recognizers_by(Target.content)
        assert len(content_recognizers) == 1

        column_recognizers = tag_analyzer.get_recognizers_by(Target.column_name)
        assert len(column_recognizers) == 0  # No column name recognizers in base fixture

    def test_disabled_auto_classification(self, column, nlp_engine):
        """Test that disabled auto-classification returns no recognizers"""
        test_pattern = PatternFactory.create(name="test", regex=".*", score=1.0)
        test_pattern_recognizer = PatternRecognizerFactory.create(
            patterns=[test_pattern],
            context=[],
            supportedLanguage=ClassificationLanguage.en,
        )
        test_recognizer = RecognizerFactory.create(
            name="TestRecognizer",
            description="Should not be used",
            recognizerConfig=test_pattern_recognizer,
            target=Target.content,
        )

        tag = TagFactory.create(
            tag_name="DisabledTag",
            autoClassificationEnabled=False,
            recognizers=[test_recognizer],
            description="Tag with disabled auto-classification",
        )

        analyzer = TagAnalyzer(tag=tag, column=column, nlp_engine=nlp_engine)
        recognizers = analyzer.get_recognizers_by(Target.content)
        assert len(recognizers) == 0

    def test_exception_list_filtering(self, email_tag, nlp_engine):
        """Test that columns in exception list are filtered"""
        column = Column(
            name=ColumnName(root="ignored_column"),
            displayName="Ignored Column",
            dataType=DataType.STRING,
            fullyQualifiedName="test.table.ignored_column",
        )

        # Add column to exception list
        email_tag.recognizers[0].exceptionList = [
            RecognizerException(
                entityLink="<#E::table::test.table::columns::ignored_column>",
                reason="Test exception",
            )
        ]

        analyzer = TagAnalyzer(tag=email_tag, column=column, nlp_engine=nlp_engine)
        assert analyzer.should_skip_recognizer(email_tag.recognizers[0].exceptionList) is True

    def test_exception_list_filtering_column_name_with_a_dot(self, email_tag, nlp_engine):
        """A column whose name contains a dot is quoted in its FQN and in its exception's link"""
        column = Column(
            name=ColumnName(root="user.email"),
            dataType=DataType.STRING,
            fullyQualifiedName='svc.db.sch.users."user.email"',
        )
        exceptions = [
            RecognizerException(
                entityLink='<#E::table::svc.db.sch.users::columns::"user.email">', reason="Test exception"
            )
        ]

        analyzer = TagAnalyzer(tag=email_tag, column=column, nlp_engine=nlp_engine)
        assert analyzer.should_skip_recognizer(exceptions) is True

    def test_exception_list_filtering_dotted_name_and_nested_path(self, email_tag, nlp_engine):
        """An unquoted dotted path names the nested column, not a column whose own name has that dot"""
        literal = Column(
            name=ColumnName(root="user.email"),
            dataType=DataType.STRING,
            fullyQualifiedName='svc.db.sch.users."user.email"',
        )
        nested = Column(
            name=ColumnName(root="email"),
            dataType=DataType.STRING,
            fullyQualifiedName="svc.db.sch.users.user.email",
        )
        exceptions = [
            RecognizerException(
                entityLink="<#E::table::svc.db.sch.users::columns::user.email>", reason="Test exception"
            )
        ]

        assert TagAnalyzer(tag=email_tag, column=nested, nlp_engine=nlp_engine).should_skip_recognizer(exceptions)
        assert not TagAnalyzer(tag=email_tag, column=literal, nlp_engine=nlp_engine).should_skip_recognizer(exceptions)

    def test_exception_list_filtering_other_column_with_a_dot(self, email_tag, nlp_engine):
        """An exception for one column does not apply to another column of the table"""
        column = Column(
            name=ColumnName(root="user.email"),
            dataType=DataType.STRING,
            fullyQualifiedName='svc.db.sch.users."user.email"',
        )
        exceptions = [
            RecognizerException(entityLink="<#E::table::svc.db.sch.users::columns::email>", reason="Test exception"),
            RecognizerException(entityLink="<#E::table::svc.db.sch.users::columns::user>", reason="Test exception"),
        ]

        analyzer = TagAnalyzer(tag=email_tag, column=column, nlp_engine=nlp_engine)
        assert analyzer.should_skip_recognizer(exceptions) is False

    def test_exception_list_filtering_nested_column(self, email_tag, nlp_engine):
        """A nested column is named by its dotted path under the table, as in a test case link"""
        column = Column(
            name=ColumnName(root="email"),
            dataType=DataType.STRING,
            fullyQualifiedName="svc.db.sch.users.contact.email",
        )
        analyzer = TagAnalyzer(tag=email_tag, column=column, nlp_engine=nlp_engine)

        own = RecognizerException(
            entityLink="<#E::table::svc.db.sch.users::columns::contact.email>", reason="Test exception"
        )
        parent = RecognizerException(
            entityLink="<#E::table::svc.db.sch.users::columns::contact>", reason="Test exception"
        )
        assert analyzer.should_skip_recognizer([own]) is True
        assert analyzer.should_skip_recognizer([parent]) is False

    def test_exception_list_filtering_table_name_with_a_dot(self, email_tag, nlp_engine):
        """A quoted table name keeps its quotes in the entity link, as in the table's FQN"""
        column = Column(
            name=ColumnName(root="email"),
            dataType=DataType.STRING,
            fullyQualifiedName='svc.db.sch."users.v2".email',
        )
        exceptions = [
            RecognizerException(
                entityLink='<#E::table::svc.db.sch."users.v2"::columns::email>',
                reason="Test exception",
            )
        ]

        analyzer = TagAnalyzer(tag=email_tag, column=column, nlp_engine=nlp_engine)
        assert analyzer.should_skip_recognizer(exceptions) is True


class TestBuildRecognizerMetadata:
    """Tests for TagScorer._build_recognizer_metadata recognizer attribution logic."""

    def _make_result(self, name: str, score: float, pattern: str | None = None) -> RecognizerResult:
        return RecognizerResult(
            entity_type="TEST",
            start=0,
            end=1,
            score=score,
            analysis_explanation=AnalysisExplanation(
                recognizer=name, original_score=score, pattern_name=pattern, pattern=pattern
            )
            if pattern
            else None,
            recognition_metadata={
                presidio_constants.RECOGNIZER_METADATA_NAME: name,
                presidio_constants.RECOGNIZER_METADATA_IDENTIFIER: name,
            },
        )

    def _scorer(self) -> TagScorer:
        return TagScorer(tag_analyzers=[], score_cutoff=0.0)

    # ── helpers ─────────────────────────────────────────────────────────────

    def _pattern_tag(self, recognizer_names: list[str]) -> "Tag":
        """Build a Tag whose recognizers use PatternRecognizer configs."""
        recognizers = []
        for rname in recognizer_names:
            pat = PatternFactory.create(name="p", regex=".*", score=0.9)
            pat_rec = PatternRecognizerFactory.create(
                patterns=[pat], context=[], supportedLanguage=ClassificationLanguage.en
            )
            recognizers.append(
                RecognizerFactory.create(
                    name=rname,
                    recognizerConfig=pat_rec,
                    target=Target.content,
                )
            )
        return TagFactory.create(
            tag_name="TestTag",
            autoClassificationEnabled=True,
            recognizers=recognizers,
        )

    def _predefined_tag(self, predefined_name: Name) -> "Tag":
        """Build a Tag with a single PredefinedRecognizer config."""
        pred_rec = RecognizerFactory.create(
            name=predefined_name.value,
            recognizerConfig=PredefinedRecognizerFactory.create(name=predefined_name),
            target=Target.content,
        )
        return TagFactory.create(
            tag_name="PredefinedTag",
            autoClassificationEnabled=True,
            recognizers=[pred_rec],
        )

    # ── tests ────────────────────────────────────────────────────────────────

    def test_single_recognizer_control(self):
        """Baseline: a single result maps to the configured recognizer."""
        tag = self._pattern_tag(["AlphaRecognizer"])
        analysis = TagAnalysis(
            tag=tag,
            score=0.9,
            explanation=None,
            recognizer_results=[self._make_result("AlphaRecognizer", 0.9)],
            target=None,
        )
        meta = self._scorer()._build_recognizer_metadata(analysis)
        assert meta is not None
        assert meta.recognizerName == "AlphaRecognizer"
        assert meta.score == 0.9

    def test_competing_scores_uses_max_result(self):
        """Bug 1: when multiple results compete, metadata must reflect the winner
        (highest score), not the first result in the list."""
        tag = self._pattern_tag(["SpacyRecognizer", "PhoneRecognizer"])
        # SpacyRecognizer comes first but scores lower
        analysis = TagAnalysis(
            tag=tag,
            score=1.0,
            explanation=None,
            recognizer_results=[
                self._make_result("SpacyRecognizer", 0.85),
                self._make_result("PhoneRecognizer", 1.0),
            ],
            target=None,
        )
        meta = self._scorer()._build_recognizer_metadata(analysis)
        assert meta is not None
        assert meta.recognizerName == "PhoneRecognizer"
        assert meta.score == 1.0

    def test_patterns_only_from_attributed_recognizer(self):
        """Patterns in the metadata must come from the recognizer the label is
        attributed to, not from every recognizer that produced a result."""
        tag = self._pattern_tag(["SpacyRecognizer", "PhoneRecognizer"])
        analysis = TagAnalysis(
            tag=tag,
            score=1.0,
            explanation=None,
            recognizer_results=[
                self._make_result("SpacyRecognizer", 0.85, pattern="spacy-pattern"),
                self._make_result("PhoneRecognizer", 1.0, pattern="phone-pattern"),
            ],
            target=None,
        )
        meta = self._scorer()._build_recognizer_metadata(analysis)
        assert meta is not None
        assert meta.recognizerName == "PhoneRecognizer"
        assert [p.regex for p in meta.patterns] == ["phone-pattern"]

    def test_score_tie_resolves_to_a_configured_recognizer(self):
        """When two results tie, any one of the tied recognizers is acceptable;
        the important invariant is that the returned name is a configured one."""
        tag = self._pattern_tag(["ARecognizer", "BRecognizer"])
        analysis = TagAnalysis(
            tag=tag,
            score=0.9,
            explanation=None,
            recognizer_results=[
                self._make_result("ARecognizer", 0.9),
                self._make_result("BRecognizer", 0.9),
            ],
            target=None,
        )
        meta = self._scorer()._build_recognizer_metadata(analysis)
        assert meta is not None
        assert meta.recognizerName in {"ARecognizer", "BRecognizer"}
        assert meta.score == 0.9

    @pytest.mark.parametrize(
        "predefined_name, value",
        [
            pytest.param(Name.DateRecognizer, "1980-04-03", id="ValidatedDateRecognizer"),
            pytest.param(Name.CreditCardRecognizer, "4111 1111 1111 1111", id="SanitizedCreditCardRecognizer"),
        ],
    )
    def test_predefined_runtime_subclass_resolves_to_configured_recognizer(self, predefined_name: Name, value: str):
        """Bug 2: a predefined recognizer is built as a subclass at runtime
        (e.g. DateRecognizer -> ValidatedDateRecognizer). Its results must still be
        attributed to the configured recognizer."""
        tag = self._predefined_tag(predefined_name)
        column = Column(
            name=ColumnName(root="analyze_column"),
            dataType=DataType.STRING,
            fullyQualifiedName="test.table.analyze_column",
        )
        analysis = TagAnalyzer(tag=tag, column=column, nlp_engine=load_nlp_engine()).analyze(str_values=[value])

        meta = self._scorer()._build_recognizer_metadata(analysis)
        assert meta is not None
        assert meta.recognizerId == tag.recognizers[0].id
        assert meta.recognizerName == predefined_name.value

    def test_custom_recognizer_not_attributed_to_similarly_named_predefined(self):
        """A custom recognizer named 'CustomEmailRecognizer' must not be attributed
        to a predefined 'EmailRecognizer' listed before it on the same tag."""
        # Build a tag with a predefined EmailRecognizer first, then a custom one
        pred_rec = RecognizerFactory.create(
            name=Name.EmailRecognizer.value,
            recognizerConfig=PredefinedRecognizerFactory.create(name=Name.EmailRecognizer),
            target=Target.content,
        )
        pat = PatternFactory.create(name="p", regex=".*", score=0.9)
        pat_rec = PatternRecognizerFactory.create(
            patterns=[pat], context=[], supportedLanguage=ClassificationLanguage.en
        )
        custom_rec = RecognizerFactory.create(
            name="CustomEmailRecognizer",
            recognizerConfig=pat_rec,
            target=Target.content,
        )
        tag = TagFactory.create(
            tag_name="TestTag",
            autoClassificationEnabled=True,
            recognizers=[pred_rec, custom_rec],
        )
        custom_id = custom_rec.id

        analysis = TagAnalysis(
            tag=tag,
            score=0.9,
            explanation=None,
            recognizer_results=[self._make_result("CustomEmailRecognizer", 0.9)],
            target=None,
        )
        meta = self._scorer()._build_recognizer_metadata(analysis)
        assert meta is not None
        # Must be attributed to the custom recognizer, not the predefined one
        assert meta.recognizerId == custom_id
        assert meta.recognizerName == "CustomEmailRecognizer"
