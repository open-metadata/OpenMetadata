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
"""Actual dates qualified by personal meaning in their own column or clause."""

import re
from copy import copy
from itertools import pairwise

from dateutil.parser import isoparse
from presidio_analyzer import AnalysisExplanation, EntityRecognizer, RecognizerResult
from presidio_analyzer.nlp_engine import NlpArtifacts
from presidio_analyzer.predefined_recognizers import SpacyRecognizer

from metadata.pii.algorithms import presidio_constants
from metadata.pii.algorithms.preprocessing import MAX_NLP_TEXT_LENGTH
from metadata.pii.algorithms.presidio_patches import spells_out_a_date
from metadata.pii.algorithms.presidio_utils import ValidatedDateRecognizer

_PERSONAL_DATE_PATTERN_FRAGMENTS: tuple[str, ...] = (
    r"(?:date|day)_?of_?(?:birth|death)"
    r"|(?:birth|death)_?(?:date|day|dt|ts|time|timestamp|datetime)"
    r"|dob|dod",
    r"hire_?(?:date|dt)|employment_?(?:start_?|end_?)?date|employee_?(?:start|end)_?date"
    r"|(?:termination|retirement|resignation)_?date",
    r"(?:admission|discharge|appointment|diagnosis|treatment|medical_?test)_?date",
    r"(?:registration|sign_?up|account|onboarding|deletion|deactivation)_?date",
)

_PERSONAL_NAME = re.compile("|".join(f"(?:{fragment})" for fragment in _PERSONAL_DATE_PATTERN_FRAGMENTS))
_PERSONAL_COLUMN_PATTERNS = tuple(
    re.compile(rf"^(?:.*_)?(?:{fragment})(?:_.*)?$") for fragment in _PERSONAL_DATE_PATTERN_FRAGMENTS
)
_GENERIC_CONTEXT = frozenset(
    {"date", "dates", "time", "times", "datetime", "timestamp", "ts", "dt", "day", "month", "year"}
)
_DATE_TOKEN_CONTINUATION = r"[\w+/-]|[:.][^\s\"'(),;{}\[\]]"
_ISO_DATETIME = re.compile(
    r"(?<![\w.+/-])\d{4}-\d{2}-\d{2}[T ]\d{2}:[0-5]\d"
    r"(?::[0-5]\d(?:\.\d{1,6})?)?(?:Z|[+-]\d{2}:?[0-5]\d)?"
    rf"(?!{_DATE_TOKEN_CONTINUATION})"
)
_LABEL_TOKENS = re.compile(r"[^\W_]+")
# Labels may be separated by a short copula/punctuation, never another field or clause.
_LABEL_GAP = re.compile(r"[ \t:=\"'()\-]*(?:(?:is|was|on|at|of|the|as)[ \t:=\"'()\-]+){0,3}", re.IGNORECASE)
_MAX_LABEL_GAP = 32
_MAX_LABEL_TOKENS = 5


def _normalize_name(text: str) -> str:
    text = re.sub(r"([a-z])([A-Z])", r"\1_\2", text)
    return "_".join(re.findall(r"[^\W_]+", text.lower()))


