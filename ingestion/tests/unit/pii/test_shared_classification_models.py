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
"""Shared inference ownership and the lazy language-scoring entry point."""

import gc
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier, Event
from unittest.mock import Mock
from uuid import UUID

import pytest
import spacy

from _openmetadata_testutils.factories.metadata.generated.schema.entity.classification.classification import (
    ClassificationFactory,
)
from _openmetadata_testutils.factories.metadata.generated.schema.entity.classification.tag import TagFactory
from _openmetadata_testutils.factories.metadata.generated.schema.type.recognizer import (
    PredefinedRecognizerFactory,
    RecognizerFactory,
)
from metadata.generated.schema.entity.data.table import Column
from metadata.generated.schema.type.classificationLanguages import ClassificationLanguage
from metadata.pii.algorithms import presidio_utils, tag_scoring
from metadata.pii.algorithms.presidio_utils import SharedClassificationModels, load_nlp_engine
from metadata.pii.algorithms.tag_scoring import ScoreTagsForColumnService
from metadata.pii.model_loading import ClassificationModelLoadError


def test_concurrent_aliases_construct_one_model_with_language_specific_wrappers(monkeypatch):
    nlp = spacy.blank("en")
    ready = Barrier(2)
    loading = Event()
    release = Event()

    def load(_model):
        loading.set()
        assert release.wait(3)
        return nlp

    load_model = Mock(side_effect=load)
    monkeypatch.setattr(presidio_utils.spacy, "load", load_model)
    models = SharedClassificationModels()
    assert load_model.call_count == 0

    def get_engine(language):
        ready.wait(timeout=3)
        return models.load(language)

    with ThreadPoolExecutor(max_workers=2) as executor:
        en = executor.submit(get_engine, ClassificationLanguage.en)
        any_language = executor.submit(get_engine, ClassificationLanguage.any)
        try:
            assert loading.wait(3)
        finally:
            release.set()
        en_engine = en.result(timeout=3)
        any_engine = any_language.result(timeout=3)

    assert load_model.call_count == 1
    assert en_engine is models.load(ClassificationLanguage.en)
    assert any_engine is models.load(ClassificationLanguage.any)
    assert en_engine is not any_engine
    assert en_engine.get_nlp("en") is nlp
    assert any_engine.get_nlp("any") is nlp
    assert en_engine.get_supported_languages() == ["en"]
    assert any_engine.get_supported_languages() == ["any"]
    assert en_engine.process_text("sample", "en").tokens[0].text == "sample"


def test_distinct_models_remain_separate_and_owned_by_the_run(monkeypatch):
    monkeypatch.setattr(presidio_utils.spacy, "load", lambda package: spacy.blank(package[:2]))
    first_run = SharedClassificationModels()
    second_run = SharedClassificationModels()

    first_en = first_run.load(ClassificationLanguage.en).get_nlp("en")
    first_es = first_run.load(ClassificationLanguage.es).get_nlp("es")

    assert first_en is not first_es
    assert first_run.load(ClassificationLanguage.en).get_nlp("en") is first_en
    assert second_run.load(ClassificationLanguage.en).get_nlp("en") is not first_en


def test_failed_model_load_is_retryable_and_retains_provisioning_diagnostics(monkeypatch):
    nlp = spacy.blank("en")
    load_model = Mock(side_effect=[ValueError("broken local model"), nlp])
    monkeypatch.setattr(presidio_utils.spacy, "load", load_model)
    models = SharedClassificationModels()

    with pytest.raises(ClassificationModelLoadError) as failure:
        models.load(ClassificationLanguage.en)

    assert failure.value.phase == "local_load"
    assert failure.value.requested_language == "en"
    assert models.load(ClassificationLanguage.en).get_nlp("en") is nlp
    assert load_model.call_count == 2


