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

from collections.abc import Iterator
from dataclasses import dataclass
from threading import Lock
from time import monotonic
from typing import cast
from urllib.parse import parse_qsl, urljoin, urlsplit

import requests

from metadata.generated.schema.entity.services.connections.dashboard.sapS4Hana.basicAuth import BasicAuth
from metadata.generated.schema.entity.services.connections.database.sapS4HanaApplicationConnection import (
    SapS4HanaApplicationConnection,
)
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.saps4hanaapplication.parser import EntitySet, parse_metadata

CATALOG = "/sap/opu/odata/IWFND/CATALOGSERVICE;v=2/ServiceCollection"


@dataclass(frozen=True)
class Service:
    name: str
    path: str


@dataclass(frozen=True)
class RejectedService:
    entry: str
    reason: str


class SapClient:
    def __init__(self, config: SapS4HanaApplicationConnection):
        self.config = config
        self.host = str(config.hostPort).rstrip("/")
        parsed = urlsplit(self.host)
        if (
            parsed.scheme != "https"
            or not parsed.hostname
            or parsed.username
            or parsed.path
            or parsed.query
            or parsed.fragment
        ):
            raise ValueError("Use an HTTPS SAP host without credentials, path or query")
        self._expiry = 0.0
        self._token = ""
        self._lock = Lock()

    def _authorization(self) -> dict:
        auth = self.config.authType
        if isinstance(auth, BasicAuth):
            return {"auth": (auth.username, auth.password.get_secret_value())}
        with self._lock:
            if monotonic() >= self._expiry:
                if auth.tokenEndpoint.scheme != "https":
                    raise ValueError("OAuth requires an HTTPS token endpoint")
                response = requests.post(
                    str(auth.tokenEndpoint),
                    auth=(auth.clientId, auth.clientSecret.get_secret_value()),
                    data={"grant_type": "client_credentials"},
                    timeout=30,
                    allow_redirects=False,
                )
                response.raise_for_status()
                if response.status_code != 200:
                    raise ValueError("Unexpected SAP token response")
                data = response.json()
                self._token = data["access_token"]
                self._expiry = monotonic() + int(data.get("expires_in", 300)) - 30
            return {"headers": {"Authorization": f"Bearer {self._token}"}}

    def _get(self, path: str, params: dict | None = None) -> requests.Response:
        response = requests.get(
            self.host + path,
            params={**(params or {}), "sap-client": self.config.clientNumber or "100"},
            timeout=30,
            allow_redirects=False,
            **self._authorization(),
        )
        response.raise_for_status()
        if response.status_code != 200:
            raise ValueError("Unexpected SAP response. Check the configured endpoint and authentication.")
        return response

    def _service(self, value: str) -> Service:
        if not value or value.startswith("//") or any(c in value for c in ("?", "#", "\\", "%", "$")) or ".." in value:
            raise ValueError("Invalid OData service path")
        if "/" not in value:
            value = "/sap/opu/odata/sap/" + value
        parsed = urlsplit(urljoin(self.host + "/", value))
        if (parsed.scheme, parsed.netloc) != ("https", urlsplit(self.host).netloc) or not parsed.path.startswith(
            ("/sap/opu/odata/", "/sap/opu/odata4/")
        ):
            raise ValueError("Expected a local SAP OData service")
        path = parsed.path.rstrip("/")
        segments = path.rsplit("/", 2)
        identifier = segments[-1]
        if path.startswith("/sap/opu/odata4/") and identifier.isdecimal():
            identifier = f"{segments[-2]}_{identifier}"
        return Service(identifier, path)

    def _discovered(self, entry: dict) -> Service:
        # Gateway reports each service under the SAP system's own host, which a Web Dispatcher or proxy can hide.
        # Only the path is kept, so every request and credential stays on the configured origin.
        url = entry.get("ServiceUrl")
        return self._service(urlsplit(url).path if url else entry["TechnicalServiceName"])

    def services(self) -> Iterator[Service | RejectedService]:
        # The server stores an omitted list as an empty one, so empty means discovery, like an absent list.
        if self.config.services:
            for entry in self.config.services:
                yield self._service(model_str(entry))
            return
        params = {"$format": "json"}
        seen = set()
        while True:
            page = self._get(CATALOG, params).json()["d"]
            for entry in page["results"]:
                try:
                    yield self._discovered(entry)
                except (KeyError, ValueError) as exc:
                    yield RejectedService(str(entry.get("ServiceUrl") or entry.get("TechnicalServiceName")), str(exc))
            link = page.get("__next")
            if not link:
                break
            next_url = urlsplit(urljoin(self.host + CATALOG, link))
            if next_url._replace(query="").geturl() != self.host + CATALOG or link in seen or len(seen) >= 10000:
                raise ValueError("Invalid SAP Gateway pagination link")
            seen.add(link)
            params = dict(parse_qsl(next_url.query))

    def tables(self, service: Service) -> list[EntitySet]:
        return parse_metadata(self._get(service.path + "/$metadata").content)

    def check_access(self) -> None:
        if self.config.services:
            for service in self.services():
                self.tables(cast("Service", service))
        elif not any(isinstance(service, Service) for service in self.services()):
            raise ValueError("No OData services visible in SAP Gateway")
