#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Single dashboard-family entity reads, including soft-deleted ones."""

from __future__ import annotations

from typing import TYPE_CHECKING, Any

from ...runtime.expect import Query

if TYPE_CHECKING:
    from metadata.ingestion.ometa.ometa_api import OpenMetadata


def entity_query(om: OpenMetadata, entity: type, fqn: str) -> Query[Any]:
    """The entity by FQN whether or not it is soft-deleted; `None` when it does not exist."""
    if not fqn:
        raise ValueError("fqn must not be empty")
    return Query(
        f"{entity.__name__} {fqn}",
        lambda: om.get_by_name(entity=entity, fqn=fqn, fields=["owners"], include="all"),
    )


def is_deleted(*, deleted: bool):
    def check(entity) -> None:
        assert entity is not None, "entity missing"
        assert entity.deleted is deleted, f"expected deleted={deleted}, got {entity.deleted}"

    return check
