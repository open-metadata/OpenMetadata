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
Pinecone helpers shared by the source, the sampler and the profiler.
"""

from __future__ import annotations

from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.table import DataType
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.pinecone.models import (
    DENSE_VECTOR_DISPLAY,
    SPARSE_VECTOR_DISPLAY,
    VECTOR_COLUMN,
)
from metadata.utils import fqn

if TYPE_CHECKING:
    from metadata.generated.schema.entity.data.table import Column, Table


def index_and_namespace(table: Table) -> tuple[str, str]:
    """A table is a namespace and its schema the index: ``service.project.index.namespace``.

    Namespace names may hold dots, which the fully qualified name quotes.
    """
    *_, index_name, namespace = (fqn.unquote_name(part) for part in fqn.split(model_str(table.fullyQualifiedName)))
    return index_name, namespace


def is_vector_column(column: Column) -> bool:
    """The vector column the source builds, not a metadata field that happens to be named like it."""
    return (
        column.name.root == VECTOR_COLUMN
        and column.dataType == DataType.ARRAY
        and (column.dataTypeDisplay or "").startswith((DENSE_VECTOR_DISPLAY, SPARSE_VECTOR_DISPLAY))
    )
