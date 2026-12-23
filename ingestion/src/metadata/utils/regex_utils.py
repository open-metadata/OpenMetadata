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

"""Bounded regex matching for pandas data quality tests."""

from typing import TYPE_CHECKING

import re2

if TYPE_CHECKING:
    from pandas import Series

# ADR:2026-12-23-pandas-data-quality-uses-bounded-regex
MAX_REGEX_PATTERN_LENGTH = 4096


class RegexPatternError(ValueError):
    """The expression cannot be safely evaluated by the pandas regex engine."""


def regex_match_mask(values: "Series", expression: str) -> "Series":
    """Search stringified values using RE2's bounded-memory, linear-time engine."""
    if len(expression) > MAX_REGEX_PATTERN_LENGTH:
        raise RegexPatternError(f"Regex pattern exceeds {MAX_REGEX_PATTERN_LENGTH} characters")
    options = re2.Options()
    options.log_errors = False
    options.never_capture = True
    try:
        pattern = re2.compile(expression, options=options)
    except re2.error as exc:
        raise RegexPatternError(f"Invalid or unsupported RE2 regex pattern: {exc}") from exc
    mask = values.notna()
    mask.loc[mask] = (
        values.loc[mask].astype(str).map(lambda value: pattern.search(value) is not None).to_numpy(dtype=bool)
    )
    return mask
