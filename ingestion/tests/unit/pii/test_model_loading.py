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
"""Model-operation errors remain distinguishable from classification failures."""

from unittest.mock import Mock

import pytest
from presidio_analyzer import AnalyzerEngine, RecognizerRegistry
from presidio_analyzer.nlp_engine import SpacyNlpEngine

from metadata.generated.schema.type.classificationLanguages import ClassificationLanguage
from metadata.pii.algorithms import presidio_utils
from metadata.pii.model_loading import ClassificationModelLoadError


@pytest.fixture(autouse=True)
def clear_model_cache():
    presidio_utils.load_nlp_engine.cache_clear()
    yield
    presidio_utils.load_nlp_engine.cache_clear()


@pytest.mark.parametrize(
    ("loads", "download_error", "phase"),
    [
        ([ValueError("invalid model config")], None, "local_load"),
        ([OSError("missing")], ConnectionError("https://user:secret@example.test"), "download"),
        ([OSError("missing")], SystemExit(1), "download"),
        ([OSError("missing"), ValueError("corrupt model")], None, "reload"),
    ],
)
def test_failed_model_operation_has_actionable_sanitized_error(monkeypatch, loads, download_error, phase):
    monkeypatch.setattr(presidio_utils.spacy, "load", Mock(side_effect=loads))
    monkeypatch.setattr(presidio_utils, "download", Mock(side_effect=download_error))

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine(classification_language=ClassificationLanguage.en)

    error = failure.value
    assert error.model_name == "en_core_web_md"
    assert error.requested_language == "en"
    assert error.effective_language == "en"
    assert error.phase == phase
    assert error.__cause__ is (download_error if phase == "download" else loads[-1])
    assert presidio_utils.download.call_count == (0 if phase == "local_load" else 1)
    assert f"Cause type: {type(error.__cause__).__name__}" in str(error)
    assert "metadata install-classification-models --languages en" in str(error)
    assert "secret" not in str(error)
    assert "unavailable" in str(error)


def test_engine_is_ready_before_return_and_not_loaded_again_by_analyzer(monkeypatch):
    import spacy

    nlp = spacy.blank("en")
    monkeypatch.setattr(presidio_utils.spacy, "load", lambda _: nlp)
    monkeypatch.setattr(SpacyNlpEngine, "_download_spacy_model_if_needed", staticmethod(lambda _: None))

    engine = presidio_utils.load_nlp_engine(classification_language=ClassificationLanguage.en)

    assert engine.is_loaded()
    assert engine.get_supported_languages() == ["en"]
    assert engine.get_nlp("en") is nlp
    monkeypatch.setattr(engine, "load", Mock(side_effect=AssertionError("unexpected deferred load")))
    analyzer = AnalyzerEngine(
        nlp_engine=engine,
        registry=RecognizerRegistry(recognizers=[], supported_languages=["en"]),
        supported_languages=["en"],
    )
    assert analyzer.nlp_engine is engine


def test_engine_load_failure_is_not_cached_and_next_run_can_recover(monkeypatch):
    monkeypatch.setattr(presidio_utils, "_load_spacy_model", lambda *_: None)
    broken = Mock(spec=SpacyNlpEngine)
    broken.load.side_effect = OSError("model disappeared")
    healthy = Mock(spec=SpacyNlpEngine)
    engines = iter([broken, healthy])
    monkeypatch.setattr(presidio_utils, "SpacyNlpEngine", lambda **_: next(engines))

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine(classification_language=ClassificationLanguage.en)
    assert failure.value.phase == "engine_load"
    assert presidio_utils.load_nlp_engine(classification_language=ClassificationLanguage.en) is healthy
    assert presidio_utils.load_nlp_engine.cache_info().currsize == 1
    assert presidio_utils.load_nlp_engine.cache_info().maxsize == 32


@pytest.mark.parametrize("fatal", [MemoryError("exhausted"), KeyboardInterrupt(), GeneratorExit()])
@pytest.mark.parametrize("phase", ["local_load", "download", "reload", "engine_load"])
def test_process_and_resource_signals_are_not_model_availability_errors(monkeypatch, fatal, phase):
    load = Mock(
        side_effect=fatal if phase == "local_load" else [OSError("missing"), fatal if phase == "reload" else object()]
    )
    monkeypatch.setattr(presidio_utils.spacy, "load", load)
    monkeypatch.setattr(presidio_utils, "download", Mock(side_effect=fatal if phase == "download" else None))
    if phase == "engine_load":
        monkeypatch.setattr(presidio_utils, "_load_spacy_model", lambda *_: None)
        engine = Mock(spec=SpacyNlpEngine)
        engine.load.side_effect = fatal
        monkeypatch.setattr(presidio_utils, "SpacyNlpEngine", lambda **_: engine)

    with pytest.raises(type(fatal)):
        presidio_utils.load_nlp_engine(classification_language=ClassificationLanguage.en)


