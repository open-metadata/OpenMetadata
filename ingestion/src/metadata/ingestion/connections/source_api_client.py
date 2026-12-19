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
REST client wrapper for source API calls with metrics tracking.

This module provides a TrackedREST class that wraps the base REST client
and automatically records metrics for API calls to source systems
(e.g., Tableau, Metabase, PowerBI, etc.).

Usage:
    from metadata.ingestion.connections.source_api_client import TrackedREST

    # Use TrackedREST instead of REST for source API clients
    client = TrackedREST(client_config)
    response = client.get("/dashboards")  # Automatically tracked
"""

import re
from time import perf_counter
from typing import Any

import requests

from metadata.ingestion.ometa.client import REST, ClientConfig
from metadata.utils.operation_metrics import OperationMetricsState

# Patterns used to detect path segments that are entity identifiers so they can be
# collapsed to "{id}". Source APIs that embed opaque IDs deep in the path (e.g. Sigma's
# /workbooks/{id}/lineage/elements/{elementId}) would otherwise produce a distinct metric
# key per entity, exploding the cardinality of "source_api_calls" and the dynamic field
# count of the ingestion_pipeline search index mapping. See issue #29141.
_UUID_RE = re.compile(
    r"^[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}$",
    re.IGNORECASE,
)
_NUMERIC_RE = re.compile(r"^\d+$")
_HEX_TOKEN_RE = re.compile(r"^[0-9a-f]{24,}$", re.IGNORECASE)  # Mongo ObjectId & longer hex
_VERSION_RE = re.compile(r"^v\d+$", re.IGNORECASE)  # API version segment, e.g. /v1 - not an id
# Opaque identifier: an id-charset token of reasonable length that contains at least one
# digit. Plain path words ("workbooks", "elements", "lineage", ...) have no digit and so
# are preserved; version segments are excluded above.
#
# Known, accepted trade-off: this heuristic also collapses static path words (length >= 4)
# that happen to contain a digit (e.g. "oauth2", "utf8", "log4j", "s3api", or compound
# versions like "v1beta1" that _VERSION_RE's exact "^v\d+$" does not cover). Those get merged
# under a shared "{id}" metric key, which reduces metric granularity but never affects
# correctness. Bounding cardinality is the explicit goal here (see issue #29141): the
# ingestion_pipeline index is fully protected by "dynamic: false" regardless, so slightly
# over-collapsing is preferable to an unbounded key space. Tighten the pattern (or add a
# static-segment allowlist) only if finer per-endpoint metrics are needed.
_OPAQUE_ID_RE = re.compile(r"^(?=.{4,}$)(?=.*\d)[A-Za-z0-9._~-]+$")


def _is_id_segment(part: str) -> bool:
    """Return True if a single path segment looks like an entity identifier."""
    if _VERSION_RE.match(part):
        return False
    return bool(
        _UUID_RE.match(part) or _NUMERIC_RE.match(part) or _HEX_TOKEN_RE.match(part) or _OPAQUE_ID_RE.match(part)
    )


def normalize_api_path(path: str) -> str:
    """
    Normalize an API path for metrics by replacing identifier segments with ``{id}``.

    This keeps the cardinality of recorded operations bounded regardless of how many
    source entities are walked.
    Example: ``/workbooks/3f2a.../lineage/elements/ab12`` -> ``/workbooks/{id}/lineage/elements/{id}``
    """
    cleaned_parts = [
        "{id}" if _is_id_segment(part) else part for part in path.split("?", maxsplit=1)[0].split("/") if part
    ]
    return "/" + "/".join(cleaned_parts) if cleaned_parts else "/"


class TrackedREST(REST):
    """
    REST client that tracks API calls under 'source_api_calls' category.

    Use this class for source API clients (Tableau, Metabase, PowerBI, etc.)
    to automatically collect metrics on API call duration and frequency.

    Metrics are recorded asynchronously to minimize latency impact.
    """

    def __init__(self, config: ClientConfig, source_name: str | None = None):
        """
        Initialize TrackedREST client.

        Args:
            config: REST client configuration
            source_name: Optional name to identify the source system in metrics.
                        If not provided, extracts from base_url.
        """
        super().__init__(config)
        self._source_name = source_name or self._extract_source_name(config.base_url)
        self._metrics = OperationMetricsState()

    @staticmethod
    def _extract_source_name(base_url: str) -> str:
        """Extract a short source name from the base URL."""
        try:
            # Remove protocol and extract domain
            url = base_url.replace("https://", "").replace("http://", "")
            # Get first part of domain
            domain = url.split("/")[0].split(":")[0]
            # Remove common suffixes for cleaner names
            for suffix in [".com", ".io", ".net", ".org", ".cloud"]:
                domain = domain.replace(suffix, "")
            return domain.split(".")[-1]  # Get the main domain name
        except Exception:
            return "unknown"

    def _extract_api_path(self, path: str) -> str:
        """
        Extract a meaningful API path for metrics.

        Replaces IDs and UUIDs with placeholders for better aggregation.
        Example: /dashboard/123-abc -> /dashboard/{id}
        """
        return normalize_api_path(path)

    def _record_api_call(self, method: str, path: str, duration_ms: float) -> None:
        """Record an API call metric."""
        api_path = self._extract_api_path(path)
        operation = f"{method}:{api_path}"
        self._metrics.record_operation(
            category="source_api_calls",
            operation=operation,
            duration_ms=duration_ms,
            entity_type=self._source_name,
        )

    def get(self, path, data=None, headers=None, *, retries: int | None = None, retry_safe_get: bool = False):
        """GET method with tracking."""
        start = perf_counter()
        try:
            if retry_safe_get:
                return super().get(path, data, headers, retries=retries, retry_safe_get=True)
            if retries is None:
                return super().get(path, data, headers)
            return super().get(path, data, headers, retries=retries)
        finally:
            duration_ms = (perf_counter() - start) * 1000
            self._record_api_call("GET", path, duration_ms)

    def get_raw(
        self,
        path: str,
        data: Any = None,
        headers: dict | None = None,
        retry_wait: int | None = None,
        retries: int | None = None,
        *,
        retry_safe_get: bool = False,
    ) -> requests.Response:
        """GET returning the raw response, with tracking."""
        start = perf_counter()
        try:
            return super().get_raw(
                path, data, headers, retry_wait=retry_wait, retries=retries, retry_safe_get=retry_safe_get
            )
        finally:
            duration_ms = (perf_counter() - start) * 1000
            self._record_api_call("GET", path, duration_ms)

    def post(
        self,
        path: str,
        data: Any = None,
        json: Any = None,
        headers: dict | None = None,
        timeout: float | tuple[float, float] | None = None,
        retries: int | None = None,
    ):
        """POST method with tracking."""
        start = perf_counter()
        try:
            return super().post(path, data, json, headers, timeout=timeout, retries=retries)
        finally:
            duration_ms = (perf_counter() - start) * 1000
            self._record_api_call("POST", path, duration_ms)

    def put(self, path, data=None, json=None, headers=None, *, retries: int | None = None):
        """PUT method with tracking."""
        start = perf_counter()
        try:
            if retries is None:
                return super().put(path, data, json, headers)
            return super().put(path, data, json, headers, retries=retries)
        finally:
            duration_ms = (perf_counter() - start) * 1000
            self._record_api_call("PUT", path, duration_ms)

    def patch(self, path, data=None, headers=None):
        """PATCH method with tracking."""
        start = perf_counter()
        try:
            return super().patch(path, data, headers)
        finally:
            duration_ms = (perf_counter() - start) * 1000
            self._record_api_call("PATCH", path, duration_ms)

    def delete(self, path, data=None, json=None, headers=None, *, retries: int | None = None):
        """DELETE method with tracking."""
        start = perf_counter()
        try:
            if retries is None:
                return super().delete(path, data, json, headers)
            return super().delete(path, data, json, headers, retries=retries)
        finally:
            duration_ms = (perf_counter() - start) * 1000
            self._record_api_call("DELETE", path, duration_ms)
