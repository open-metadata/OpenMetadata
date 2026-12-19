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
Factory for creating Presidio recognizers from OpenMetadata recognizer configurations.
"""

import re
from collections.abc import Callable
from typing import Any, cast

import regex
from presidio_analyzer import EntityRecognizer, predefined_recognizers
from presidio_analyzer import Pattern as PresidioPattern
from presidio_analyzer import PatternRecognizer as PresidioPatternRecognizer

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.type.contextRecognizer import ContextRecognizer
from metadata.generated.schema.type.customRecognizer import CustomRecognizer
from metadata.generated.schema.type.exactTermsRecognizer import ExactTermsRecognizer
from metadata.generated.schema.type.patternRecognizer import PatternRecognizer
from metadata.generated.schema.type.predefinedRecognizer import PredefinedRecognizer
from metadata.generated.schema.type.recognizer import Recognizer
from metadata.generated.schema.type.recognizers.regexFlags import RegexFlags
from metadata.pii.algorithms.personal_date_recognizer import PersonalDateRecognizer
from metadata.pii.algorithms.presidio_utils import (
    decorate_recognizer,
    enhance_using_context,
    filter_enhanced_results_below_threshold,
    recognizer_factories,
)
from metadata.utils.logger import pii_logger

logger = pii_logger()


class PresidioRecognizerFactory:
    """Factory for creating Presidio recognizers from OpenMetadata configurations."""

    @staticmethod
    def create_recognizer(recognizer_config: Recognizer, tag_fqn: str = "Unknown") -> EntityRecognizer | None:
        """
        Create a Presidio recognizer from an OpenMetadata recognizer configuration.

        Args:
            recognizer_config: The recognizer configuration from OpenMetadata
            tag_fqn: The fully qualified name of the tag this recognizer belongs to

        Returns:
            A Presidio EntityRecognizer or None if creation fails
        """
        if not recognizer_config.enabled:
            return None

        config = recognizer_config.recognizerConfig.root

        if isinstance(config, PatternRecognizer):
            recognizer = PresidioRecognizerFactory._create_pattern_recognizer(config, recognizer_config, tag_fqn)
        elif isinstance(config, ExactTermsRecognizer):
            recognizer = PresidioRecognizerFactory._create_exact_terms_recognizer(config, recognizer_config, tag_fqn)
        elif isinstance(config, ContextRecognizer):
            recognizer = PresidioRecognizerFactory._create_context_recognizer(config, recognizer_config, tag_fqn)
        elif isinstance(config, CustomRecognizer):
            recognizer = PresidioRecognizerFactory._create_custom_recognizer(config, recognizer_config)
        elif isinstance(config, PredefinedRecognizer):  # pyright: ignore[reportUnnecessaryIsInstance]
            recognizer = PresidioRecognizerFactory._create_predefined_recognizer(config, recognizer_config)
        else:
            logger.warning(f"Unknown recognizer type for {recognizer_config.name}")
            return None

        decorators: list[Callable[[EntityRecognizer], EntityRecognizer]] = [
            enhance_using_context,
        ]

        if threshold := recognizer_config.confidenceThreshold:
            decorators.append(filter_enhanced_results_below_threshold(threshold))

        if recognizer:
            recognizer = decorate_recognizer(*decorators)(recognizer)

        return recognizer

    @staticmethod
    def _get_regex_flags(flags: RegexFlags | None) -> int | None:
        if flags is None:
            return re.IGNORECASE | re.DOTALL | re.MULTILINE

        re_flags = 0
        if flags.ignoreCase:
            re_flags |= re.IGNORECASE
        if flags.dotAll:
            re_flags |= re.DOTALL
        if flags.multiline:
            re_flags |= re.MULTILINE

        return re_flags

    @staticmethod
    def _create_pattern_recognizer(
        config: PatternRecognizer,
        recognizer_config: Recognizer,
        tag_fqn: str,
    ) -> PresidioPatternRecognizer | None:
        """Create a pattern-based recognizer, or None if Presidio cannot run its patterns."""
        patterns: list[PresidioPattern] = []
        for pattern_config in config.patterns:
            patterns.append(  # noqa: PERF401
                PresidioPattern(
                    name=pattern_config.name,
                    regex=pattern_config.regex,
                    score=pattern_config.score or 0.8,
                )
            )

        flags = PresidioRecognizerFactory._get_regex_flags(config.regexFlags)
        try:
            # Presidio compiles patterns with `regex` on first use, so a pattern that cannot be
            # compiled (invalid, or nested too deeply for the parser) would otherwise fail every
            # column this recognizer is built for, along with its other tags.
            for pattern in patterns:
                regex.compile(pattern.regex, flags=flags or 0)
            recognizer = PresidioPatternRecognizer(
                supported_entity=tag_fqn,
                patterns=patterns,
                name=recognizer_config.name.root,
                supported_language=config.supportedLanguage.value,
                context=config.context or [],
                global_regex_flags=flags,
            )
        except (ValueError, RecursionError, regex.error) as exc:
            logger.error("Skipping recognizer %s: %s", recognizer_config.name.root, exc)
            return None
        return recognizer

    @staticmethod
    def _create_exact_terms_recognizer(
        config: ExactTermsRecognizer, recognizer_config: Recognizer, tag_fqn: str
    ) -> PresidioPatternRecognizer:
        """Create an exact terms recognizer using patterns."""
        patterns: list[PresidioPattern] = []
        for value in config.exactTerms:
            escaped_value = re.escape(value)

            patterns.append(
                PresidioPattern(
                    name=f"exact_term_{value}",
                    regex=escaped_value,
                    score=0.9,
                )
            )

        return PresidioPatternRecognizer(
            supported_entity=tag_fqn,
            patterns=patterns,
            name=recognizer_config.name.root,
            supported_language=config.supportedLanguage.value,
            global_regex_flags=PresidioRecognizerFactory._get_regex_flags(config.regexFlags),
        )

    @staticmethod
    def _create_context_recognizer(
        config: ContextRecognizer, recognizer_config: Recognizer, tag_fqn: str
    ) -> PresidioPatternRecognizer:
        """Create a context-aware recognizer."""
        context_patterns: list[PresidioPattern] = []

        for context_word in config.contextWords:
            word = re.escape(context_word)
            pattern = f"(?i)(?:{word})\\s+\\w+|\\w+\\s+(?:{word})"
            context_patterns.append(
                PresidioPattern(
                    name=f"context_{context_word}",
                    regex=pattern,
                    score=(config.minScore + config.maxScore) / 2
                    if config.minScore is not None and config.maxScore is not None
                    else 0.6,
                )
            )

        return PresidioPatternRecognizer(
            supported_entity=tag_fqn,
            patterns=context_patterns,
            name=recognizer_config.name.root,
            supported_language=config.supportedLanguage.value,
        )

    @staticmethod
    def _create_custom_recognizer(
        config: CustomRecognizer,  # pyright: ignore[reportUnusedParameter]
        recognizer_config: Recognizer,
    ) -> EntityRecognizer | None:
        """
        Create a custom recognizer with user-defined logic.

        For security reasons, we don't execute arbitrary Python code.
        Instead, we could support a limited set of custom behaviors
        or require custom recognizers to be implemented as plugins.
        """
        logger.warning(
            f"Custom recognizer {recognizer_config.name} requires implementation. "
            + "Consider using pattern, exact_terms, or context recognizers instead."
        )
        return None

    @staticmethod
    def _create_predefined_recognizer(
        config: PredefinedRecognizer,
        recognizer: Recognizer,
    ) -> EntityRecognizer | None:
        """Create a custom recognizer with user-defined logic."""
        try:
            if (
                config.name.value == "PersonalDateRecognizer"
                and config.supportedEntities
                and [entity.value for entity in config.supportedEntities] != ["DATE_TIME"]
            ):
                logger.warning(
                    "Skipping recognizer %s: PersonalDateRecognizer supports only DATE_TIME", recognizer.name.root
                )
                return None
            predefined_class = (
                PersonalDateRecognizer
                if config.name.value == "PersonalDateRecognizer"
                else getattr(predefined_recognizers, config.name.value)
            )
        except AttributeError:
            logger.error(f"Recognizer {config.name} not found")
            return None

        args = {}
        if supported_language := config.supportedLanguage:
            args["supported_language"] = supported_language.value
        if context := config.context:
            args["context"] = context
        if supported_entities := config.supportedEntities:
            args["supported_entities"] = [entity.value for entity in supported_entities]

        factory_or_class: Any = recognizer_factories.get(  # pyright: ignore[reportUnknownVariableType, reportUnknownMemberType]
            predefined_class, predefined_class
        )
        factory = cast(Callable[..., EntityRecognizer], factory_or_class)  # noqa: TC006

        predefined_recognizer = factory(**args)
        # Factories may return a subclass (e.g. ValidatedDateRecognizer); keep the configured
        # name so results can be attributed back to the recognizer config.
        predefined_recognizer.name = config.name.value
        return predefined_recognizer

    @staticmethod
    def create_recognizers_for_tag(tag: Tag) -> list[EntityRecognizer]:
        """
        Create all enabled recognizers for a given tag.

        Args:
            tag: The tag containing recognizer configurations

        Returns:
            List of Presidio EntityRecognizer instances
        """
        recognizers: list[EntityRecognizer] = []

        if not tag.autoClassificationEnabled or not tag.recognizers:
            return recognizers

        tag_fqn = tag.fullyQualifiedName

        if tag_fqn is None:
            logger.warning("Tag has no fullyQualifiedName, skipping tag recognizers")
            return recognizers

        for recognizer_config in tag.recognizers:
            recognizer = PresidioRecognizerFactory.create_recognizer(recognizer_config, tag_fqn)
            if recognizer:
                recognizers.append(recognizer)
                logger.info(f"Created recognizer {recognizer_config.name} for tag {tag.name}")

        return recognizers


class RecognizerRegistry:
    """Registry for managing custom recognizers from OpenMetadata."""

    def __init__(self):
        self.recognizers: dict[str, list[EntityRecognizer]] = {}
        self.tag_priority: dict[str, int] = {}
        self.tag_confidence_threshold: dict[str, float] = {}

    def register_tag_recognizers(self, tag: Tag) -> None:
        """
        Register all recognizers for a tag.

        Args:
            tag: The tag with recognizer configurations
        """
        if not tag.autoClassificationEnabled:
            return

        tag_fqn = tag.fullyQualifiedName

        if tag_fqn is None:
            logger.warning("Tag has no fullyQualifiedName, skipping tag registration")
            return

        self.recognizers[tag_fqn] = PresidioRecognizerFactory.create_recognizers_for_tag(tag)
        self.tag_priority[tag_fqn] = tag.autoClassificationPriority or 50

        # Calculate minimum confidence from all recognizers
        min_confidence = 1.0
        for recognizer_config in tag.recognizers or []:
            if recognizer_config.confidenceThreshold:
                min_confidence = min(min_confidence, recognizer_config.confidenceThreshold)
        self.tag_confidence_threshold[tag_fqn] = min_confidence

    def get_recognizers_for_tag(self, tag_fqn: str) -> list[EntityRecognizer]:
        """Get all recognizers registered for a tag."""
        return self.recognizers.get(tag_fqn, [])

    def get_all_recognizers(self) -> list[EntityRecognizer]:
        """Get all registered recognizers across all tags."""
        all_recognizers: list[EntityRecognizer] = []
        for recognizers in self.recognizers.values():
            all_recognizers.extend(recognizers)
        return all_recognizers

    def get_tag_priority(self, tag_fqn: str) -> int:
        """Get the priority for a tag (used in conflict resolution)."""
        return self.tag_priority.get(tag_fqn, 50)

    def get_tag_confidence_threshold(self, tag_fqn: str) -> float:
        """Get the minimum confidence threshold for a tag."""
        return self.tag_confidence_threshold.get(tag_fqn, 0.6)