def test_successful_downloader_exit_still_verifies_the_model(monkeypatch):
    monkeypatch.setattr(
        presidio_utils.spacy, "load", Mock(side_effect=[OSError("missing"), ValueError("still broken")])
    )
    monkeypatch.setattr(presidio_utils, "download", Mock(side_effect=SystemExit(0)))

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine(classification_language=ClassificationLanguage.en)

    assert failure.value.phase == "reload"


@pytest.mark.parametrize("download_error", [None, SystemExit(0)])
def test_missing_model_is_loaded_downloaded_then_verified(monkeypatch, download_error):
    operations = []

    def load(model_name):
        operations.append(("load", model_name))
        if len(operations) == 1:
            raise OSError("missing")
        return object()

    def download(model_name):
        operations.append(("download", model_name))
        if download_error is not None:
            raise download_error

    monkeypatch.setattr(presidio_utils.spacy, "load", load)
    monkeypatch.setattr(presidio_utils, "download", download)

    assert presidio_utils._load_spacy_model("en_core_web_md") is None
    assert operations == [
        ("load", "en_core_web_md"),
        ("download", "en_core_web_md"),
        ("load", "en_core_web_md"),
    ]


def test_real_missing_model_with_unavailable_download_is_typed(tmp_path, monkeypatch):
    model_path = str(tmp_path / "absent_model")
    monkeypatch.setattr(presidio_utils, "download", Mock(side_effect=ConnectionError("offline")))
    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine(model_name=model_path, supported_language="en")
    assert failure.value.phase == "download"
    assert failure.value.model_name == model_path
    assert isinstance(failure.value.__cause__, ConnectionError)


class _FakeModelEntryPoint:
    def __init__(self, name: str, loader):
        self.name = name
        self.group = "spacy_models"
        self.value = name
        self._loader = loader

    def load(self):
        return self._loader()


def _install_fake_spacy_entry_points(monkeypatch, entry_points: list[_FakeModelEntryPoint]):
    def fake_entry_points(*, group: str | None = None, name: str | None = None):
        if group != "spacy_models":
            return []
        return [ep for ep in entry_points if name is None or ep.name == name]

    monkeypatch.setattr(presidio_utils.importlib.metadata, "entry_points", fake_entry_points)


@pytest.mark.parametrize(
    ("language", "expected_lang_code"),
    [
        (ClassificationLanguage.en, "en"),
        (ClassificationLanguage.fr, "fr"),
    ],
)
def test_configured_model_override_loads_installed_spacy_package_once_without_download(
    monkeypatch, language, expected_lang_code
):
    import types

    import spacy

    loaded_nlp = spacy.blank("en")
    loaded_nlp.add_pipe("entity_ruler")
    load_mock = Mock(return_value=loaded_nlp)
    fake_module = types.SimpleNamespace(load=load_mock)
    download = Mock(side_effect=AssertionError("must stay local"))
    _install_fake_spacy_entry_points(monkeypatch, [_FakeModelEntryPoint("en_core_web_trf", lambda: fake_module)])
    monkeypatch.setattr(presidio_utils.spacy, "load", Mock(side_effect=AssertionError("must load via entry point")))
    monkeypatch.setattr(presidio_utils, "download", download)
    monkeypatch.setattr(spacy.cli, "download", download)

    engine = presidio_utils.load_nlp_engine_for_language(language, model_name="en_core_web_trf")

    assert engine.is_loaded()
    assert engine.get_supported_languages() == [expected_lang_code]
    assert engine.get_nlp(expected_lang_code) is loaded_nlp
    load_mock.assert_called_once_with()
    download.assert_not_called()


def test_configured_model_override_rejects_any_language_without_downloading_or_loading(monkeypatch):
    import spacy

    download = Mock(side_effect=AssertionError("must not download"))
    spacy_load = Mock(side_effect=AssertionError("must not load"))
    entry_points = Mock(side_effect=AssertionError("must not look up entry points"))
    monkeypatch.setattr(presidio_utils, "download", download)
    monkeypatch.setattr(spacy.cli, "download", download)
    monkeypatch.setattr(presidio_utils.spacy, "load", spacy_load)
    monkeypatch.setattr(presidio_utils.importlib.metadata, "entry_points", entry_points)
    presidio_utils.load_nlp_engine.cache_clear()

    with pytest.raises(ValueError, match=r"spacyModel.*any"):
        presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.any, model_name="en_core_web_trf")

    for allow_download in (False, True):
        with pytest.raises(ValueError, match=r"spacyModel.*any"):
            presidio_utils.load_nlp_engine(
                model_name="en_core_web_trf",
                supported_language="en",
                classification_language=ClassificationLanguage.any,
                allow_model_download=allow_download,
            )

    download.assert_not_called()
    spacy_load.assert_not_called()
    entry_points.assert_not_called()


