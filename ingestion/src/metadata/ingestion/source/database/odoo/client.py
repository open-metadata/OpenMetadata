#  Copyright 2025 OpenMetadata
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
Odoo client built on the external XML-RPC API.

The calls are posted with `requests` instead of `xmlrpc.client.ServerProxy`
so that SSL verification and timeouts follow the same rules as the other
REST based connectors.
"""

import xmlrpc.client
from collections.abc import Iterator
from typing import Any

import requests

from metadata.generated.schema.entity.services.connections.database.odooConnection import (
    OdooConnection,
)
from metadata.utils.helpers import clean_uri
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

COMMON_ENDPOINT = "/xmlrpc/2/common"
OBJECT_ENDPOINT = "/xmlrpc/2/object"
MODEL_MODEL = "ir.model"
FIELD_MODEL = "ir.model.fields"
PAGE_SIZE = 500
REQUEST_TIMEOUT_SECONDS = 60

MODEL_COLUMNS = ["model", "name", "info"]
FIELD_COLUMNS = ["name", "field_description", "ttype", "relation", "required", "size", "help"]
# Transient models back wizards and are emptied by a vacuum job, and abstract models are mixins with
# no table. Odoo does not expose an abstract flag, but only a model with a table has an `id` field.
TABLE_MODELS_DOMAIN = [["transient", "=", False], ["field_id.name", "=", "id"]]


class OdooApiException(Exception):  # noqa: N818
    """
    Raised when Odoo cannot be reached or rejects a call
    """


class OdooAuthenticationException(OdooApiException):
    """
    Raised when Odoo rejects the database, user or password
    """


class OdooClient:
    """
    Reads the Odoo model registry: `ir.model` for tables and `ir.model.fields` for columns
    """

    def __init__(self, config: OdooConnection, verify: bool | str = True):
        self.config = config
        self.base_url = clean_uri(str(config.hostPort))
        self.database = config.odooDatabase
        self.username = config.username
        self.password = config.password.get_secret_value()
        self.verify = verify
        self.session = requests.Session()
        self._uid: int | None = None

    def _post(self, endpoint: str, method: str, params: tuple) -> Any:
        payload = xmlrpc.client.dumps(params, methodname=method, allow_none=True)
        try:
            response = self.session.post(
                f"{self.base_url}{endpoint}",
                data=payload.encode("utf-8"),
                headers={"Content-Type": "text/xml"},
                verify=self.verify,
                timeout=REQUEST_TIMEOUT_SECONDS,
            )
            response.raise_for_status()
            result, _ = xmlrpc.client.loads(response.content)
        except requests.RequestException as exc:
            raise OdooApiException(f"Cannot reach Odoo at [{self.base_url}]: {exc}") from exc
        except xmlrpc.client.Fault as fault:
            raise OdooApiException(f"Odoo rejected [{method}]: {fault.faultString}") from fault
        return result[0]

    @property
    def uid(self) -> int:
        """
        Authenticate once and reuse the user id. Odoo answers `False` for bad credentials
        and for an unknown database, so both are reported together.
        """
        uid = self._uid
        if uid is None:
            uid = self._post(COMMON_ENDPOINT, "authenticate", (self.database, self.username, self.password, {}))
            if not uid:
                raise OdooAuthenticationException(
                    f"Odoo rejected the login for user [{self.username}] on database [{self.database}]. "
                    "Check the database name, the user and the password or API key."
                )
            self._uid = uid
        return uid

    def _execute(self, model: str, method: str, args: list, kwargs: dict | None = None) -> Any:
        return self._post(
            OBJECT_ENDPOINT,
            "execute_kw",
            (self.database, self.uid, self.password, model, method, args, kwargs or {}),
        )

    def _search_read(self, model: str, domain: list, columns: list[str], order: str) -> Iterator[dict]:
        """
        Pages through the results; Odoo returns every match at once when no limit is given
        """
        offset = 0
        has_more = True
        while has_more:
            page = self._execute(
                model,
                "search_read",
                [domain],
                {"fields": columns, "limit": PAGE_SIZE, "offset": offset, "order": order},
            )
            yield from page
            has_more = len(page) == PAGE_SIZE
            offset += PAGE_SIZE

    def test_access(self) -> int:
        """
        Authenticate against the configured database
        """
        return self.uid

    def list_models(self) -> Iterator[dict]:
        """
        Every readable model that has a table
        """
        return self._search_read(MODEL_MODEL, TABLE_MODELS_DOMAIN, MODEL_COLUMNS, "model")

    def list_fields(self, model_name: str) -> Iterator[dict]:
        """
        The stored and computed fields of one model, in declaration order
        """
        return self._search_read(FIELD_MODEL, [["model", "=", model_name]], FIELD_COLUMNS, "id")