class PersonalDateRecognizer(EntityRecognizer):
    """Compose existing date detectors; only this recognizer applies personal-date policy.

    Numeric/ISO and English date recall inherit the existing dateutil validator and
    the caller's model. Relative/localized text is not guaranteed by model availability.
    """

    def __init__(
        self,
        supported_language: str = "en",
        context: list[str] | None = None,
        supported_entities: list[str] | None = None,
    ):
        if supported_entities is not None and supported_entities != ["DATE_TIME"]:
            raise ValueError("PersonalDateRecognizer supports only DATE_TIME")
        super().__init__(
            supported_entities=["DATE_TIME"],
            supported_language=supported_language,
            name="PersonalDateRecognizer",
            context=context or [],
        )
        self._numeric = ValidatedDateRecognizer(supported_language=supported_language, context=[])
        self._spacy = SpacyRecognizer(
            supported_entities=["DATE_TIME"], supported_language=supported_language, context=[]
        )

    def load(self) -> None:
        pass

    def _configured_context(self) -> frozenset[str]:
        return frozenset(
            normalized
            for term in self.context or []
            if (normalized := _normalize_name(term)) and not set(normalized.split("_")) <= _GENERIC_CONTEXT
        )

    def _personal_name(self, text: str) -> bool:
        normalized = _normalize_name(text)
        padded = f"_{normalized}_"
        return any(pattern.fullmatch(normalized) for pattern in _PERSONAL_COLUMN_PATTERNS) or any(
            f"_{term}_" in padded for term in self._configured_context()
        )

    def _date_followed_by_label(self, text: str, result: RecognizerResult) -> bool:
        candidate = text[result.start : result.end]
        if (
            ":" in candidate
            or re.search(r"\dT\d|\d{4}-\d{2}-\d{2}[ \t]\d", candidate)
            or text[result.end : result.end + 1] != ":"
        ):
            return False
        return any(
            start >= result.end and self._adjacent(result, (start, end), text) for start, end in self._label_spans(text)
        )

    def _whole_candidate(self, text: str, result: RecognizerResult) -> bool:
        start, end = result.start, result.end
        return (
            0 <= start < end <= min(len(text), MAX_NLP_TEXT_LENGTH)
            and not (re.fullmatch(r"\d{4}-\d{2}-\d{2}", text[start:end]) and re.match(r"[T ]\d{2}:", text[end:]))
            and not (start and (text[start - 1].isalnum() or text[start - 1] in "_./+-"))
            and (not re.match(_DATE_TOKEN_CONTINUATION, text[end:]) or self._date_followed_by_label(text, result))
        )

    def _attribute(self, candidate: RecognizerResult) -> RecognizerResult:
        result = copy(candidate)
        result.recognition_metadata = dict(candidate.recognition_metadata or {})
        result.recognition_metadata[presidio_constants.RECOGNIZER_METADATA_IDENTIFIER] = self.id
        result.recognition_metadata[presidio_constants.RECOGNIZER_METADATA_NAME] = self.name
        if candidate.analysis_explanation:
            result.analysis_explanation = copy(candidate.analysis_explanation)
            result.analysis_explanation.recognizer = self.name
        return result

    def analyze(
        self, text: str, entities: list[str], nlp_artifacts: NlpArtifacts | None = None
    ) -> list[RecognizerResult]:
        if "DATE_TIME" not in entities:
            return []
        candidates = self._numeric.analyze(text, ["DATE_TIME"], nlp_artifacts)
        if nlp_artifacts is not None:
            candidates += self._spacy.analyze(text, ["DATE_TIME"], nlp_artifacts)
        for match in _ISO_DATETIME.finditer(text, 0, MAX_NLP_TEXT_LENGTH):
            try:
                isoparse(match.group())
            except ValueError:
                continue
            candidates.append(
                RecognizerResult(
                    entity_type="DATE_TIME",
                    start=match.start(),
                    end=match.end(),
                    score=1.0,
                    analysis_explanation=AnalysisExplanation(
                        recognizer=self.name, original_score=1.0, textual_explanation="Validated ISO datetime"
                    ),
                )
            )
        return [
            self._attribute(candidate)
            for candidate in candidates
            if self._whole_candidate(text, candidate) and spells_out_a_date(text[candidate.start : candidate.end])
        ]

    def _label_spans(self, text: str) -> list[tuple[int, int]]:
        tokens: list[tuple[int, int]] = []
        for token in _LABEL_TOKENS.finditer(text):
            boundaries = [
                token.start(),
                *(token.start() + m.start() + 1 for m in re.finditer(r"[a-z][A-Z]", token.group())),
                token.end(),
            ]
            tokens.extend(pairwise(boundaries))
        configured = self._configured_context()
        spans: list[tuple[int, int]] = []
        for index, (start, _) in enumerate(tokens):
            for _, end in tokens[index : index + _MAX_LABEL_TOKENS]:
                label = text[start:end]
                if len(label) > 128 or re.search(r"[;,\n\r{}\[\]]", label):
                    break
                normalized = _normalize_name(label)
                if _PERSONAL_NAME.fullmatch(normalized) or normalized in configured:
                    spans.append((start, end))
        return spans

    @staticmethod
    def _adjacent(result: RecognizerResult, label: tuple[int, int], text: str) -> bool:
        start, end = label
        if result.end <= start and re.match(r"[ \t\"']*[:=]", text[end:]):
            return False
        gap = (
            text[end : result.start]
            if end <= result.start
            else text[result.end : start]
            if result.end <= start
            else None
        )
        return gap is not None and len(gap) <= _MAX_LABEL_GAP and _LABEL_GAP.fullmatch(gap) is not None

    def enhance_using_context(
        self,
        text: str,
        raw_recognizer_results: list[RecognizerResult],
        other_raw_recognizer_results: list[RecognizerResult],
        nlp_artifacts: NlpArtifacts,
        context: list[str] | None = None,
    ) -> list[RecognizerResult]:
        if self._personal_name("_".join(context or [])):
            return raw_recognizer_results
        labels = self._label_spans(text)
        return [
            result for result in raw_recognizer_results if any(self._adjacent(result, label, text) for label in labels)
        ]