def test_configured_model_override_loads_real_installed_en_model_for_french_workflow(monkeypatch):
    import spacy

    download = Mock(side_effect=AssertionError("must stay local"))
    monkeypatch.setattr(presidio_utils, "download", download)
    monkeypatch.setattr(spacy.cli, "download", download)

    engine = presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.fr, model_name="en_core_web_md")

    assert engine.is_loaded()
    assert engine.get_supported_languages() == ["fr"]
    assert engine.get_nlp("fr").meta["name"] == "core_web_md"
    download.assert_not_called()


def test_configured_model_override_ignores_broken_unrelated_model_entry_points(monkeypatch):
    import types

    import spacy

    healthy_nlp = spacy.blank("en")
    healthy_nlp.add_pipe("entity_ruler")
    broken_sibling = _FakeModelEntryPoint(
        "broken_other_trf",
        Mock(side_effect=ModuleNotFoundError("No module named 'spacy_transformers'")),
    )
    healthy_entry = _FakeModelEntryPoint("en_core_web_trf", lambda: types.SimpleNamespace(load=lambda: healthy_nlp))
    _install_fake_spacy_entry_points(monkeypatch, [broken_sibling, healthy_entry])

    engine = presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.fr, model_name="en_core_web_trf")

    assert engine.get_nlp("fr") is healthy_nlp
    broken_sibling._loader.assert_not_called()


def test_configured_model_override_wraps_missing_dependency_module_not_found_error(monkeypatch):
    broken_entry = _FakeModelEntryPoint(
        "en_core_web_trf",
        Mock(side_effect=ModuleNotFoundError("No module named 'spacy_transformers'")),
    )
    _install_fake_spacy_entry_points(monkeypatch, [broken_entry])

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.fr, model_name="en_core_web_trf")

    error = failure.value
    assert error.model_name == "en_core_web_trf"
    assert error.requested_language == "fr"
    assert error.effective_language == "fr"
    assert error.phase == "configured_model_load"
    assert isinstance(error.__cause__, ModuleNotFoundError)
    assert "Cause type: ModuleNotFoundError." in str(error)
    assert "not downloaded automatically" in str(error)


def test_configured_model_override_rejects_pipeline_without_active_entity_component(monkeypatch):
    import types

    import spacy

    # Mirrors fr_dep_news_trf (parser/morphologizer/attribute_ruler/lemmatizer, no NER pipe)
    no_ner_nlp = spacy.blank("fr")
    no_ner_nlp.add_pipe("attribute_ruler")
    no_ner_nlp.add_pipe("sentencizer")
    _install_fake_spacy_entry_points(
        monkeypatch,
        [_FakeModelEntryPoint("fr_dep_news_trf", lambda: types.SimpleNamespace(load=lambda: no_ner_nlp))],
    )

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.fr, model_name="fr_dep_news_trf")

    error = failure.value
    assert error.model_name == "fr_dep_news_trf"
    assert error.phase == "configured_model_load"
    assert "no active entity-producing component" in str(error)
    assert "not downloaded automatically" in str(error)
    assert presidio_utils.load_nlp_engine.cache_info().currsize == 0


def test_configured_model_override_rejects_disabled_ner_and_non_entity_span_ruler(monkeypatch):
    import types

    import spacy

    disabled_ner_nlp = spacy.load("en_core_web_md", disable=["ner"])
    span_only_nlp = spacy.blank("en")
    span_only_nlp.add_pipe("span_ruler", config={"annotate_ents": False})
    _install_fake_spacy_entry_points(
        monkeypatch,
        [
            _FakeModelEntryPoint("disabled_ner_model", lambda: types.SimpleNamespace(load=lambda: disabled_ner_nlp)),
            _FakeModelEntryPoint("span_only_model", lambda: types.SimpleNamespace(load=lambda: span_only_nlp)),
        ],
    )

    for model_name in ("disabled_ner_model", "span_only_model"):
        with pytest.raises(ClassificationModelLoadError) as failure:
            presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.en, model_name=model_name)
        assert failure.value.phase == "configured_model_load"
        assert "no active entity-producing component" in str(failure.value)


