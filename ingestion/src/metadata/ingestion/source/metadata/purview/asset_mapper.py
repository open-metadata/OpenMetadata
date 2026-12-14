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
"""Correlation of Purview identifiers with existing OpenMetadata assets."""

import re
from collections.abc import Iterator
from dataclasses import dataclass
from string import Formatter
from typing import Any, cast
from urllib.parse import quote

from metadata.generated.schema.entity.data.apiEndpoint import APIEndpoint
from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.mlmodel import MlModel
from metadata.generated.schema.entity.data.pipeline import Pipeline
from metadata.generated.schema.entity.data.searchIndex import SearchIndex
from metadata.generated.schema.entity.data.storedProcedure import StoredProcedure
from metadata.generated.schema.entity.data.table import Column, Table
from metadata.generated.schema.entity.data.topic import Topic
from metadata.ingestion.ometa.client import APIError
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.metadata.purview.known_sources import (
    KNOWN_SOURCES,
    KnownSource,
    normalize_server,
    service_database,
    service_servers,
    target_fqn,
)

ENTITY_TYPES = {
    "APIEndpoint": APIEndpoint,
    "Chart": Chart,
    "Container": Container,
    "Dashboard": Dashboard,
    "DashboardDataModel": DashboardDataModel,
    "Database": Database,
    "DatabaseSchema": DatabaseSchema,
    "MlModel": MlModel,
    "Pipeline": Pipeline,
    "SearchIndex": SearchIndex,
    "StoredProcedure": StoredProcedure,
    "Table": Table,
    "Topic": Topic,
}
CURATED_ENTITY_FIELDS = ["description", "owners", "tags", "extension", "entityStatus"]
SERVICE_PAGE_SIZE = 100


class AssetMappingError(ValueError):
    """A Purview asset cannot be correlated unambiguously."""


@dataclass(frozen=True)
class AssetMatch:
    entity_type: type[Any]
    fqn: str
    column_name: str | None
    entity: Any = None


@dataclass(frozen=True)
class CandidateService:
    name: str
    service_type: str | None
    servers: frozenset[str] | None
    database: str


