import copy
from collections.abc import Sequence
from dataclasses import dataclass
from itertools import groupby
from typing import final

from presidio_analyzer import (
    AnalyzerEngine,
    EntityRecognizer,
    RecognizerRegistry,
    RecognizerResult,
)
from presidio_analyzer.nlp_engine import NlpArtifacts, NlpEngine
from presidio_analyzer.predefined_recognizers import SpacyRecognizer
from pydantic import BaseModel

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.table import Column
from metadata.generated.schema.type import recognizer, tagLabelRecognizerMetadata
from metadata.generated.schema.type.classificationLanguages import (
    ClassificationLanguage,
)
from metadata.generated.schema.type.predefinedRecognizer import Name
from metadata.generated.schema.type.recognizer import RecognizerException
from metadata.pii.algorithms import presidio_constants
from metadata.pii.algorithms.feature_extraction import split_column_name
from metadata.pii.algorithms.preprocessing import ner_normalize_values
from metadata.pii.algorithms.presidio_patches import (
    PresidioRecognizerResultPatcher,
    combine_patchers,
    date_time_patcher,
    named_entity_patcher,
)
from metadata.pii.algorithms.presidio_recognizer_factory import (
    PresidioRecognizerFactory,
)
from metadata.pii.algorithms.presidio_utils import (
    explain_recognition_results,
    load_nlp_engine_for_language,
    normalize_spacy_model_name,
)
from metadata.utils.fqn import FQN_SEPARATOR

TARGET_MAP = {
    recognizer.Target.content: tagLabelRecognizerMetadata.Target.content,
    recognizer.Target.column_name: tagLabelRecognizerMetadata.Target.column_name,
}

_NAMED_ENTITY_TYPES = frozenset({"PERSON", "LOCATION", "NRP"})
_MIN_DISTINCT_UNCONTEXTUALIZED_NER_MATCHES = 2
# Keeps the first N parses and evicts none: ADR:2026-11-26-auto-classification-memoizes-the-first-500-spacy-parses-per-column
NLP_ARTIFACTS_MEMO_MAX_SIZE = 500


def _column_fqn_named_by(entity_link: str) -> str | None:
    """The FQN of the table column a recognizer exception's entity link names, or None.

    The link names the column by its path under the table, as a test case link does
    (ADR:2026-11-19-recognizer-exception-links-address-columns-like-test-case-links): a nested column
    as a dotted path (``contact.email``) and a column whose own name has a dot in it quoted
    (``"user.email"``), so the path is the rest of the column's FQN.
    """
    parts = entity_link.removeprefix("<#E::").removesuffix(">").split("::")
    if len(parts) != 4 or parts[0] != "table" or parts[2] != "columns":
        return None
    table_fqn, column_path = parts[1], parts[3]
    return f"{table_fqn}{FQN_SEPARATOR}{column_path}"


@dataclass(frozen=True)
class _RecognitionEvidence:
    value: str
    result: RecognizerResult


def _is_spacy_named_entity(result: RecognizerResult) -> bool:
    metadata = result.recognition_metadata or {}
    return (
        result.entity_type in _NAMED_ENTITY_TYPES
        and metadata.get(presidio_constants.RECOGNIZER_METADATA_NAME) == Name.SpacyRecognizer.value
    )


def _is_uncontextualized_spacy_named_entity(result: RecognizerResult) -> bool:
    metadata = result.recognition_metadata or {}
    return _is_spacy_named_entity(result) and not metadata.get(RecognizerResult.IS_SCORE_ENHANCED_BY_CONTEXT_KEY)


def _normalized_match(evidence: _RecognitionEvidence) -> str:
    result = evidence.result
    if not 0 <= result.start < result.end <= len(evidence.value):
        return ""
    return " ".join(evidence.value[result.start : result.end].casefold().split())


