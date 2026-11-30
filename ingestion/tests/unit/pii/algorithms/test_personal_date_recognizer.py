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
from copy import copy

import pytest
import spacy
from presidio_analyzer.nlp_engine import NlpArtifacts
from spacy.tokens import Span

from metadata.pii.algorithms import presidio_constants
from metadata.pii.algorithms.personal_date_recognizer import PersonalDateRecognizer
from metadata.pii.algorithms.sample_context import MappingKeyNlpArtifacts


@pytest.fixture
def artifacts():
    def make(text, dates=()):
        doc = spacy.blank("en")(text)
        spans = [doc.char_span(start, end, label="DATE_TIME") for start, end in dates]
        assert all(isinstance(span, Span) for span in spans)
        return NlpArtifacts(
            entities=spans,
            tokens=doc,
            tokens_indices=[t.idx for t in doc],
            lemmas=[t.text.lower() for t in doc],
            nlp_engine=None,
            language="en",
        )

    return make


def recognize(recognizer, text, artifacts, context=None, keys=()):
    nlp = artifacts(text)
    if keys:
        nlp = MappingKeyNlpArtifacts(nlp, keys)
    raw = recognizer.analyze(text, ["DATE_TIME"], nlp)
    return recognizer.enhance_using_context(text, raw, [], nlp, context)


@pytest.mark.parametrize(
    "text,expected",
    [
        ("date of birth: 1990-04-12", True),
        ("1990-04-12 (date of birth)", True),
        ("1990-04-12: date of birth", True),
        ("1990-04-12 = dob", True),
        ("1990-04-12:99", False),
        ('"dob": "1990-04-12"', True),
        ("birthDate was 1990-04-12", True),
        ("DOB unavailable; created_at: 2025-01-01", False),
        ("DOB unavailable\ncreated_at: 2025-01-01", False),
        ('{"dob":null,"created_at":"2025-01-01"}', False),
        ('{"dob":{"updated_at":"2024-01-01"}}', False),
        ("DOB unavailable, created_at: 2025-01-01", False),
        ("date of birth is unavailable ticket 123", False),
        ("DOB unavailable ticket 1999", False),
        ("adobe: 1990-04-12", False),
        ("dobby: 1990-04-12", False),
    ],
)
def test_candidate_requires_adjacent_personal_label(text, expected, artifacts):
    results = recognize(PersonalDateRecognizer(), text, artifacts)
    assert bool(results) is expected


def test_each_date_has_its_own_clause(artifacts):
    text = "DOB: 1990-04-12; created_at: 2025-01-01"
    results = recognize(PersonalDateRecognizer(), text, artifacts)
    assert {text[r.start : r.end] for r in results} == {"1990-04-12"}


@pytest.mark.parametrize(
    "text",
    [
        "123",
        "1999",
        "29.99",
        "1990-02-31",
        "31/02/1990",
        "prefix1990-04-12",
        "1990-04-12suffix",
        "1990-04-12T99:99:99Z",
        "1990-04-12 99:99:99",
        "1990-04-12T01:02:03+02:99",
        "1990-04-12T12:30:00Zjunk",
        "1990-04-12T01:02:xx",
        "1990-04-12T01:02:03.abc",
        "1990-04-12T01:02:03Z.invalid",
        "1990-04-12 01:02:xx",
        "1990-04-12T01:02:.abc",
    ],
)
def test_personal_context_does_not_validate_numbers_or_malformed_dates(text, artifacts):
    assert recognize(PersonalDateRecognizer(), text, artifacts, context=["dob"]) == []


@pytest.mark.parametrize(
    "text",
    [
        "1990-04-12",
        "12/04/1990",
        "12.04.1990",
        "1990/04/12",
        "1990-04-12T01:02:03Z",
        "1990-04-12T01:02:03.123+02:00",
        "1990-04-12 01:02:03+00:00",
    ],
)
def test_valid_numeric_formats(text, artifacts):
    assert recognize(PersonalDateRecognizer(), text, artifacts, context=["birth", "date"])


