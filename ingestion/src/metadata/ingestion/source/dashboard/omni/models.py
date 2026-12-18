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
Omni API models.

Two layers of models:
- Raw API payload models (``OmniModel``, ``OmniDocument``, ``OmniDashboardDocument``)
  that mirror the JSON returned by the Omni REST API.
- Normalized domain models (``OmniTopic``, ``OmniField``) that the source builds
  from the model YAML so that ``metadata.py`` never has to deal with the raw,
  loosely-typed YAML structure.
"""

from pydantic import BaseModel, Field, field_validator

# ---------------------------------------------------------------------------
# Pagination
# ---------------------------------------------------------------------------


class PageInfo(BaseModel):
    """Cursor pagination metadata returned by Omni list endpoints."""

    hasNextPage: bool | None = False  # noqa: N815
    nextCursor: str | None = None  # noqa: N815
    pageSize: int | None = None  # noqa: N815
    totalRecords: int | None = None  # noqa: N815


# ---------------------------------------------------------------------------
# Models
# ---------------------------------------------------------------------------


class OmniModel(BaseModel):
    """An Omni model: the semantic layer built on a single connection."""

    id: str
    name: str | None = None
    modelKind: str | None = None  # noqa: N815
    connectionId: str | None = None  # noqa: N815
    baseModelId: str | None = None  # noqa: N815


class ModelsResponse(BaseModel):
    records: list[OmniModel] | None = Field(default_factory=list)
    pageInfo: PageInfo | None = None  # noqa: N815


# ---------------------------------------------------------------------------
# Normalized topic / field domain models (built from model YAML)
# ---------------------------------------------------------------------------


class OmniField(BaseModel):
    """A dimension or measure exposed by a topic."""

    name: str
    label: str | None = None
    data_type: str | None = None
    field_type: str | None = None  # "dimension" | "measure"
    description: str | None = None


class OmniTopic(BaseModel):
    """
    A curated, queryable dataset within a model (analogous to a Looker explore).

    ``base_database``/``base_schema``/``base_table`` name the warehouse table, or
    the semantic view, that the data model reads, for warehouse table lineage.
    """

    model_id: str
    model_name: str | None = None
    name: str
    # Other names this data model answers to: the inline views its view file replaced.
    aliases: list[str] = Field(default_factory=list)
    label: str | None = None
    description: str | None = None
    base_view: str | None = None
    base_database: str | None = None
    base_schema: str | None = None
    base_table: str | None = None
    fields: list[OmniField] = Field(default_factory=list)


# ---------------------------------------------------------------------------
# Users (SCIM)
# ---------------------------------------------------------------------------


class ScimEmail(BaseModel):
    """One entry of a SCIM user's ``emails`` array."""

    value: str | None = None
    primary: bool | None = False


class OmniUser(BaseModel):
    """A SCIM user resource. ``id`` is the SCIM id, not a document owner id."""

    id: str | None = None
    displayName: str | None = None  # noqa: N815
    userName: str | None = None  # noqa: N815
    emails: list[ScimEmail] = Field(default_factory=list)

    @property
    def primary_email(self) -> str | None:
        """Preferred email: the primary entry, else the first, else the username."""
        for email in self.emails:
            if email.primary and email.value:
                return email.value
        for email in self.emails:
            if email.value:
                return email.value
        return self.userName


class UsersResponse(BaseModel):
    """SCIM ListResponse envelope returned by ``/scim/v2/Users``."""

    Resources: list[OmniUser] | None = Field(default_factory=list)
    totalResults: int | None = None  # noqa: N815
    itemsPerPage: int | None = None  # noqa: N815
    startIndex: int | None = None  # noqa: N815


# ---------------------------------------------------------------------------
# Documents (workbooks / dashboards)
# ---------------------------------------------------------------------------


class OmniOwner(BaseModel):
    """A document owner as the documents API reports it: an id and a display name.

    The id is not the owner's SCIM user id, so ``name`` is the only key shared
    with the user directory.
    """

    id: str | None = None
    name: str | None = None


class OmniFolder(BaseModel):
    id: str | None = None
    name: str | None = None
    path: str | None = None


class OmniLabel(BaseModel):
    """A document label. The documents API reports a label as an object or as a bare name."""

    name: str | None = None
    verified: bool | None = None


class OmniDocument(BaseModel):
    """An Omni document. Documents with ``hasDashboard`` carry a dashboard."""

    identifier: str
    name: str | None = None
    description: str | None = None
    type: str | None = None
    owner: OmniOwner | None = None
    folder: OmniFolder | None = None
    connectionId: str | None = None  # noqa: N815
    scope: str | None = None
    hasDashboard: bool | None = False  # noqa: N815
    hasApp: bool | None = False  # noqa: N815
    url: str | None = None
    deleted: bool | None = False
    labels: list[OmniLabel] | None = Field(default_factory=list)
    updatedAt: str | None = None  # noqa: N815

    @field_validator("labels", mode="before")
    @classmethod
    def _labels_from_names(cls, labels: object) -> object:
        if not isinstance(labels, list):
            return labels
        return [{"name": label} if isinstance(label, str) else label for label in labels]

    @property
    def label_names(self) -> list[str]:
        return [label.name for label in self.labels or [] if label.name]


class DocumentsResponse(BaseModel):
    records: list[OmniDocument] | None = Field(default_factory=list)
    pageInfo: PageInfo | None = None  # noqa: N815


# ---------------------------------------------------------------------------
# Dashboard document (tiles / charts)
# ---------------------------------------------------------------------------


class OmniQuery(BaseModel):
    """The query backing a dashboard tile."""

    table: str | None = None  # base view / topic the tile queries
    fields: list[str] | None = Field(default_factory=list)
    limit: int | None = None


class QueryPresentation(BaseModel):
    """A dashboard tile."""

    name: str | None = None
    chartType: str | None = None  # noqa: N815
    # The semantic model the tile's query runs against. Omni reports it per query
    # in the document-queries response; carrying it through lets a view name shared
    # by a SHARED model and its SHARED_EXTENSION resolve to the tile's own model
    # instead of being flagged ambiguous and dropping lineage.
    modelId: str | None = None  # noqa: N815
    query: OmniQuery | None = None


class OmniDashboardDocument(BaseModel):
    """The expanded dashboard view of a document (tiles + the model it uses)."""

    identifier: str | None = None
    name: str | None = None
    description: str | None = None
    modelId: str | None = None  # noqa: N815
    url: str | None = None
    queryPresentations: list[QueryPresentation] = Field(default_factory=list)  # noqa: N815