def _corroborated_content_results(evidence: Sequence[_RecognitionEvidence]) -> list[RecognizerResult]:
    """Drop an isolated, uncontextualized spaCy named-entity guess.

    Pattern recognizers, vetted date results and context-enhanced NER results are strong
    enough to stand on their own. Each uncontextualized statistical NER type needs one
    independent corroborating entity so a repeated model mistake does not classify the
    whole column.

    Distinct matches are a recall-first heuristic, not proof that an entity is PII: two
    different spaCy mistakes can still corroborate each other. spaCy assigns the same
    recognizer score to both real and mistaken entities, so a higher score threshold would
    not distinguish them, while requiring more matches would miss sparse PII again.
    """
    distinct_matches_by_entity: dict[str, set[str]] = {}
    for item in evidence:
        if _is_uncontextualized_spacy_named_entity(item.result) and (match := _normalized_match(item)):
            distinct_matches_by_entity.setdefault(item.result.entity_type, set()).add(match)

    corroborated_entities = {
        entity_type
        for entity_type, matches in distinct_matches_by_entity.items()
        if len(matches) >= _MIN_DISTINCT_UNCONTEXTUALIZED_NER_MATCHES
    }
    return [
        item.result
        for item in evidence
        if not _is_uncontextualized_spacy_named_entity(item.result) or item.result.entity_type in corroborated_entities
    ]


class TagAnalysis(BaseModel):
    tag: Tag
    score: float
    explanation: str | None
    recognizer_results: list[RecognizerResult] = []
    target: recognizer.Target | None = None
    column_name_matched: bool = False

    @final
    class Config:
        arbitrary_types_allowed = True