@pytest.mark.parametrize(
    "keys,expected",
    [
        (("profile", "dob"), True),
        (("birth", "date"), True),
        (("dob", "updated_at"), True),
        (("created_at",), False),
        (("dobby",), False),
    ],
)
def test_only_own_joined_path_qualifies(keys, expected, artifacts):
    assert bool(recognize(PersonalDateRecognizer(), "1990-04-12", artifacts, keys=keys)) is expected


def test_configured_context_excludes_generic_terms(artifacts):
    recognizer = PersonalDateRecognizer(context=["date", "timestamp", "geburtsdatum"])
    assert recognize(recognizer, "1990-04-12", artifacts, context=["geburtsdatum"])
    assert recognize(recognizer, "geburtsdatum: 1990-04-12", artifacts)
    assert recognize(recognizer, "1990-04-12", artifacts, context=["date"]) == []
    assert recognize(recognizer, "date: 1990-04-12", artifacts) == []


@pytest.mark.parametrize("text", ["April 12, 1990", "12 April 1990", "March 1990"])
def test_spacy_dates_keep_internal_comma_and_original_span(text, artifacts):
    sample = "date of birth: " + text
    nlp = artifacts(sample, [(15, len(sample))])
    rec = PersonalDateRecognizer()
    raw = rec.analyze(sample, ["DATE_TIME"], nlp)
    results = rec.enhance_using_context(sample, raw, [], nlp)
    assert any(sample[r.start : r.end] == text for r in results)


def test_identity_uses_current_outer_recognizer_after_copy(artifacts):
    rec = copy(PersonalDateRecognizer(supported_language="any"))
    rec.name = "ConfiguredPersonalDate"
    results = recognize(rec, "1990-04-12", artifacts, context=["dob"])
    assert results
    for result in results:
        assert result.recognition_metadata[presidio_constants.RECOGNIZER_METADATA_IDENTIFIER] == rec.id
        assert result.recognition_metadata[presidio_constants.RECOGNIZER_METADATA_NAME] == rec.name
        assert result.analysis_explanation.recognizer == rec.name


def test_rejects_non_date_entities():
    with pytest.raises(ValueError, match="DATE_TIME"):
        PersonalDateRecognizer(supported_entities=["PERSON"])


def test_artifact_carrier_preserves_all_base_fields_and_trace(artifacts):
    base = artifacts("1990-04-12")
    wrapped = MappingKeyNlpArtifacts(base, ("profile", "dob"))
    assert isinstance(wrapped, NlpArtifacts)
    assert set(base.__dict__) == {"entities", "tokens", "lemmas", "tokens_indices", "keywords", "nlp_engine", "scores"}
    for key, value in base.__dict__.items():
        assert wrapped.__dict__[key] is value
    assert wrapped.to_json() == base.to_json()
    assert wrapped.mapping_keys == ("profile", "dob")
    with pytest.raises(AttributeError):
        wrapped.mapping_keys = ("created_at",)


def test_no_artifacts_numeric_path_is_supported():
    rec = PersonalDateRecognizer()
    results = rec.analyze("1990-04-12", ["DATE_TIME"])
    assert results
    assert {"1990-04-12"[r.start : r.end] for r in results} == {"1990-04-12"}
    assert rec.analyze("1990-04-12", ["PERSON"]) == []


def test_delegated_nlp_candidates_do_not_borrow_external_result_context(artifacts):
    text = "1990-04-12"
    nlp = artifacts(text, [(0, len(text))])
    rec = PersonalDateRecognizer()
    raw = rec.analyze(text, ["DATE_TIME"], nlp)
    assert raw
    assert rec.enhance_using_context(text, raw, raw, nlp, context=["created", "at"]) == []


def test_distinct_key_carriers_do_not_change_shared_artifacts(artifacts):
    base = artifacts("1990-04-12")
    personal = MappingKeyNlpArtifacts(base, ("dob",))
    operational = MappingKeyNlpArtifacts(base, ("created_at",))
    rec = PersonalDateRecognizer()
    raw = rec.analyze("1990-04-12", ["DATE_TIME"], personal)
    assert rec.enhance_using_context("1990-04-12", raw, [], personal)
    assert rec.enhance_using_context("1990-04-12", raw, [], operational) == []
    assert personal.to_json() == operational.to_json() == base.to_json()


