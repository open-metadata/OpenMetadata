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
REST client for the Pinecone control and data planes.

The connector reads indexes, their namespaces and a bounded sample of record
metadata. It never keeps vector values: they are large and say nothing a catalog
can use.
"""

from __future__ import annotations

import math
from functools import lru_cache
from itertools import islice
from typing import TYPE_CHECKING, Any
from urllib.parse import quote, urlencode

import requests
from requests.adapters import HTTPAdapter
from urllib3.util.retry import Retry

from metadata.ingestion.source.database.pinecone.models import (
    DEFAULT_NAMESPACE,
    IndexDescription,
    NamespaceStats,
    PineconeRecord,
    RecordRead,
)

if TYPE_CHECKING:
    from collections.abc import Iterable, Iterator

API_VERSION = "2025-10"
DEFAULT_TIMEOUT_SECONDS = 30
LIST_PAGE_LIMIT = 100
NAMESPACE_PAGE_LIMIT = 100
NOT_FOUND = 404
# Record IDs travel as repeated query parameters, so a batch bounds the URL length.
FETCH_BATCH_SIZE = 50
QUERY_TOP_K_LIMIT = 1000
DESCRIBE_CACHE_SIZE = 128
RETRY_STATUSES = (429, 500, 502, 503, 504)


class DataPlaneError(requests.HTTPError):
    """An index host failed a request. The control plane may still accept the same key."""


class NoPrivateEndpointError(Exception):
    """Index data is to be read through a private endpoint, but the index has none."""


def _batched(items: Iterable[str], size: int) -> Iterator[list[str]]:
    iterator = iter(items)
    while batch := list(islice(iterator, size)):
        yield batch


def _namespace_stats(namespace: dict[str, Any]) -> NamespaceStats:
    """A namespace as the namespaces endpoint describes it; counts arrive as strings."""
    size = namespace.get("size_bytes")
    return NamespaceStats(
        name=namespace["name"],
        record_count=int(namespace.get("record_count") or 0),
        size_bytes=int(size) if size is not None else None,
    )


def _retrying_session() -> requests.Session:
    session = requests.Session()
    # Every call the connector makes is a read, so POSTs are as safe to retry as GETs.
    retry = Retry(total=3, backoff_factor=1, status_forcelist=RETRY_STATUSES, allowed_methods=None)
    adapter = HTTPAdapter(max_retries=retry)
    session.mount("https://", adapter)
    session.mount("http://", adapter)
    return session


class PineconeClient:
    """Read-only access to one Pinecone project, as its API key allows."""

    def __init__(
        self,
        api_key: str,
        api_url: str,
        verify_ssl: bool | str | None = None,
        session: requests.Session | None = None,
        use_private_endpoints: bool = False,
    ) -> None:
        self._api_url = api_url.rstrip("/")
        self._use_private_endpoints = use_private_endpoints
        self._session = session or _retrying_session()
        self._session.headers.update(
            {"Api-Key": api_key, "X-Pinecone-Api-Version": API_VERSION, "Accept": "application/json"}
        )
        if verify_ssl is not None:
            self._session.verify = verify_ssl
        self.describe_index = lru_cache(maxsize=DESCRIBE_CACHE_SIZE)(self._describe_index)

    def list_indexes(self) -> list[IndexDescription]:
        body = self._request("GET", f"{self._api_url}/indexes")
        return [IndexDescription.model_validate(index) for index in body.get("indexes") or []]

    def _describe_index(self, name: str) -> IndexDescription:
        return IndexDescription.model_validate(self._request("GET", f"{self._api_url}/indexes/{name}"))

    def list_namespaces(self, index: IndexDescription) -> list[NamespaceStats]:
        """Namespaces with their record counts, sorted by name.

        Serverless indexes page through the namespaces endpoint, which scales to
        indexes with many namespaces. Pod indexes only have the index statistics.
        """
        namespaces = self._paged_namespaces(index) if index.is_serverless else self._namespaces_from_stats(index)
        return sorted(namespaces, key=lambda namespace: namespace.name)

    def describe_namespace(self, index: IndexDescription, namespace: str) -> NamespaceStats | None:
        """One namespace's record count and size, or None when it no longer exists."""
        if not index.is_serverless:
            return next((found for found in self._namespaces_from_stats(index) if found.name == namespace), None)
        try:
            body = self._request("GET", f"{self._data_url(index)}/namespaces/{quote(namespace, safe='')}")
        except requests.HTTPError as error:
            if error.response is not None and error.response.status_code == NOT_FOUND:
                return None
            raise
        return _namespace_stats(body)

    def _paged_namespaces(self, index: IndexDescription) -> list[NamespaceStats]:
        namespaces: list[NamespaceStats] = []
        params: dict[str, Any] = {"limit": NAMESPACE_PAGE_LIMIT}
        while True:
            body = self._request("GET", f"{self._data_url(index)}/namespaces", params=params)
            namespaces.extend(_namespace_stats(namespace) for namespace in body.get("namespaces") or [])
            token = (body.get("pagination") or {}).get("next")
            if not token:
                return namespaces
            params = {"limit": NAMESPACE_PAGE_LIMIT, "paginationToken": token}

    def _namespaces_from_stats(self, index: IndexDescription) -> list[NamespaceStats]:
        body = self._request("POST", f"{self._data_url(index)}/describe_index_stats", json={})
        # A pod index may list its default namespace as "", which is no table name; see _wire_namespace.
        return [
            NamespaceStats(name=name or DEFAULT_NAMESPACE, record_count=stats.get("vectorCount", 0))
            for name, stats in (body.get("namespaces") or {}).items()
        ]

    def sample_records(self, index: IndexDescription, namespace: str, limit: int) -> list[PineconeRecord]:
        """Up to ``limit`` records of a namespace, metadata only."""
        return self.read_records(index, namespace, limit).records

    def read_records(self, index: IndexDescription, namespace: str, limit: int) -> RecordRead:
        """Up to ``limit`` records of a namespace, and whether they reach the end of it.

        Serverless indexes list record IDs in order, so the read is the first
        IDs. Pod indexes cannot list, so a similarity query stands in, which
        skews the read towards whatever sits near the query vector.
        """
        if index.is_serverless:
            ids, complete = self._list_record_ids(index, namespace, limit)
            return RecordRead(records=self.fetch_records(index, namespace, ids), complete=complete)
        return self._query_sample(index, namespace, limit)

    def max_sample_size(self, index: IndexDescription) -> int | None:
        """The most records one sample of the index can hold, or None when only the namespace limits it.

        Pod indexes are sampled with one top-K query, and sparse pod indexes cannot be sampled.
        """
        if index.is_serverless:
            return None
        return QUERY_TOP_K_LIMIT if index.is_dense and index.dimension else 0

    def _list_record_ids(self, index: IndexDescription, namespace: str, limit: int) -> tuple[list[str], bool]:
        """Up to ``limit`` record IDs, and whether the listing ran out before the limit cut it off."""
        ids: list[str] = []
        token: str | None = None
        while len(ids) < limit:
            params: dict[str, Any] = {"namespace": namespace, "limit": min(LIST_PAGE_LIMIT, limit - len(ids))}
            if token:
                params["paginationToken"] = token
            body = self._request("GET", f"{self._data_url(index)}/vectors/list", params=params)
            ids.extend(vector["id"] for vector in body.get("vectors") or [])
            token = (body.get("pagination") or {}).get("next")
            if not token:
                return ids[:limit], len(ids) <= limit
        return ids[:limit], False

    def fetch_records(self, index: IndexDescription, namespace: str, ids: list[str]) -> list[PineconeRecord]:
        fetched: dict[str, PineconeRecord] = {}
        for batch in _batched(ids, FETCH_BATCH_SIZE):
            params = [("ids", record_id) for record_id in batch] + [("namespace", namespace)]
            body = self._request("GET", f"{self._data_url(index)}/vectors/fetch", params=params)
            for record_id, vector in (body.get("vectors") or {}).items():
                fetched[record_id] = PineconeRecord(id=record_id, metadata=vector.get("metadata") or {})
        return [fetched[record_id] for record_id in ids if record_id in fetched]

    def _wire_namespace(self, index: IndexDescription, namespace: str) -> str:
        """The name a pod index's data plane knows a namespace by.

        A default namespace listed as "" is ingested as __default__, so it is read back under the name
        the index itself listed rather than one it may not resolve.
        """
        if index.is_serverless or namespace != DEFAULT_NAMESPACE:
            return namespace
        listed = self._request("POST", f"{self._data_url(index)}/describe_index_stats", json={}).get("namespaces") or {}
        return "" if DEFAULT_NAMESPACE not in listed and "" in listed else namespace

    def _query_sample(self, index: IndexDescription, namespace: str, limit: int) -> RecordRead:
        if not (index.is_dense and index.dimension):
            return RecordRead()
        # A uniform unit vector is a valid query under every metric, unlike the zero vector under cosine.
        component = 1 / math.sqrt(index.dimension)
        top_k = min(limit, QUERY_TOP_K_LIMIT)
        body = self._request(
            "POST",
            f"{self._data_url(index)}/query",
            json={
                "namespace": self._wire_namespace(index, namespace),
                "vector": [component] * index.dimension,
                "topK": top_k,
                "includeMetadata": True,
                "includeValues": False,
            },
        )
        matches = body.get("matches") or []
        # Only a query that came back short of its top K ran out of records; one capped at the
        # query limit says nothing of the records past it.
        return RecordRead(
            records=[PineconeRecord(id=match["id"], metadata=match.get("metadata") or {}) for match in matches],
            complete=len(matches) < top_k,
        )

    def close(self) -> None:
        self._session.close()

    def _data_url(self, index: IndexDescription) -> str:
        """Private endpoints carry only index data; the control plane stays on the API URL."""
        if not self._use_private_endpoints:
            return f"https://{index.host}"
        if not index.private_host:
            raise NoPrivateEndpointError(
                f"Index [{index.name}] has no private endpoint host, so its data cannot be read through one"
            )
        return f"https://{index.private_host}"

    def _request(self, method: str, url: str, params: Any = None, **kwargs: Any) -> dict[str, Any]:
        if params is not None:
            # Pinecone reads "+" as a plus sign, so a space in a namespace must travel as %20.
            params = urlencode(params, doseq=True, safe="", quote_via=quote)
        response = self._session.request(method, url, params=params, timeout=DEFAULT_TIMEOUT_SECONDS, **kwargs)
        try:
            response.raise_for_status()
        except requests.HTTPError as error:
            if url.startswith(self._api_url):
                raise
            raise DataPlaneError(*error.args, request=error.request, response=error.response) from error
        return response.json() if response.content else {}