def test_configured_model_override_accepts_custom_entity_component_and_entity_annotating_span_ruler(monkeypatch):
    import types

    import spacy
    from spacy.language import Language

    component_name = "om_test_custom_doc_ents_component"
    if not Language.has_factory(component_name):

        @Language.component(component_name, assigns=["doc.ents"])
        def _custom_ner(doc):
            return doc

    custom_nlp = spacy.blank("en")
    custom_nlp.add_pipe(component_name)

    span_ents_nlp = spacy.blank("en")
    span_ents_nlp.add_pipe("span_ruler", config={"annotate_ents": True})

    _install_fake_spacy_entry_points(
        monkeypatch,
        [
            _FakeModelEntryPoint("company_custom_ner", lambda: types.SimpleNamespace(load=lambda: custom_nlp)),
            _FakeModelEntryPoint("company_span_ents", lambda: types.SimpleNamespace(load=lambda: span_ents_nlp)),
        ],
    )

    custom_engine = presidio_utils.load_nlp_engine_for_language(
        ClassificationLanguage.fr, model_name="company_custom_ner"
    )
    span_engine = presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.en, model_name="company_span_ents")

    assert custom_engine.get_nlp("fr") is custom_nlp
    assert span_engine.get_nlp("en") is span_ents_nlp


@pytest.mark.parametrize(
    "invalid_model",
    [
        "/tmp/company_en_ner",
        "../company_en_ner",
        "blank:en",
        "en_core_web_trf;echo",
        "en core web trf",
        "json",
        "os",
        "a" * 129,
    ],
)
def test_rejected_or_non_model_configured_override_never_loads_or_downloads(monkeypatch, invalid_model):
    load_mock = Mock(side_effect=AssertionError("must not invoke spacy.load"))
    download = Mock(side_effect=AssertionError("must stay local"))
    _install_fake_spacy_entry_points(
        monkeypatch,
        [_FakeModelEntryPoint("en_core_web_md", Mock(side_effect=AssertionError("must not load unrelated model")))],
    )
    monkeypatch.setattr(presidio_utils.spacy, "load", load_mock)
    monkeypatch.setattr(presidio_utils, "download", download)

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.fr, model_name=invalid_model)

    error = failure.value
    assert error.model_name == invalid_model
    assert error.requested_language == "fr"
    assert error.effective_language == "fr"
    assert error.phase == "configured_model_load"
    assert "not downloaded automatically" in str(error)
    assert "install-classification-models" not in str(error)
    load_mock.assert_not_called()
    download.assert_not_called()


def test_missing_configured_model_override_never_downloads(monkeypatch):
    load_mock = Mock(side_effect=AssertionError("must not load uninstalled model"))
    download = Mock(side_effect=AssertionError("must stay local"))
    _install_fake_spacy_entry_points(
        monkeypatch,
        [_FakeModelEntryPoint("en_core_web_md", Mock(side_effect=AssertionError("must not load unrelated model")))],
    )
    monkeypatch.setattr(presidio_utils.spacy, "load", load_mock)
    monkeypatch.setattr(presidio_utils, "download", download)

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.fr, model_name="en_core_web_trf")

    error = failure.value
    assert error.model_name == "en_core_web_trf"
    assert error.requested_language == "fr"
    assert error.effective_language == "fr"
    assert error.phase == "configured_model_load"
    assert "not downloaded automatically" in str(error)
    assert "install-classification-models" not in str(error)
    load_mock.assert_not_called()
    download.assert_not_called()


def test_invalid_configured_model_override_uses_local_model_guidance(monkeypatch):
    import types

    _install_fake_spacy_entry_points(
        monkeypatch,
        [
            _FakeModelEntryPoint(
                "company_en_ner",
                lambda: types.SimpleNamespace(load=Mock(side_effect=ValueError("invalid model config"))),
            )
        ],
    )

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.en, model_name="company_en_ner")

    error = failure.value
    assert error.phase == "configured_model_load"
    assert "not downloaded automatically" in str(error)
    assert "install-classification-models" not in str(error)


def test_configured_model_engine_failure_uses_local_model_guidance_and_is_not_cached(monkeypatch):
    import types

    import spacy

    nlp = spacy.blank("en")
    nlp.add_pipe("entity_ruler")
    _install_fake_spacy_entry_points(
        monkeypatch,
        [_FakeModelEntryPoint("company_en_ner", lambda: types.SimpleNamespace(load=lambda: nlp))],
    )
    monkeypatch.setattr(
        presidio_utils._PreloadedSpacyNlpEngine,
        "load",
        Mock(side_effect=[ValueError("invalid engine config"), None]),
    )

    with pytest.raises(ClassificationModelLoadError) as failure:
        presidio_utils.load_nlp_engine_for_language(ClassificationLanguage.en, model_name="company_en_ner")

    error = failure.value
    assert error.phase == "configured_model_load"
    assert "not downloaded automatically" in str(error)
    assert "install-classification-models" not in str(error)
    assert presidio_utils.load_nlp_engine.cache_info().currsize == 0
