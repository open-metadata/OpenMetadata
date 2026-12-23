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

import json
import re
import signal
import subprocess
import sys
from contextlib import contextmanager
from contextvars import ContextVar
from time import monotonic
from typing import TYPE_CHECKING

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

    def search(self, expression: str, values: list[str | None]) -> list[bool]:
        self.check()
        start = monotonic()
        try:
            completed = subprocess.run(
                [sys.executable, "-I", "-S", __file__],
                input=json.dumps([expression, values, REGEX_TIMEOUT_SECONDS]),
                capture_output=True,
                text=True,
                timeout=self.remaining,
                check=True,
            )
        except subprocess.TimeoutExpired as exc:
            self.remaining = 0
            raise TimeoutError("regex search budget timed out") from exc
        self.remaining -= monotonic() - start
        response = json.loads(completed.stdout)
        if response.get("timeout"):
            self.remaining = 0
            raise TimeoutError("regex search timed out")
        self.check()
        if "error" in response:
            raise re.error(response["error"])
        return response["matches"]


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
    import pandas as pd

    budget = budget or get_regex_budget()
    strings = [value if isinstance(value, str) else None for value in values.astype(str)]
    return pd.Series(budget.search(expression, strings), index=values.index, name=values.name, dtype=bool)


def _raise_timeout(_signum, _frame):
    raise TimeoutError("regex search timed out")


def _search_worker() -> None:
    # The parent can terminate this process even when Python's re engine holds the GIL.
    expression, values, timeout = json.load(sys.stdin)
    has_timer = hasattr(signal, "setitimer")
    if has_timer:
        signal.signal(signal.SIGALRM, _raise_timeout)
    response: dict[str, list[bool] | bool | str]
    try:
        pattern = re.compile(expression)
        matches = []
        for value in values:
            start = monotonic()
            if has_timer:
                signal.setitimer(signal.ITIMER_REAL, timeout)
            try:
                matches.append(isinstance(value, str) and pattern.search(value) is not None)
            finally:
                if has_timer:
                    signal.setitimer(signal.ITIMER_REAL, 0)
            if monotonic() - start >= timeout:
                raise TimeoutError("regex search timed out")
        response = {"matches": matches}
    except TimeoutError:
        response = {"timeout": True}
    except re.error as exc:
        response = {"error": str(exc)}
    json.dump(response, sys.stdout)


if __name__ == "__main__":
    _search_worker()
