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

from typing import TYPE_CHECKING

import regex

if TYPE_CHECKING:
    import pandas as pd

REGEX_TIMEOUT_SECONDS = 0.1


def regex_contains(values: "pd.Series", expression: str) -> "pd.Series":
    """Return a boolean match mask, raising TimeoutError if a search exceeds its budget."""
    pattern = regex.compile(expression, flags=regex.VERSION0)
    return (
        values.astype(str)
        .map(lambda value: isinstance(value, str) and pattern.search(value, timeout=REGEX_TIMEOUT_SECONDS) is not None)
        .astype(bool)
    )
