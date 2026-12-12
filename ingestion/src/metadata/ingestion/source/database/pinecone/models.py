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
Pinecone API models, limited to the fields the connector reads.
"""

from typing import Any

from pydantic import BaseModel, ConfigDict, Field

ID_COLUMN = "id"
DEFAULT_NAMESPACE = "__default__"
VECTOR_COLUMN = "values"
DENSE_VECTOR_DISPLAY = "vector<float>"
SPARSE_VECTOR_DISPLAY = "sparse_vector<float>"


class ServerlessSpec(BaseModel):
    model_config = ConfigDict(extra="ignore")

    cloud: str | None = None
    region: str | None = None


class PodSpec(BaseModel):
    model_config = ConfigDict(extra="ignore")

    environment: str | None = None
    pod_type: str | None = None


class IndexSpec(BaseModel):
    model_config = ConfigDict(extra="ignore")

    serverless: ServerlessSpec | None = None
    pod: PodSpec | None = None


class IntegratedEmbedding(BaseModel):
    model_config = ConfigDict(extra="ignore")

    model: str | None = None


class IndexDescription(BaseModel):
    """An index as the control plane describes it."""

    model_config = ConfigDict(extra="ignore")

    name: str
    host: str
    # Set once the project has a private endpoint in the index's region.
    private_host: str | None = None
    dimension: int | None = None
    metric: str | None = None
    vector_type: str = "dense"
    deletion_protection: str | None = None
    spec: IndexSpec = Field(default_factory=IndexSpec)
    embed: IntegratedEmbedding | None = None

    @property
    def is_serverless(self) -> bool:
        return self.spec.serverless is not None

    @property
    def is_dense(self) -> bool:
        return self.vector_type == "dense"


class NamespaceStats(BaseModel):
    name: str
    record_count: int
    # Only the namespaces endpoint of serverless indexes reports it.
    size_bytes: int | None = None


class PineconeRecord(BaseModel):
    """A record without its vector values, which the connector never keeps."""

    id: str
    metadata: dict[str, Any] = Field(default_factory=dict)

    def as_row(self) -> dict[str, Any]:
        """The record as one row: its metadata fields plus the ID, which wins over a metadata field of that name."""
        return {**self.metadata, ID_COLUMN: self.id}


class RecordRead(BaseModel):
    """Records read from a namespace, and whether the read reached the end of the namespace."""

    records: list[PineconeRecord] = Field(default_factory=list)
    complete: bool = False