@final
class TagAnalyzer:
    """An adapter that allows easy obtention of presidio EntityRecognizers from Tag's configuration"""

    tag: Tag

    def __init__(
        self,
        tag: Tag,
        column: Column,
        nlp_engine: NlpEngine,
        language: ClassificationLanguage = ClassificationLanguage.en,
        nlp_artifacts_memo: dict[tuple[str, str], NlpArtifacts] | None = None,
        spacy_model: str | None = None,
    ):
        self.tag = tag
        self._column = column
        self._nlp_engine = nlp_engine
        self._language = language
        self._spacy_model = normalize_spacy_model_name(spacy_model)
        # spaCy parsing dominates classification CPU and does not depend on the tag, so the
        # analyzers of one column share a memo instead of re-parsing every sample value per tag.
        self._nlp_artifacts_memo: dict[tuple[str, str], NlpArtifacts] = (
            {} if nlp_artifacts_memo is None else nlp_artifacts_memo
        )

    def _nlp_artifacts(self, value: str, language: str, nlp_engine: NlpEngine) -> NlpArtifacts:
        key = (language, value)
        artifacts = self._nlp_artifacts_memo.get(key)
        if artifacts is None:
            artifacts = nlp_engine.process_text(value, language)
            if len(self._nlp_artifacts_memo) < NLP_ARTIFACTS_MEMO_MAX_SIZE:
                self._nlp_artifacts_memo[key] = artifacts
        return artifacts

    def should_skip_recognizer(self, exception_list: list[RecognizerException]):
        # Compare FQNs rather than links: splitting the column FQN on every dot to build its link broke
        # a quoted name such as "user.email" apart and put a nested column's parent into the table name.
        column_fqn = self._column.fullyQualifiedName.root  # pyright: ignore[reportOptionalMemberAccess]
        return any(_column_fqn_named_by(exception.entityLink.root) == column_fqn for exception in exception_list)

    def _supports_language(self, created: EntityRecognizer) -> bool:
        return self._language is ClassificationLanguage.any or created.supported_language in {
            ClassificationLanguage.any.value,
            self._language.value,
        }

    def get_recognizers_by(self, target: recognizer.Target) -> list[EntityRecognizer]:
        if self.tag.autoClassificationEnabled is False:
            return []

        recognizers: list[EntityRecognizer] = []

        for recognizer in self.tag.recognizers or []:  # noqa: F402
            if (
                recognizer.target is not target
                or recognizer.enabled is False
                or self.should_skip_recognizer(recognizer.exceptionList or [])
            ):
                continue

            created = PresidioRecognizerFactory.create_recognizer(recognizer)
            if created is not None and self._supports_language(created):
                recognizers.append(created)

        return recognizers

    @property
    def content_recognizers(self) -> list[EntityRecognizer]:
        return self.get_recognizers_by(recognizer.Target.content)

    @property
    def column_recognizers(self) -> list[EntityRecognizer]:
        return self.get_recognizers_by(recognizer.Target.column_name)

    @property
    def _column_name(self) -> str:
        return self._column.name.root

    def _normalize_recognizer_language(
        self, recognizer_obj: EntityRecognizer, effective_language: str, *, force: bool = False
    ) -> EntityRecognizer:
        """Normalize recognizer language to effective_language for Presidio registry lookup.

        Presidio's RecognizerRegistry uses strict equality on supported_language,
        so 'any' will not match specific language codes like 'en'. When a workflow configures
        one spaCy model override for an 'any' workflow, all recognizers share that loaded engine.
        """
        if not force and recognizer_obj.supported_language != ClassificationLanguage.any.value:
            return recognizer_obj
        if recognizer_obj.supported_language == effective_language:
            return recognizer_obj
        recognizer_copy = copy.copy(recognizer_obj)
        recognizer_copy.supported_language = effective_language
        return recognizer_copy

    def build_analyzer_with(
        self,
        recognizers: list[EntityRecognizer],
        nlp_engine: NlpEngine | None = None,
        effective_language: str | None = None,
        *,
        normalize_all_languages: bool = False,
    ) -> AnalyzerEngine:
        effective_lang = effective_language or self._language.value
        if effective_lang == ClassificationLanguage.any.value:
            raise ValueError(
                "build_analyzer_with requires a concrete language when the analyzer language is 'any'. "
                "Pass effective_language explicitly."
            )
        normalized_recs = [
            self._normalize_recognizer_language(rec, effective_lang, force=normalize_all_languages)
            for rec in recognizers
        ]
        supported_languages = list(dict.fromkeys(rec.supported_language for rec in normalized_recs))
        recognizer_registry = RecognizerRegistry(recognizers=normalized_recs, supported_languages=supported_languages)
        effective_nlp = nlp_engine if nlp_engine is not None else self._nlp_engine
        return AnalyzerEngine(
            registry=recognizer_registry,
            nlp_engine=effective_nlp,
            supported_languages=supported_languages,
        )

    def _analyze_with(
        self,
        text_or_values: str | Sequence[str],
        recognizers: list[EntityRecognizer],
        context: list[str] | None = None,
        result_patcher: PresidioRecognizerResultPatcher | None = None,
    ) -> list[_RecognitionEvidence]:
        values = [text_or_values] if isinstance(text_or_values, str) else list(text_or_values)
        evidence: list[_RecognitionEvidence] = []

        if self._language is not ClassificationLanguage.any:
            analyzer = self.build_analyzer_with(recognizers)
            for value in values:
                value_results = analyzer.analyze(
                    value,
                    language=self._language.value,
                    context=context,
                    return_decision_process=True,
                    nlp_artifacts=self._nlp_artifacts(value, self._language.value, self._nlp_engine),
                )
                patched_results = result_patcher(value_results, value) if result_patcher else value_results
                evidence.extend(_RecognitionEvidence(value=value, result=result) for result in patched_results)
            return evidence

        if self._spacy_model is not None:
            if not recognizers:
                return evidence
            effective_nlp = self._nlp_engine
            effective_lang = effective_nlp.get_supported_languages()[0]
            analyzer = self.build_analyzer_with(
                recognizers,
                nlp_engine=effective_nlp,
                effective_language=effective_lang,
                normalize_all_languages=True,
            )
            for value in values:
                value_results = analyzer.analyze(
                    value,
                    language=effective_lang,
                    context=context,
                    return_decision_process=True,
                    nlp_artifacts=self._nlp_artifacts(value, effective_lang, effective_nlp),
                )
                patched_results = result_patcher(value_results, value) if result_patcher else value_results
                evidence.extend(_RecognitionEvidence(value=value, result=result) for result in patched_results)
            return evidence

        sorted_recs = sorted(recognizers, key=lambda r: r.supported_language)
        for lang, group in groupby(sorted_recs, key=lambda r: r.supported_language):
            lang_recognizers = list(group)
            effective_nlp = load_nlp_engine_for_language(ClassificationLanguage(lang))
            effective_lang = effective_nlp.get_supported_languages()[0]

            analyzer = self.build_analyzer_with(
                lang_recognizers,
                nlp_engine=effective_nlp,
                effective_language=effective_lang,
            )
            for value in values:
                value_results = analyzer.analyze(
                    value,
                    language=effective_lang,
                    context=context,
                    return_decision_process=True,
                    nlp_artifacts=self._nlp_artifacts(value, effective_lang, effective_nlp),
                )
                patched_results = result_patcher(value_results, value) if result_patcher else value_results
                evidence.extend(_RecognitionEvidence(value=value, result=result) for result in patched_results)
        return evidence

    def _analyze_upper_cased_names(
        self,
        str_values: Sequence[str],
        content_recognizers: list[EntityRecognizer],
        context: list[str],
        result_patcher: PresidioRecognizerResultPatcher,
    ) -> list[_RecognitionEvidence]:
        """Re-run spaCy NER on title-cased copies of ALL-CAPS values.

        spaCy NER is trained on mixed-case text and misses names such as "SERGE DUPONT".
        Only spaCy named-entity recognizers and only values whose casing changed are
        re-analyzed: pattern recognizers must keep seeing the original casing, and
        unchanged values would only repeat the first pass.
        """
        ner_recognizers: list[EntityRecognizer] = [
            rec
            for rec in content_recognizers
            if isinstance(rec, SpacyRecognizer) and _NAMED_ENTITY_TYPES.intersection(rec.supported_entities)
        ]
        if not ner_recognizers:
            return []
        normalized_values = [
            normalized
            for original, normalized in zip(str_values, ner_normalize_values(list(str_values)), strict=True)
            if normalized != original
        ]
        if not normalized_values:
            return []
        return [
            evidence
            for evidence in self._analyze_with(
                normalized_values,
                ner_recognizers,
                context=context,
                result_patcher=result_patcher,
            )
            if _is_spacy_named_entity(evidence.result)
        ]

    def analyze(
        self,
        str_values: Sequence[str],
        run_column_analysis: bool = False,
    ) -> TagAnalysis:
        content_results: list[RecognizerResult] = []
        content_score = 0.0
        if str_values:
            content_recognizers = self.content_recognizers
            if content_recognizers:
                context = split_column_name(self._column_name)
                result_patcher = combine_patchers(date_time_patcher, named_entity_patcher)
                content_evidence = self._analyze_with(
                    str_values,
                    content_recognizers,
                    context=context,
                    result_patcher=result_patcher,
                )
                content_evidence += self._analyze_upper_cased_names(
                    str_values, content_recognizers, context, result_patcher
                )
                content_results = _corroborated_content_results(content_evidence)
                # Use the maximum individual recogniser score rather than the average over all
                # sampled values.  Averaging dilutes genuine PII hits: a single social-insurance
                # number among 50 sampled rows would score 0.85 / 50 = 0.017 — far below any
                # reasonable minimumConfidence.  For a security control, sensitivity is
                # contaminating, not statistical: one confirmed hit is enough to classify the
                # column as PII. Statistical named-entity guesses are corroborated above before
                # they are eligible for this maximum. (Fixes #32070)
                content_score = max((r.score for r in content_results), default=0.0)

        column_results: list[RecognizerResult] = []
        column_score = 0.0
        if run_column_analysis:
            column_recognizers = self.column_recognizers
            if column_recognizers:
                column_results = [
                    evidence.result for evidence in self._analyze_with(self._column_name, column_recognizers)
                ]
                column_score = min(sum(r.score for r in column_results), 1.0)

        column_wins = column_score >= content_score and bool(column_results)
        score = max(content_score, column_score)
        target = recognizer.Target.column_name if column_wins else recognizer.Target.content
        winning_results = column_results if column_wins else content_results
        all_results = (column_results + content_results) if column_wins else (content_results + column_results)

        return TagAnalysis(
            tag=self.tag,
            score=score,
            explanation=explain_recognition_results(all_results) if all_results else None,
            recognizer_results=winning_results,
            target=target if winning_results else None,
            column_name_matched=bool(column_results),
        )

    def __repr__(self) -> str:
        return f"<{self.__class__.__name__} tag={self.tag.fullyQualifiedName}>"
