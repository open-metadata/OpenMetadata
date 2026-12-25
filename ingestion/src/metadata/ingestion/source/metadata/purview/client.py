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
"""Read-only Microsoft Purview Data Map and Unified Catalog clients."""

import json
import time
from collections.abc import Callable, Collection, Iterator
from contextlib import contextmanager
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from typing import Any
from urllib.parse import quote, urlsplit

import requests
from pydantic import ValidationError

from metadata.generated.schema.entity.services.connections.database.microsoftFabric.certificateAuthentication import (
    CertificateAuthentication,
)
from metadata.generated.schema.entity.services.connections.metadata.purviewConnection import PurviewConnection
from metadata.ingestion.source.metadata.purview.auth import PurviewAuthenticator, load_certificate_credential
from metadata.ingestion.source.metadata.purview.known_sources import KNOWN_SOURCES
from metadata.ingestion.source.metadata.purview.models import (
    ClassicCategory,
    ClassicEntity,
    ClassicGlossary,
    ClassicTerm,
    CriticalDataElement,
    DataColumn,
    PurviewModel,
    QualityRule,
    Relationship,
    UnifiedAsset,
    UnifiedDataProduct,
    UnifiedDomain,
    UnifiedTerm,
)
from metadata.utils.logger import ingestion_logger

PURVIEW_SCOPE = ["https://purview.azure.net/.default"]
DATA_MAP_API_VERSION = "2023-09-01"
UNIFIED_API_VERSION = "2026-03-20-preview"
DATA_ACCESS_API_VERSION = "2023-10-01-preview"
DATA_QUALITY_API_VERSION = "2026-01-12-preview"
LINEAGE_PAGE_SIZE = 100
# Bounds the paging loop against a service that never returns a short page.
MAX_LINEAGE_WIDTH = 100_000
CATALOG_PATH = "/datagovernance/catalog/"
DATA_ACCESS_PATH = "/datagovernance/dataaccess/"
DATA_QUALITY_PATH = "/datagovernance/quality/"
# A plane the migration identity cannot reach answers with one of these; the source skips that plane.
UNAVAILABLE_STATUS_CODES = {401, 403, 404}
RETRYABLE_STATUS_CODES = {429, 500, 502, 503, 504}
MAX_RETRY_AFTER_SECONDS = 300

logger = ingestion_logger()


class PurviewApiError(Exception):
    """A Purview request failed after its bounded retries."""

    def __init__(self, message: str, status_code: int | None = None) -> None:
        super().__init__(message)
        self.status_code = status_code

    @property
    def unavailable(self) -> bool:
        """True when the identity cannot reach the API at all, rather than the request failing."""
        return self.status_code in UNAVAILABLE_STATUS_CODES


def build_authenticator(connection: PurviewConnection) -> PurviewAuthenticator:
    credential: dict[str, Any]
    if isinstance(connection.authType, CertificateAuthentication):
        credential = {
            "certificate": load_certificate_credential(
                connection.authType.certificate.get_secret_value(),
                connection.authType.privateKey.get_secret_value(),
                connection.authType.privateKeyPassphrase.get_secret_value()
                if connection.authType.privateKeyPassphrase
                else None,
            )
        }
    else:
        credential = {"client_secret": connection.authType.clientSecret.get_secret_value()}
    return PurviewAuthenticator(
        tenant_id=connection.tenantId,
        client_id=connection.clientId,
        authority_uri=str(connection.authorityUri or "https://login.microsoftonline.com/"),
        max_attempts=max(1, connection.maxRetries or 1),
        retry_wait=5,
        **credential,
    )


PERMISSION_STATUS_CODES = {401, 403}
DATA_MAP_PERMISSION_HINT = (
    "Grant the app registration the Data Reader role on the root collection of the Purview Data Map."
)
UNIFIED_CATALOG_PERMISSION_HINT = (
    "Either the app registration has no Unified Catalog reader role, or this Purview account has no "
    "Unified Catalog (accounts created after Microsoft retired Purview data governance do not get one). "
    "Set enableUnifiedCatalog to false to migrate the Data Map only."
)


