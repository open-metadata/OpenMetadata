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

"""Bound the cost of user-supplied regex searches on pandas columns."""

from contextlib import contextmanager
from contextvars import ContextVar
from time import monotonic
from typing import TYPE_CHECKING

import regex

if TYPE_CHECKING:
    import pandas as pd

REGEX_TIMEOUT_SECONDS = 0.1
REGEX_BUDGET_SECONDS = 10.0


class RegexBudget:
    """Track cumulative search time across chunks and dimension scans."""

    def __init__(self):
        self.remaining = REGEX_BUDGET_SECONDS

    @property
    def exhausted(self) -> bool:
        return self.remaining <= 0

    def check(self) -> None:
        if self.exhausted:
            raise TimeoutError("regex search budget timed out")

    def search(self, pattern: regex.Pattern, value: str) -> bool:
        self.check()
        start = monotonic()
        try:
            matched = pattern.search(value, timeout=min(REGEX_TIMEOUT_SECONDS, self.remaining)) is not None
        except TimeoutError:
            self.remaining = 0
            raise
        self.remaining -= monotonic() - start
        self.check()
        return matched


_active_budget: ContextVar[RegexBudget | None] = ContextVar("pandas_regex_budget", default=None)


def get_regex_budget() -> RegexBudget:
    """Reuse the validation budget or start one for a standalone computation."""
    return _active_budget.get() or RegexBudget()


@contextmanager
def regex_budget_scope():
    budget = RegexBudget()
    token = _active_budget.set(budget)
    try:
        yield budget
    finally:
        _active_budget.reset(token)


def regex_contains(values: "pd.Series", expression: str, budget: RegexBudget | None = None) -> "pd.Series":
    """Return a boolean match mask, raising TimeoutError if a search exceeds its budget."""
    budget = budget or get_regex_budget()
    budget.check()
    start = monotonic()
    pattern = regex.compile(expression, flags=regex.VERSION0)
    budget.remaining -= monotonic() - start
    budget.check()
    return values.astype(str).map(lambda value: isinstance(value, str) and budget.search(pattern, value)).astype(bool)
