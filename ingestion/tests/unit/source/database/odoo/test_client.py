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
Odoo client tests. Only the HTTP layer is replaced: requests and responses are real XML-RPC.
"""

import xmlrpc.client
from unittest.mock import MagicMock

import pytest
import requests

from metadata.generated.schema.entity.services.connections.database.odooConnection import (
    OdooConnection as OdooConnectionConfig,
)
from metadata.ingestion.source.database.odoo import client as odoo_client
from metadata.ingestion.source.database.odoo.client import (
    OdooApiException,
    OdooAuthenticationException,
    OdooClient,
)
from metadata.ingestion.source.database.odoo.connection import (
    OdooConnection,
    resolve_verify,
)

UID = 7


def build_connection(**overrides) -> OdooConnectionConfig:
    values = {
        "hostPort": "https://odoo.example.com/",
        "odooDatabase": "prod",
        "username": "admin",
        "password": "secret",
        **overrides,
    }
    return OdooConnectionConfig.model_validate(values)


class FakeOdoo:
    """
    Answers the two XML-RPC endpoints the client uses and records every call
    """

    def __init__(self, models: list[dict] | None = None, fields: dict[str, list[dict]] | None = None, uid=UID):
        self.models = models or []
        self.fields = fields or {}
        self.uid = uid
        self.calls: list[tuple[str, str, tuple]] = []

    def post(self, url, data, headers, verify, timeout):
        params, method = xmlrpc.client.loads(data)
        self.calls.append((url, method, params))
        if method == "authenticate":
            result = self.uid
        else:
            result = self.search_read(params)
        response = MagicMock()
        response.content = xmlrpc.client.dumps((result,), methodresponse=True, allow_none=True).encode()
        return response

    def search_read(self, params):
        _database, _uid, _password, model, _method, args, kwargs = params
        rows = self.models if model == "ir.model" else self.fields[args[0][0][2]]
        return rows[kwargs["offset"] : kwargs["offset"] + kwargs["limit"]]


def client_with(fake: FakeOdoo, **connection_overrides) -> OdooClient:
    client = OdooClient(build_connection(**connection_overrides))
    client.session = MagicMock(post=fake.post)
    return client


class TestAuthentication:
    def test_uid_is_fetched_once_and_reused(self):
        fake = FakeOdoo(models=[{"model": "res.partner"}])
        client = client_with(fake)
        list(client.list_models())
        list(client.list_models())
        assert [method for _, method, _ in fake.calls].count("authenticate") == 1

    def test_rejected_login_names_database_and_user(self):
        client = client_with(FakeOdoo(uid=False))
        with pytest.raises(OdooAuthenticationException, match=r"\[admin\].*\[prod\]"):
            client.test_access()

    def test_base_url_has_no_trailing_slash(self):
        fake = FakeOdoo()
        client_with(fake).test_access()
        assert fake.calls[0][0] == "https://odoo.example.com/xmlrpc/2/common"


class TestPagination:
    def test_models_are_read_across_every_page(self, monkeypatch):
        monkeypatch.setattr(odoo_client, "PAGE_SIZE", 2)
        models = [{"model": f"x.m{i}"} for i in range(5)]
        fake = FakeOdoo(models=models)
        client = client_with(fake)
        assert [row["model"] for row in client.list_models()] == [m["model"] for m in models]
        searches = [call for call in fake.calls if call[1] == "execute_kw"]
        assert [call[2][6]["offset"] for call in searches] == [0, 2, 4]

    def test_exact_multiple_of_page_size_stops_on_empty_page(self, monkeypatch):
        monkeypatch.setattr(odoo_client, "PAGE_SIZE", 2)
        client = client_with(FakeOdoo(models=[{"model": "a"}, {"model": "b"}]))
        assert len(list(client.list_models())) == 2

    def test_only_models_with_a_table_are_requested(self):
        fake = FakeOdoo(models=[{"model": "res.partner"}])
        list(client_with(fake).list_models())
        search = next(call for call in fake.calls if call[1] == "execute_kw")
        assert search[2][5] == [[["transient", "=", False], ["field_id.name", "=", "id"]]]

    def test_fields_are_requested_for_one_model(self):
        fake = FakeOdoo(fields={"res.partner": [{"name": "id", "ttype": "integer"}]})
        assert list(client_with(fake).list_fields("res.partner")) == [{"name": "id", "ttype": "integer"}]


class TestErrors:
    def test_network_failure_is_wrapped(self):
        client = client_with(FakeOdoo())
        client.session = MagicMock(post=MagicMock(side_effect=requests.ConnectionError("refused")))
        with pytest.raises(OdooApiException, match="Cannot reach Odoo"):
            client.test_access()

    def test_odoo_fault_is_wrapped_with_its_message(self):
        fault = xmlrpc.client.dumps(xmlrpc.client.Fault(1, "AccessError: no ir.model"), methodresponse=True)
        client = client_with(FakeOdoo())
        client.session = MagicMock(post=MagicMock(return_value=MagicMock(content=fault.encode())))
        with pytest.raises(OdooApiException, match=r"AccessError: no ir\.model"):
            client.test_access()


class TestSslVerification:
    def test_no_ssl_config_verifies_against_system_cas(self):
        assert resolve_verify(build_connection()) is True

    def test_ignore_disables_verification(self):
        assert resolve_verify(build_connection(verifySSL="ignore")) is False

    def test_connection_hands_the_resolved_value_to_the_client(self):
        connection = OdooConnection(build_connection(verifySSL="ignore"))
        assert connection.client.verify is False