class AssetMatcher:
    """Finds the existing OpenMetadata asset a Purview asset describes.

    An advanced asset mapping for a Purview type decides alone for that type. Otherwise a known
    type is read from its qualified name and matched to the one target service of a fitting type
    whose connection names the same source; with no target services listed, every service is a
    candidate.
    """

    def __init__(self, metadata: OpenMetadata, mappings: list[Any], target_services: list[Any] | None = None) -> None:
        self.metadata = metadata
        self.target_services = {target.service: target.purviewServer for target in target_services or []}
        self._candidates: dict[str, list[CandidateService]] = {}
        # The Purview server each service that fits any server was first matched for
        self._claimed_servers: dict[str, str] = {}
        self.rules = []
        for mapping in mappings:
            try:
                pattern = re.compile(mapping.qualifiedNamePattern)
            except re.error as exc:
                raise ValueError(f"Invalid Purview qualifiedNamePattern for {mapping.purviewType}: {exc}") from exc
            if mapping.columnNameGroup and mapping.targetEntity.value != "Table":
                raise ValueError("columnNameGroup is supported only for Table mappings")
            if mapping.columnNameGroup and mapping.columnNameGroup not in pattern.groupindex:
                raise ValueError(f"Column group {mapping.columnNameGroup} is not present in qualifiedNamePattern")
            values = dict.fromkeys([*pattern.groupindex, "service", "qualifiedName", "purviewId"])
            self._validate_template(mapping.targetFqnTemplate, values)
            self.rules.append((mapping, pattern))
        self.advanced_types = {mapping.purviewType.casefold() for mapping, _ in self.rules}

    def match(self, purview_type: str, qualified_name: str | None, purview_id: str) -> AssetMatch:
        if purview_type.casefold() in self.advanced_types:
            return self._match_advanced(purview_type, qualified_name, purview_id)
        known = KNOWN_SOURCES.get(purview_type.casefold())
        if known is None:
            raise AssetMappingError(
                f"Purview type {purview_type} is not matched on its own; add an advanced asset mapping"
            )
        return self._match_known(known, purview_type, qualified_name)

    def _match_known(self, known: KnownSource, purview_type: str, qualified_name: str | None) -> AssetMatch:
        parts = known.pattern.fullmatch(qualified_name or "")
        if parts is None:
            raise AssetMappingError(
                f"Purview {purview_type} name {qualified_name} is not in the expected form; add an advanced asset mapping"
            )
        names = parts.groupdict()
        service = self._service_for(known, names.get("server"))
        return AssetMatch(
            entity_type=known.entity,
            fqn=target_fqn(known, service.name, names, service.database),
            column_name=names.get("column"),
        )

    def _service_for(self, known: KnownSource, server: str | None) -> CandidateService:
        fitting = [service for service in self._services(known) if service.service_type in known.service_types]
        source = ""
        if server is not None:
            server = normalize_server(server)
            source = f" for {server}"
            exact = [service for service in fitting if service.servers is not None and server in service.servers]
            fitting = exact or [service for service in fitting if service.servers is None]
        names = sorted(service.name for service in fitting)
        kind = "/".join(sorted(known.service_types))
        if not names:
            scope = "listed in Target Services" if self.target_services else "found"
            raise AssetMappingError(
                f"No {kind} service{source} is {scope}; add the service holding these assets to Target Services,"
                " with its Purview Server when its connection names the source differently"
            )
        if len(names) > 1:
            raise AssetMappingError(
                f"{kind} services {', '.join(names)} all fit{source}; list only the one holding these assets in Target Services"
            )
        if server is not None and fitting[0].servers is None:
            self._claim(fitting[0].name, server, kind)
        return fitting[0]

    def _claim(self, service: str, server: str, kind: str) -> None:
        """Let one Purview server fall back to a service that fits any; a second one is not guessed.

        Two Databricks metastores hold the same catalog.schema.table names, so only the first one seen
        matches the service; the other's assets are refused until the service is pinned.
        """
        claimed = self._claimed_servers.setdefault(service, server)
        if claimed != server:
            raise AssetMappingError(
                f"{kind} service {service} already holds the assets of {claimed}, so those of {server} are not"
                f" guessed; give {service} its Purview Server in Target Services, with a service for {server}"
            )

    def _services(self, known: KnownSource) -> list[CandidateService]:
        """The candidate services of the kind a known type lives in, read once per run."""
        category = known.service_category
        if category not in self._candidates:
            raw = self._listed_services(category) if self.target_services else self._all_services(category)
            self._candidates[category] = [
                CandidateService(
                    name=service["name"],
                    service_type=service.get("serviceType"),
                    servers=self._servers(service),
                    database=service_database((service.get("connection") or {}).get("config") or {}),
                )
                for service in raw
            ]
        return self._candidates[category]

    def _servers(self, service: dict[str, Any]) -> frozenset[str] | None:
        override = self.target_services.get(service["name"])
        if override:
            return frozenset({normalize_server(override)})
        config = (service.get("connection") or {}).get("config") or {}
        return service_servers(service.get("serviceType"), config)

    def _listed_services(self, category: str) -> list[dict[str, Any]]:
        services = []
        for name in self.target_services:
            try:
                service = self.metadata.client.get(
                    f"/services/{category}/name/{quote(name, safe='')}", data={"fields": "connection"}
                )
            except APIError as exc:
                if exc.status_code != 404:
                    raise
                service = None
            if service:
                services.append(service)
        return services

    def _all_services(self, category: str) -> list[dict[str, Any]]:
        services = []
        after = None
        while True:
            params = {"fields": "connection", "limit": SERVICE_PAGE_SIZE, **({"after": after} if after else {})}
            page = cast("dict[str, Any]", self.metadata.client.get(f"/services/{category}", data=params) or {})
            services.extend(page.get("data", []))
            after = (page.get("paging") or {}).get("after")
            if not after:
                return services

    def _match_advanced(self, purview_type: str, qualified_name: str | None, purview_id: str) -> AssetMatch:
        matches = self._matching_rules(purview_type, qualified_name, purview_id)
        if not matches:
            raise AssetMappingError(f"No asset mapping matched Purview type {purview_type} and id {purview_id}")
        if len(matches) > 1:
            raise AssetMappingError(f"Multiple asset mappings matched Purview asset {purview_id}")
        return matches[0]

    def lookup(self, match: AssetMatch) -> AssetMatch:
        fields = [*CURATED_ENTITY_FIELDS, "columns"] if match.column_name else CURATED_ENTITY_FIELDS
        entity = self.metadata.get_by_name(entity=match.entity_type, fqn=match.fqn, fields=fields)
        if entity is None:
            raise AssetMappingError(f"Existing OpenMetadata asset was not found: {match.fqn}")
        if match.column_name and find_column(entity.columns, match.column_name) is None:
            raise AssetMappingError(f"Existing column {match.column_name} was not found on {match.fqn}")
        return AssetMatch(
            entity_type=match.entity_type,
            fqn=match.fqn,
            column_name=match.column_name,
            entity=entity,
        )

    def _matching_rules(self, purview_type: str, qualified_name: str | None, purview_id: str) -> list[AssetMatch]:
        if not qualified_name:
            return []
        matches = []
        for mapping, pattern in self.rules:
            if mapping.purviewType.casefold() != purview_type.casefold():
                continue
            regex_match = pattern.fullmatch(qualified_name)
            if regex_match is None:
                continue
            values = {
                **regex_match.groupdict(),
                "service": mapping.serviceName,
                "qualifiedName": qualified_name,
                "purviewId": purview_id,
            }
            self._validate_template(mapping.targetFqnTemplate, values)
            matches.append(
                AssetMatch(
                    entity_type=ENTITY_TYPES[mapping.targetEntity.value],
                    fqn=mapping.targetFqnTemplate.format_map(values),
                    column_name=regex_match.groupdict().get(mapping.columnNameGroup)
                    if mapping.columnNameGroup
                    else None,
                )
            )
        return matches

    @staticmethod
    def _validate_template(template: str, values: dict[str, Any]) -> None:
        fields = {field for _, field, _, _ in Formatter().parse(template) if field}
        unknown = fields - values.keys()
        if unknown:
            raise AssetMappingError(f"Unknown target FQN template fields: {sorted(unknown)}")


def find_column(columns: list[Column], name: str) -> Column | None:
    matches = list(_matching_columns(columns, name.casefold()))
    if len(matches) > 1:
        raise AssetMappingError(f"Column name {name} is ambiguous; use the column's fully qualified name")
    return matches[0] if matches else None


def _matching_columns(columns: list[Column], name: str) -> Iterator[Column]:
    for column in columns:
        fully_qualified_name = column.fullyQualifiedName.root if column.fullyQualifiedName else None
        if column.name.root.casefold() == name or (fully_qualified_name and fully_qualified_name.casefold() == name):
            yield column
        if column.children:
            yield from _matching_columns(column.children, name)
