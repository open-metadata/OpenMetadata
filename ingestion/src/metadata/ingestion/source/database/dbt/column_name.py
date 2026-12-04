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
Normalization of the column a dbt test points at.
Kept free of heavy imports so it can be tested on its own.
"""

import re

# Subset of characters that are forbidden in entityLink column-name segments by
# the Pydantic pattern
#   (?u)^<#E::\w+::(?:[^:<>|]|:[^:<>|])+(?:::(?:[^:<>|]|:[^:<>|])+)*>$.
# The full pattern also treats unescaped ':' as reserved, but we intentionally
# do not include ':' here because it may appear in valid identifiers and is
# correctly handled (escaped) by the entity_link utilities when building the
# final entityLink string.  When test_metadata.kwargs["column_name"] contains
# any of these characters it typically means dbt is referencing a SQL expression
# (e.g. "date || '-' || order_id") rather than a real column identifier.
# Returning None in that case causes the test case to be created at table level,
# which is semantically more accurate than pointing to a column that does not
# actually exist in the table.
_ENTITY_LINK_FORBIDDEN_CHARS = frozenset("|<>")
# Function calls, tuples and string literals are never plain column names.
_SQL_EXPRESSION_CHARS = _ENTITY_LINK_FORBIDDEN_CHARS | frozenset("(),'")
# One or more backtick-quoted segments joined by dots, e.g. `address`.`city`
_BACKTICK_PATH = re.compile(r"^`[^`]+`(?:\.`[^`]+`)*$")


def _normalize_manifest_column_name(column_name: str | None) -> str | None:
    """
    dbt may hand us a backtick-quoted identifier (`limit`, for columns with
    quote: true), which OpenMetadata stores unquoted, or a SQL expression such as
    CONCAT(a, b), which is not a column and is tested at table level.
    """
    if not column_name:
        return column_name
    if _BACKTICK_PATH.match(column_name):
        return column_name[1:-1].replace("`.`", ".")
    if len(column_name) > 2 and column_name[0] == column_name[-1] == '"' and '"' not in column_name[1:-1]:
        return column_name
    if any(c in column_name for c in _SQL_EXPRESSION_CHARS):
        return None
    return column_name


def get_manifest_column_name(manifest_node) -> str | None:
    column_name = getattr(manifest_node, "column_name", None)
    if not column_name:
        test_metadata = getattr(manifest_node, "test_metadata", None)
        kwargs = getattr(test_metadata, "kwargs", None) if test_metadata else None
        column_name = kwargs.get("column_name") if isinstance(kwargs, dict) else None
    return _normalize_manifest_column_name(column_name)