@contextmanager
def _permission_hint(hint: str) -> Iterator[None]:
    """Add what to fix to a permission error raised by a test connection probe."""
    try:
        yield
    except PurviewApiError as exc:
        if exc.status_code not in PERMISSION_STATUS_CODES:
            raise
        raise PurviewApiError(f"{exc}. {hint}", status_code=exc.status_code) from exc


class PurviewHttpClient:
    """Small REST client with read-request retries and continuation URL validation."""

    def __init__(
        self,
        endpoint: str,
        authenticator: PurviewAuthenticator,
        timeout_seconds: int,
        max_retries: int,
        sleeper: Callable[[float], None] = time.sleep,
    ) -> None:
        self.endpoint = endpoint.rstrip("/")
        self.authenticator = authenticator
        self.timeout_seconds = timeout_seconds
        self.max_retries = max_retries
        self.sleeper = sleeper
        self.session = requests.Session()

    def get(self, path: str, params: Any = None) -> dict[str, Any]:
        return self._request("GET", path, params=params)

    def post(self, path: str, payload: dict[str, Any], params: Any = None) -> dict[str, Any]:
        return self._request("POST", path, params=params, payload=payload)

    def close(self) -> None:
        self.session.close()

    def continuation_path(self, next_link: str, base: str = CATALOG_PATH) -> str:
        parsed = urlsplit(next_link)
        expected = urlsplit(self.endpoint)
        if parsed.scheme and (parsed.scheme, parsed.netloc) != (expected.scheme, expected.netloc):
            raise PurviewApiError("Purview returned a continuation URL on a different origin")
        if not parsed.path.startswith(base):
            raise PurviewApiError(f"Purview returned a continuation URL outside {base}")
        return f"{parsed.path}?{parsed.query}" if parsed.query else parsed.path

    def _request(
        self,
        method: str,
        path: str,
        params: Any = None,
        payload: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        url = f"{self.endpoint}/{path.lstrip('/')}"
        for attempt in range(self.max_retries + 1):
            token, _ = self.authenticator.get_token(PURVIEW_SCOPE)
            try:
                response = self.session.request(
                    method,
                    url,
                    params=params,
                    json=payload,
                    headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
                    timeout=(10, self.timeout_seconds),
                )
                if response.status_code in RETRYABLE_STATUS_CODES and attempt < self.max_retries:
                    self.sleeper(self._retry_delay(response, attempt))
                    continue
                if 400 <= response.status_code < 500 and response.status_code not in RETRYABLE_STATUS_CODES:
                    # A client error does not change on retry.
                    raise PurviewApiError(
                        f"Purview {method} {path} failed with status {response.status_code}",
                        status_code=response.status_code,
                    )
                response.raise_for_status()
                result = response.json() if response.text else {}
            except requests.RequestException as exc:
                if attempt >= self.max_retries:
                    status = exc.response.status_code if exc.response is not None else None
                    raise PurviewApiError(
                        f"Purview {method} {path} failed: {type(exc).__name__}", status_code=status
                    ) from exc
                self.sleeper(min(MAX_RETRY_AFTER_SECONDS, 2**attempt))
            else:
                if not isinstance(result, dict):
                    return {"value": result}
                return result
        raise PurviewApiError(f"Purview {method} {path} exhausted its retries")

    def _retry_delay(self, response: requests.Response, attempt: int) -> float:
        retry_after = response.headers.get("Retry-After")
        if retry_after and retry_after.isdigit():
            return min(MAX_RETRY_AFTER_SECONDS, int(retry_after))
        if retry_after:
            try:
                retry_at = parsedate_to_datetime(retry_after)
            except (TypeError, ValueError):
                return min(MAX_RETRY_AFTER_SECONDS, 2**attempt)
            if retry_at.tzinfo is None:
                retry_at = retry_at.replace(tzinfo=timezone.utc)
            return min(MAX_RETRY_AFTER_SECONDS, max(0, (retry_at - datetime.now(timezone.utc)).total_seconds()))
        return min(MAX_RETRY_AFTER_SECONDS, 2**attempt)


class PurviewClient:
    def report_invalid(self, key: str, reason: str) -> None:
        """Where a record Purview returned but the migration cannot read is reported; the source replaces it."""
        logger.warning("%s: %s", key, reason)

    def _validate(self, model: type[PurviewModel] | None, item: Any, kind: str) -> Any:
        """The record as its model, or None after reporting it, so one bad record never ends a listing."""
        if model is None:
            return item
        try:
            return model.model_validate(item)
        except ValidationError as exc:
            identifier = (item.get("id") or item.get("guid") if isinstance(item, dict) else None) or "unknown"
            problem = exc.errors()[0]
            location = ".".join(str(part) for part in problem["loc"]) or "record"
            self.report_invalid(
                f"{kind}:{identifier}",
                f"Purview returned a record that could not be read ({location}: {problem['msg']})",
            )
            return None

    def __init__(self, connection: PurviewConnection) -> None:
        if not connection.enableClassicCatalog and not connection.enableUnifiedCatalog:
            raise ValueError("At least one Purview catalog must be enabled")
        self.connection = connection
        self.authenticator = build_authenticator(connection)
        data_map_endpoint = connection.dataMapEndpoint or f"https://{connection.accountName}.purview.azure.com"
        self.data_map = PurviewHttpClient(
            endpoint=str(data_map_endpoint),
            authenticator=self.authenticator,
            timeout_seconds=connection.requestTimeoutSeconds or 60,
            max_retries=connection.maxRetries if connection.maxRetries is not None else 5,
        )
        self.catalog = PurviewHttpClient(
            endpoint=str(connection.unifiedCatalogEndpoint or "https://api.purview-service.microsoft.com"),
            authenticator=self.authenticator,
            timeout_seconds=connection.requestTimeoutSeconds or 60,
            max_retries=connection.maxRetries if connection.maxRetries is not None else 5,
        )

    def close(self) -> None:
        self.data_map.close()
        self.catalog.close()

    def test_connection(self) -> None:
        if self.connection.enableClassicCatalog:
            with _permission_hint(DATA_MAP_PERMISSION_HINT):
                self.data_map.post(
                    "/datamap/api/search/query",
                    {"keywords": "*", "limit": 1},
                    params={"api-version": DATA_MAP_API_VERSION},
                )
        if self.connection.enableUnifiedCatalog:
            with _permission_hint(UNIFIED_CATALOG_PERMISSION_HINT):
                next(self.iter_unified_domains(max_items=1), None)

    def iter_classic_entities(self) -> Iterator[ClassicEntity]:
        advanced = {mapping.purviewType for mapping in self.connection.assetMappings or []}
        entity_types = sorted(
            advanced | (KNOWN_SOURCES.keys() - {purview_type.casefold() for purview_type in advanced})
        )
        body: dict[str, Any] = {
            "keywords": "*",
            "limit": self.connection.pageSize or 100,
            "filter": {"and": [{"or": [{"entityType": entity_type} for entity_type in entity_types]}]},
        }
        while True:
            response = self.data_map.post(
                "/datamap/api/search/query", body, params={"api-version": DATA_MAP_API_VERSION}
            )
            search_results = [item for item in response.get("value", []) if item.get("id")]
            entities = list(self._get_classic_entities(search_results))
            yield from entities
            yield from self._get_mapped_columns(entities, set(entity_types))
            continuation = response.get("continuationToken")
            if not continuation:
                break
            if body.get("continuationToken") == continuation:
                raise PurviewApiError("Purview Data Map repeated its continuation token")
            body["continuationToken"] = continuation

    def _get_mapped_columns(self, entities: list[ClassicEntity], entity_types: set[str]) -> Iterator[ClassicEntity]:
        """Columns of the tables just read, when their type is one the connector matches.

        Data Map search does not index columns, so a column is only reachable from its table.
        """
        guids = [
            column.guid
            for entity in entities
            for column in entity.relationships.columns
            if column.guid and column.type_name in entity_types
        ]
        yield from self._get_classic_entities([{"id": guid} for guid in dict.fromkeys(guids)])

    def _get_classic_entities(self, search_results: list[dict[str, Any]]) -> Iterator[ClassicEntity]:
        by_id = {item["id"]: item for item in search_results}
        identifiers = list(by_id)
        for offset in range(0, len(identifiers), 100):
            params = [("api-version", DATA_MAP_API_VERSION)]
            params.extend(("guid", identifier) for identifier in identifiers[offset : offset + 100])
            params.extend([("minExtInfo", "true"), ("ignoreRelationships", "false")])
            response = self.data_map.get("/datamap/api/atlas/v2/entity/bulk", params=params)
            for entity in response.get("entities", []):
                summary = by_id.get(entity.get("guid"), {})
                for field in ("contact", "endorsement"):
                    if field in summary and field not in entity:
                        entity[field] = summary[field]
                record = self._validate(ClassicEntity, entity, "classic-asset")
                if record is not None:
                    yield record

    def iter_classic_glossaries(self) -> Iterator[ClassicGlossary]:
        response = self.data_map.get("/datamap/api/atlas/v2/glossary", params={"api-version": DATA_MAP_API_VERSION})
        for summary in response.get("value", []):
            guid = summary.get("guid")
            if guid:
                detail = self.data_map.get(
                    f"/datamap/api/atlas/v2/glossary/{quote(guid, safe='')}",
                    params={"api-version": DATA_MAP_API_VERSION},
                )
                record = self._validate(ClassicGlossary, detail, "classic-glossary")
                if record is not None:
                    yield record

    def get_classic_term(self, guid: str) -> ClassicTerm:
        response = self.data_map.get(
            f"/datamap/api/atlas/v2/glossary/term/{quote(guid, safe='')}",
            params={"api-version": DATA_MAP_API_VERSION},
        )
        return ClassicTerm.model_validate(response)

    def get_classic_category(self, guid: str) -> ClassicCategory:
        response = self.data_map.get(
            f"/datamap/api/atlas/v2/glossary/category/{quote(guid, safe='')}",
            params={"api-version": DATA_MAP_API_VERSION},
        )
        return ClassicCategory.model_validate(response)

    def iter_unified_domains(self, max_items: int | None = None) -> Iterator[UnifiedDomain]:
        # Business domains page by $skipToken only; the API takes no page size to send.
        yield from self._iter_catalog("businessdomains", UnifiedDomain, max_items=max_items, token="$skipToken")

    def iter_unified_terms(self) -> Iterator[UnifiedTerm]:
        yield from self._iter_catalog("terms", UnifiedTerm)

    def iter_data_products(self) -> Iterator[UnifiedDataProduct]:
        yield from self._iter_catalog("dataProducts", UnifiedDataProduct)

    def iter_unified_assets(self) -> Iterator[UnifiedAsset]:
        yield from self._iter_catalog(
            "dataAssets",
            UnifiedAsset,
            params={"includeExtendedProperties": "false"},
        )

    def get_unified_asset(self, identifier: str) -> UnifiedAsset:
        response = self.catalog.get(
            f"/datagovernance/catalog/dataAssets/{quote(identifier, safe='')}",
            params={"api-version": UNIFIED_API_VERSION, "includeExtendedProperties": "false"},
        )
        return UnifiedAsset.model_validate(response)

    def iter_policies(self) -> Iterator[dict[str, Any]]:
        yield from self._iter_catalog("policies", None, items_key="values", token="skipToken")

    def iter_relationships(self, collection: str, identifier: str, entity_type: str) -> Iterator[Relationship]:
        path = f"{collection}/{quote(identifier, safe='')}/relationships"
        yield from self._iter_catalog(path, Relationship, params={"entityType": entity_type})

    def iter_unsupported(self, collection: str) -> Iterator[dict[str, Any]]:
        if collection != "objectives":
            raise ValueError(f"Unsupported Purview inventory collection: {collection}")
        yield from self._iter_catalog(collection, None)

    def iter_critical_data_elements(self) -> Iterator[CriticalDataElement]:
        yield from self._iter_catalog("criticalDataElements", CriticalDataElement)

    def get_data_column(self, identifier: str) -> DataColumn:
        response = self.catalog.get(
            f"{CATALOG_PATH}dataColumns/{quote(identifier, safe='')}", params={"api-version": UNIFIED_API_VERSION}
        )
        return DataColumn.model_validate(response)

    def get_data_product_policies(self, identifier: str) -> dict[str, Any]:
        """The access policy a data product enforces, including what it inherits from its domain."""
        response = self.catalog.get(
            f"{DATA_ACCESS_PATH}dataProducts/{quote(identifier, safe='')}/policySets/effective",
            params={"api-version": DATA_ACCESS_API_VERSION},
        )
        policies = response.get("policies", response)
        return policies if isinstance(policies, dict) else {}

    def iter_quality_rules(self, domain_id: str, product_id: str, asset_id: str) -> Iterator[QualityRule]:
        path = (
            f"business-domains/{quote(domain_id, safe='')}/data-products/{quote(product_id, safe='')}"
            f"/data-assets/{quote(asset_id, safe='')}/rules"
        )
        yield from self._iter_catalog(
            path, QualityRule, base=DATA_QUALITY_PATH, api_version=DATA_QUALITY_API_VERSION, token=""
        )

    def get_typedefs(self) -> dict[str, Any]:
        return self.data_map.get("/datamap/api/atlas/v2/types/typedefs", params={"api-version": DATA_MAP_API_VERSION})

    def get_lineage(self, guid: str, through: Collection[str] = ()) -> dict[str, Any]:
        """Downstream lineage of one asset, one hop further through each process of a type in `through`.

        Read from the `/next` endpoint: the classic lineage endpoint returns no relations for a
        hand-drawn dataset-to-dataset edge, which is the lineage this migration exists to carry over.
        """
        lineage: dict[str, Any] = {"guidEntityMap": {}, "relations": []}
        seen: set[str] = set()
        self._merge_lineage_hop(lineage, seen, guid)
        for target, header in list(lineage["guidEntityMap"].items()):
            if header.get("typeName") in through and target != guid:
                self._merge_lineage_hop(lineage, seen, target)
        return lineage

    def _merge_lineage_hop(self, lineage: dict[str, Any], seen: set[str], guid: str) -> None:
        """Every downstream relation of one entity, paged until a short page.

        `seen` holds a key per relation already kept, so a wide asset's relations are deduplicated
        in one pass rather than each one scanning the list.
        """
        limit = LINEAGE_PAGE_SIZE
        for offset in range(0, MAX_LINEAGE_WIDTH, limit):
            page = self.data_map.get(
                f"/datamap/api/atlas/v2/lineage/{quote(guid, safe='')}/next",
                params={"api-version": DATA_MAP_API_VERSION, "direction": "OUTPUT", "offset": offset, "limit": limit},
            )
            relations = page.get("relations", [])
            lineage["guidEntityMap"].update(page.get("guidEntityMap", {}))
            for relation in relations:
                key = json.dumps(relation, sort_keys=True, default=str)
                if key not in seen:
                    seen.add(key)
                    lineage["relations"].append(relation)
            if len(relations) < limit:
                return

    def _iter_catalog(
        self,
        path: str,
        model: type[PurviewModel] | None,
        params: dict[str, Any] | None = None,
        items_key: str = "value",
        token: str | None = None,
        page_size: int | None = None,
        max_items: int | None = None,
        base: str = CATALOG_PATH,
        api_version: str = UNIFIED_API_VERSION,
    ) -> Iterator[Any]:
        """Page through a Unified Catalog-style list. An empty token means nextLink-only paging."""
        size = page_size or self.connection.pageSize or 100
        request_path = f"{base}{path}"
        request_params: dict[str, Any] = {"api-version": api_version, **(params or {})}
        if token is None:
            request_params.update({"skip": 0, "top": size})
        previous_marker: str | None = None
        emitted = 0
        while True:
            response = self.catalog.get(request_path, params=request_params)
            items = response.get(items_key, [])
            for item in items:
                record = self._validate(model, item, path)
                if record is None:
                    continue
                yield record
                emitted += 1
                if max_items is not None and emitted >= max_items:
                    return
            next_link = response.get("nextLink")
            if next_link:
                request_path = self.catalog.continuation_path(next_link, base)
                request_params = {}
            elif token and response.get(token):
                request_params = {"api-version": api_version, token: response[token]}
                next_link = response[token]
            elif token is None and "skip" in request_params and len(items) == size:
                request_params["skip"] += size
                next_link = str(request_params["skip"])
            else:
                return
            marker = str(next_link)
            if marker == previous_marker:
                raise PurviewApiError(f"Purview Unified Catalog repeated its continuation marker for {path}")
            previous_marker = marker