def _tags():
    classification = ClassificationFactory.create(fqn="PII")
    return [
        TagFactory.create(
            id=str(UUID(int=index)),
            tag_name=name,
            tag_classification=classification,
            description="Synthetic shared-model fixture",
            autoClassificationEnabled=True,
            recognizers=[
                RecognizerFactory.create(
                    id=str(UUID(int=index + 10)),
                    name=recognizer,
                    target="content",
                    confidenceThreshold=0.6,
                    recognizerConfig=PredefinedRecognizerFactory.create(
                        name=recognizer,
                        supportedLanguage=language,
                        supportedEntities=entities,
                        context=[],
                    ),
                )
            ],
        )
        for index, name, recognizer, language, entities in [
            (1, "Email", "EmailRecognizer", "any", []),
            (2, "EnglishName", "SpacyRecognizer", "en", ["PERSON"]),
            (3, "SpanishName", "SpacyRecognizer", "es", ["PERSON"]),
        ]
    ]


@pytest.mark.parametrize("language", [ClassificationLanguage.en, ClassificationLanguage.any])
def test_scoring_initializes_from_shared_language_loader(language, monkeypatch):
    nlp = spacy.blank("en")
    monkeypatch.setattr(presidio_utils.spacy, "load", lambda _package: nlp)
    fallback = Mock(side_effect=AssertionError("Shared scoring must use its run's loader"))
    monkeypatch.setattr(tag_scoring, "load_nlp_engine", fallback)
    models = SharedClassificationModels()

    service = ScoreTagsForColumnService(language=language, load_language_engine=models.load)

    assert service._nlp_engine is models.load(language)
    assert service._nlp_engine.get_nlp(language.value) is nlp


def test_scoring_preserves_explicit_engine_with_language_loader():
    engine = Mock()
    loader = Mock(side_effect=AssertionError("An explicit engine must take precedence"))

    service = ScoreTagsForColumnService(nlp_engine=engine, load_language_engine=loader)

    assert service._nlp_engine is engine


def test_scoring_preserves_serial_loader_fallback(monkeypatch):
    engine = Mock()
    monkeypatch.setattr(tag_scoring, "load_nlp_engine", lambda: engine)

    service = ScoreTagsForColumnService()

    assert service._nlp_engine is engine


@pytest.mark.slow
@pytest.mark.parametrize("language", [ClassificationLanguage.en, ClassificationLanguage.any])
def test_shared_scoring_matches_serial_results_and_reuses_resident_models(language, monkeypatch):
    load_nlp_engine.cache_clear()
    try:
        column = Column.model_validate(
            {"name": "person_name", "dataType": "VARCHAR", "fullyQualifiedName": "test.db.schema.table.person_name"}
        )
        values = ["Evelyn Turner", "Michael King", "Ana García", "Pablo Moreno", "employee@example.org"]
        tags = _tags()
        serial = ScoreTagsForColumnService(
            nlp_engine=load_nlp_engine(classification_language=language), language=language
        )
        expected = serial(column, values, tags)
        assert {scored.tag.name.root for scored in expected} >= {"Email", "EnglishName"}
        if language is ClassificationLanguage.any:
            assert "SpanishName" in {scored.tag.name.root for scored in expected}

        del serial
        load_nlp_engine.cache_clear()
        gc.collect()

        original_load = spacy.load
        constructed = []

        def load(package):
            constructed.append(package)
            return original_load(package)

        monkeypatch.setattr(presidio_utils.spacy, "load", load)
        models = SharedClassificationModels()
        shared = ScoreTagsForColumnService(language=language, load_language_engine=models.load)
        gate = Barrier(2)

        def score():
            gate.wait(timeout=3)
            return shared(column, values, tags)

        with ThreadPoolExecutor(max_workers=2) as executor:
            futures = [executor.submit(score) for _ in range(2)]
            actual = [future.result(timeout=20) for future in futures]

        assert actual == [expected, expected]
        expected_packages = (
            ["en_core_web_md", "es_core_news_md"] if language is ClassificationLanguage.any else ["en_core_web_md"]
        )
        assert sorted(constructed) == sorted(expected_packages)
        assert models.load(ClassificationLanguage.en).get_nlp("en") is models.load(language).get_nlp(language.value)
    finally:
        load_nlp_engine.cache_clear()