@pytest.mark.parametrize("suffix", [":xx", ".abc", ":.abc"])
def test_adjacent_label_does_not_admit_malformed_timestamp_prefix(suffix, artifacts):
    text = f"dob: 1990-04-12T01:02{suffix}"
    assert recognize(PersonalDateRecognizer(), text, artifacts) == []


@pytest.mark.parametrize(
    "text,date_text",
    [
        ("1990-04-12: date of birth", "1990-04-12"),
        ("1990-04-12:dob", "1990-04-12"),
        ("1990-04-12:date of birth", "1990-04-12"),
        ("1990-04-12=dob", "1990-04-12"),
        ("dob:1990-04-12", "1990-04-12"),
        ("date of birth:1990-04-12", "1990-04-12"),
        ("dob=1990-04-12", "1990-04-12"),
        ("12/04/1990:dob", "12/04/1990"),
        ("1990-04-12 = dob", "1990-04-12"),
        ("dob: 1990-04-12T01:02:03Z.", "1990-04-12T01:02:03Z"),
        ('"dob": "1990-04-12T01:02:03+02:00"', "1990-04-12T01:02:03+02:00"),
        ("1990-04-12T01:02:03Z: date of birth", "1990-04-12T01:02:03Z"),
    ],
)
def test_date_token_boundaries_preserve_label_separators_and_terminal_punctuation(text, date_text, artifacts):
    results = recognize(PersonalDateRecognizer(), text, artifacts)
    assert {text[result.start : result.end] for result in results} == {date_text}


@pytest.mark.parametrize(
    "text",
    ["1990-04-12:xx", "1990-04-12T01:02:xx", "1990-04-12T01:02:dob", "1990-04-12T01:02:03.abc", "1990-04-12 99:99:99"],
)
def test_personal_column_does_not_turn_attached_continuation_into_label(text, artifacts):
    assert recognize(PersonalDateRecognizer(), text, artifacts, context=["dob"]) == []


def test_date_only_label_separator_uses_own_configured_terms(artifacts):
    rec = PersonalDateRecognizer(context=["geburtsdatum"])
    text = "1990-04-12:geburtsdatum"
    results = recognize(rec, text, artifacts)
    assert {text[r.start : r.end] for r in results} == {"1990-04-12"}


@pytest.mark.parametrize("fraction", ["", ".1", ".12", ".1234", ".12345"])
@pytest.mark.parametrize("offset", ["", "Z", "+02:00", "+0200", "-0430"])
def test_iso_offsets_and_fraction_lengths_preserve_full_candidate(fraction, offset, artifacts):
    date_text = f"1990-04-12T01:02:03{fraction}{offset}"
    text = f"dob: {date_text}"
    rec = PersonalDateRecognizer()
    results = recognize(rec, text, artifacts)
    assert {text[result.start : result.end] for result in results} == {date_text}
    assert all(result.score == 1.0 for result in results)
    assert all(
        result.recognition_metadata[presidio_constants.RECOGNIZER_METADATA_IDENTIFIER] == rec.id for result in results
    )
    assert recognize(rec, date_text, artifacts, context=["created_at"]) == []


@pytest.mark.parametrize(
    "date_text",
    [
        "1990-02-31T01:02:03+0200",
        "1990-04-12T24:00:00+0200",
        "1990-04-12T25:02:03.1+0200",
        "1990-04-12T01:60:03.12+0200",
        "1990-04-12T01:02:60.1234+0200",
        "1990-04-12T01:02:03.12345+2400",
        "1990-04-12T01:02:03.1+0260",
        "1990-04-12T01:02:03.1234567+0200",
        "1990-04-12T01:02:03.12+0200junk",
        "1990-04-12T01:02:03.1234+02:xx",
    ],
)
def test_invalid_iso_offsets_and_fractions_do_not_admit_prefix(date_text, artifacts):
    assert recognize(PersonalDateRecognizer(), f"dob: {date_text}", artifacts) == []
