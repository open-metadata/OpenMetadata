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
Solr REST client.

Talks to a Solr instance over its HTTP admin and schema APIs. The same client
works for a standalone Solr and for SolrCloud (point ``base_url`` at any node of
the cluster). Indexes are SolrCloud collections or standalone cores, chosen by
the mode Solr reports.
"""

from typing import Any

import requests

COLLECTIONS_LIST = "admin/collections"
CORES_STATUS = "admin/cores"
SYSTEM_INFO = "admin/info/system"
SOLR_CLOUD_MODE = "solrcloud"


class SolrClient:
    """Thin wrapper over the Solr HTTP API used for metadata extraction."""

    def __init__(
        self,
        base_url: str,
        username: str | None = None,
        password: str | None = None,
        verify_ssl: bool | str | None = True,
        cert: str | tuple[str, str] | None = None,
        timeout: int = 30,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout
        self.session = requests.Session()
        if username:
            self.session.auth = (username, password or "")
        # requests treats ``None`` as "verify with default CAs"; keep that meaning
        # only when the caller did not opt out via verify_ssl=False.
        self.session.verify = True if verify_ssl is None else verify_ssl
        if cert:
            self.session.cert = cert

    def _get(self, path: str, params: dict[str, Any] | None = None) -> dict[str, Any]:
        query = {"wt": "json"}
        if params:
            query.update(params)
        response = self.session.get(
            f"{self.base_url}/{path}",
            params=query,
            timeout=self.timeout,
        )
        response.raise_for_status()
        return response.json()

    def get_system_info(self) -> dict[str, Any]:
        """Reach the instance and read its system information (access check)."""
        return self._get(SYSTEM_INFO)

    def get_mode(self) -> str | None:
        """Solr's own run mode from system info: ``solrcloud`` or ``std``."""
        return self.get_system_info().get("mode")

    def list_collections(self, mode: str | None = None) -> list[str]:
        """
        List the indexes a Solr user works with.

        On SolrCloud these are collections, and errors propagate: the Cores API
        there lists internal shard replicas, and only those hosted on the node
        asked, so it must never stand in for a failed collection listing. On a
        standalone Solr every core is a user-facing index.
        """
        if (mode or self.get_mode()) == SOLR_CLOUD_MODE:
            payload = self._get(COLLECTIONS_LIST, params={"action": "LIST"})
            return list(payload.get("collections") or [])
        cores = self._get(CORES_STATUS, params={"action": "STATUS"})
        return list((cores.get("status") or {}).keys())

    def get_cluster_status(self) -> dict[str, Any]:
        """SolrCloud collections, with their layout and aliases, from CLUSTERSTATUS."""
        payload = self._get(COLLECTIONS_LIST, params={"action": "CLUSTERSTATUS"})
        return payload.get("cluster") or {}

    def get_schema(self, collection: str) -> dict[str, Any]:
        """Return the raw Solr schema for a collection/core."""
        payload = self._get(f"{collection}/schema")
        return payload.get("schema") or {}

    def get_sample_documents(self, collection: str, size: int) -> list[dict[str, Any]]:
        """Return up to ``size`` documents from a collection for sample data."""
        payload = self._get(
            f"{collection}/select",
            params={"q": "*:*", "rows": size},
        )
        return (payload.get("response") or {}).get("docs") or []

    def close(self) -> None:
        self.session.close()
