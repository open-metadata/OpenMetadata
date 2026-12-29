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

from typing import TypeVar

T = TypeVar("T")
UNNAMED_FIELD_PREFIX = "field"


def resolve_field_names(fields: list[tuple[str | None, T]]) -> list[tuple[str, T]]:
    """
    Give every field of one ROW a unique name.

    Unnamed fields are named positionally to match Trino's 1-based field access, so
    `s[1]` reads as `field1`. Because a ROW may mix unnamed fields with one named
    literally `fieldN` -- `row(bigint, "field1" varchar)` is valid Trino -- a
    positional name is suffixed until it is unique. This keeps profiler keys aligned with
    the child columns created during ingestion.
    """
    taken = {name for name, _ in fields if name is not None}
    resolved = []
    for position, (name, value) in enumerate(fields, start=1):
        if name is None:
            name = f"{UNNAMED_FIELD_PREFIX}{position}"  # noqa: PLW2901
            suffix = 1
            while name in taken:
                name = f"{UNNAMED_FIELD_PREFIX}{position}_{suffix}"  # noqa: PLW2901
                suffix += 1
            taken.add(name)
        resolved.append((name, value))
    return resolved
