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

"""Configured settings survive individual driver builds."""

import pytest
from pydantic import BaseModel, ConfigDict, PrivateAttr

from metadata.ingestion.connections.connection import (
    BaseConnection,
    IsolatedConnection,
)
from metadata.ingestion.connections.secrets import copy_connection_settings


class Settings(BaseModel):
    model_config = ConfigDict(arbitrary_types_allowed=True, extra="allow")
    options: dict
    _private: dict = PrivateAttr(default_factory=dict)


class LiveSession:
    def __deepcopy__(self, memo):
        raise AssertionError("Live resources must not be deep-copied")


class Connection(IsolatedConnection):
    def _get_client_from_settings(self, settings):
        settings.options.setdefault("attempts", []).append("built")
        return settings


def test_copy_preserves_aliases_cycles_private_extras_and_live_resources():
    shared = []
    shared.append(shared)
    session = LiveSession()
    settings = Settings(options={"one": shared, "two": shared, "session": session}, extra={"items": []})
    settings._private["shared"] = shared
    copied = copy_connection_settings(settings)
    assert copied is not settings
    assert copied.options["one"] is copied.options["two"]
    assert copied.options["one"][0] is copied.options["one"]
    assert copied._private["shared"] is copied.options["one"]
    assert copied.options["session"] is session
    copied.extra["items"].append("new")
    assert settings.extra == {"items": []}


def test_copy_preserves_tuple_list_cycle_and_shared_tuple_identity():
    items = []
    cycle = (items,)
    items.append(cycle)
    configured = {"cycle": cycle, "same_cycle": cycle, "items": items}

    copied = copy_connection_settings(configured)

    assert isinstance(copied["cycle"], tuple)
    assert copied["cycle"] is not cycle
    assert copied["cycle"] is copied["same_cycle"]
    assert copied["cycle"][0] is copied["items"]
    assert copied["items"] is not items
    assert copied["items"][0] is copied["cycle"]
    copied["items"].append("attempt-only")
    assert len(items) == 1
    assert items[0] is cycle


def test_copy_detaches_set_and_frozenset_preserving_shared_opaque_leaf():
    session = LiveSession()
    mutable = {session}
    frozen = frozenset({session})
    configured = {"mutable": mutable, "same_mutable": mutable, "frozen": frozen, "same_frozen": frozen, "leaf": session}

    copied = copy_connection_settings(configured)

    assert type(copied["mutable"]) is set
    assert type(copied["frozen"]) is frozenset
    assert copied["mutable"] is not mutable
    assert copied["frozen"] is not frozen
    assert copied["mutable"] is copied["same_mutable"]
    assert copied["frozen"] is copied["same_frozen"]
    assert next(iter(copied["mutable"])) is session
    assert next(iter(copied["frozen"])) is session
    assert copied["leaf"] is session
    copied["mutable"].clear()
    assert mutable == {session}
    assert frozen == frozenset({session})


def test_isolated_owner_snapshots_and_rebuilds_but_caches_current_client():
    settings = Settings(options={"attempts": []})
    owner = Connection(settings)
    settings.options["attempts"].append("caller")
    owner.service_connection.options["attempts"].append("reader")
    first = owner.client
    assert owner.client is first
    assert first.options["attempts"] == ["built"]
    owner.close()
    assert owner.client is not first
    assert owner.client.options["attempts"] == ["built"]
    assert owner.service_connection.options["attempts"] == []
    with pytest.raises(AttributeError):
        owner.service_connection = settings


def test_legacy_owner_keeps_writable_settings():
    class Legacy(BaseConnection):
        def _get_client(self):
            return self.service_connection

    initial = Settings(options={})
    replacement = Settings(options={"new": True})
    owner = Legacy(initial)
    assert owner.service_connection is initial
    owner.service_connection = replacement
    assert owner.client is replacement


@pytest.mark.parametrize("connector", ["databricks", "unitycatalog"])
@pytest.mark.parametrize("fail", [False, True])
def test_direct_sql_builder_keeps_configured_arguments_on_success_and_failure(monkeypatch, connector, fail):
    from importlib import import_module

    module = import_module(f"metadata.ingestion.source.database.{connector}.connection")
    config_class = getattr(
        module, "DatabricksConnectionConfig" if connector == "databricks" else "UnityCatalogConnectionConfig"
    )
    settings = config_class(
        authType={"token": "configured-token"},
        hostPort="workspace.example",
        httpPath="/warehouse/analytics",
        connectionArguments={"nested": {"original": True}},
    )
    observed = []

    def build(connection, **kwargs):
        observed.append(connection)
        connection.connectionArguments.root["nested"]["driver"] = True
        if fail:
            raise RuntimeError("driver construction failed")
        return connection.connectionArguments.root

    monkeypatch.setattr(module, "get_auth_config", lambda config: {"access_token": "fresh"})
    monkeypatch.setattr(module, "create_generic_db_connection", build)
    builder = module.get_connection if connector == "databricks" else module.get_sqlalchemy_connection
    if fail:
        with pytest.raises(RuntimeError, match="driver construction failed"):
            builder(settings)
    else:
        result = builder(settings)
        assert result["http_path"] == "/warehouse/analytics"
        assert result["access_token"] == "fresh"
    assert observed[0].connectionArguments.root["user_agent_entry"]
    assert settings.connectionArguments.root == {"nested": {"original": True}}


@pytest.mark.parametrize(
    ("verify", "expected"),
    [
        ("/etc/ssl/presto-ca.pem", {"timeout": 30, "verify": "/etc/ssl/presto-ca.pem"}),
        # An empty value would make requests skip certificate checks, so it must not be forwarded.
        ("", {"timeout": 30}),
        (None, {"timeout": 30}),
    ],
)
def test_presto_merges_requests_options_and_never_forwards_empty_verify(monkeypatch, verify, expected):
    from types import SimpleNamespace

    from metadata.ingestion.source.database.presto import connection as module

    settings = module.PrestoConnectionConfig(
        hostPort="presto.example:8080",
        username="user",
        verify=verify,
        connectionArguments={"requests_kwargs": {"timeout": 30}},
    )
    monkeypatch.setattr(
        module,
        "create_generic_db_connection",
        lambda connection, **kwargs: SimpleNamespace(
            connectionArguments=connection.connectionArguments, dispose=lambda: None
        ),
    )
    built = module.PrestoConnection(settings).client
    assert built.connectionArguments.root["requests_kwargs"] == expected
    assert settings.connectionArguments.root == {"requests_kwargs": {"timeout": 30}}


def test_shared_sql_resolves_before_url_and_preserves_live_arguments(monkeypatch):
    from types import SimpleNamespace

    from metadata.generated.schema.entity.services.connections.database.postgresConnection import PostgresConnection
    from metadata.ingestion.connections import builders, secrets

    session = LiveSession()
    settings = PostgresConnection(
        hostPort="postgres.example:5432",
        username="user",
        database="catalog",
        connectionOptions={"token": "reference"},
        connectionArguments={"session": session},
    )
    monkeypatch.setattr(secrets, "CustomSecretStr", lambda value: SimpleNamespace(get_secret_value=lambda: "resolved"))
    observed = []

    def create_engine(url, connect_args, **kwargs):
        observed.append((url, connect_args))
        return SimpleNamespace(dialect=SimpleNamespace(get_isolation_level_values=lambda _: []))

    monkeypatch.setattr(builders, "create_engine", create_engine)
    monkeypatch.setattr(builders, "attach_query_tracker", lambda engine: None)
    monkeypatch.setattr(builders, "listen", lambda *args, **kwargs: None)
    builders.create_generic_db_connection(
        settings, lambda config: config.connectionOptions.root["token"], builders.get_connection_args_common
    )
    assert observed[0][0] == "resolved"
    assert observed[0][1]["session"] is session
    assert settings.connectionOptions.root == {"token": "reference"}


@pytest.mark.parametrize("kind", ["mongodb", "kafka"])
def test_ssl_preserves_explicit_paths_without_generated_replacements(kind):
    from metadata.utils.ssl_manager import SSLManager

    if kind == "mongodb":
        from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import MongoDBConnection

        settings = MongoDBConnection(
            hostPort="mongo.example:27017",
            connectionOptions={"tlsCAFile": "/user/ca", "tlsCertificateKeyFile": "/user/key"},
        )
        prepared = SSLManager().setup_ssl(settings)
        assert prepared.connectionOptions.root["tlsCAFile"] == "/user/ca"
        assert prepared.connectionOptions.root["tlsCertificateKeyFile"] == "/user/key"
        assert "tls" not in settings.connectionOptions.root
    else:
        from metadata.generated.schema.entity.services.connections.messaging.kafkaConnection import KafkaConnection

        settings = KafkaConnection(
            bootstrapServers="kafka.example:9093",
            consumerConfig={"ssl.ca.location": "/user/ca"},
            consumerConfigSSL={"caCertificate": None},
        )
        prepared = SSLManager().setup_ssl(settings)
        assert getattr(prepared.consumerConfig, "ssl.ca.location") == "/user/ca"
        assert getattr(settings.consumerConfig, "ssl.ca.location") == "/user/ca"
    assert prepared is not settings


def test_legacy_dispatch_copies_settings_and_preserves_client_metadata_and_return(monkeypatch):
    from metadata.ingestion.source import connections

    configured = Settings(options={"nested": []})
    client, metadata = object(), object()
    calls = []

    def legacy(metadata, client, service_connection, automation_workflow=None, timeout_seconds=None):
        service_connection.options["nested"].append("driver")
        calls.append((metadata, client, automation_workflow, timeout_seconds))
        return "result"

    monkeypatch.setattr(connections, "_get_connection_class_from_spec", lambda config: None)
    monkeypatch.setattr(connections, "import_connection_fn", lambda **kwargs: legacy)
    test = connections.get_test_connection_fn(configured)
    assert test(metadata, client, configured, "workflow", timeout_seconds=7) == "result"
    assert test(metadata=metadata, client=client, service_connection=configured) == "result"
    assert configured.options == {"nested": []}
    assert calls == [(metadata, client, "workflow", 7), (metadata, client, None, None)]


def test_failed_build_cleans_registered_resource_then_retries_from_configured_settings():
    events = []

    class FailingConnection(Connection):
        def _get_client_from_settings(self, settings):
            self._on_close(lambda: events.append("closed"))
            settings.options["nested"].append("attempt")
            if len(events) == 0:
                raise RuntimeError("failed")
            return settings

    owner = FailingConnection(Settings(options={"nested": []}))
    with pytest.raises(RuntimeError, match="failed"):
        _ = owner.client
    assert events == ["closed"]
    assert owner.client.options["nested"] == ["attempt"]
    owner.close()
    assert events == ["closed", "closed"]


def test_trino_azure_token_reaches_url_and_auth_on_each_rebuild(monkeypatch):
    from types import SimpleNamespace

    from metadata.ingestion.source.database.trino import connection as module

    settings = module.TrinoConnectionConfig(
        hostPort="trino.example:443",
        username="user",
        authType={"azureConfig": {"clientId": "client", "clientSecret": "secret", "tenantId": "tenant"}},
    )
    tokens = iter(["token-one", "token-two"])
    monkeypatch.setattr(module, "get_azure_access_token", lambda config: next(tokens))
    monkeypatch.setattr(module, "JWTAuthentication", lambda token: ("jwt", token))
    built = []

    def build(connection, **kwargs):
        built.append(connection)
        return SimpleNamespace(dispose=lambda: None)

    monkeypatch.setattr(module, "create_generic_db_connection", build)
    owner = module.TrinoConnection(settings)
    _ = owner.client
    owner.close()
    _ = owner.client
    assert [item.connectionOptions.root["access_token"] for item in built] == ["token-one", "token-two"]
    assert [item.connectionArguments.root["auth"] for item in built] == [("jwt", "token-one"), ("jwt", "token-two")]
    assert settings.connectionOptions is None
    assert settings.connectionArguments is None


def test_failed_ssl_client_build_removes_owned_files(monkeypatch):
    from pathlib import Path

    from pydantic import SecretStr

    from metadata.generated.schema.entity.services.connections.database.mysqlConnection import MysqlConnection
    from metadata.utils import ssl_manager as module

    manager = module.SSLManager(ca=SecretStr("certificate"))
    path = Path(manager.ca_file_path)
    monkeypatch.setattr(module, "check_ssl_and_init", lambda config: manager)

    def fail(config):
        assert path.exists()
        raise RuntimeError("client failed")

    monkeypatch.setattr(module, "get_connection", fail)
    settings = MysqlConnection(
        username="user", hostPort="mysql.example:3306", sslConfig={"caCertificate": "certificate"}
    )
    try:
        with pytest.raises(RuntimeError, match="client failed"):
            module.get_ssl_connection(settings)
        assert not path.exists()
        assert settings.connectionArguments is None
    finally:
        manager.cleanup_temp_files()


@pytest.mark.parametrize("cleanup_fails", [False, True])
def test_ssl_manager_rolls_back_partial_kafka_acquisition_preserving_write_error(
    monkeypatch, tmp_path, caplog, cleanup_fails
):
    from pathlib import Path

    from metadata.generated.schema.entity.services.connections.messaging.kafkaConnection import KafkaConnection
    from metadata.utils import ssl_manager as module

    user_path = tmp_path / "user-ca.pem"
    user_path.write_text("user-owned")
    settings = KafkaConnection(
        bootstrapServers="kafka.example:9093",
        consumerConfig={"ssl.ca.location": str(user_path)},
        consumerConfigSSL={"caCertificate": "first-ca", "sslCertificate": "later-cert"},
    )
    write = module.write_secret_temp_file
    remove = module.remove_secret_temp_file
    created = []
    removals = []
    failure = OSError("later write failed: private-certificate-marker")

    def write_then_fail(content):
        if created:
            raise failure
        path = write(content)
        created.append(path)
        return path

    monkeypatch.setattr(module, "write_secret_temp_file", write_then_fail)

    def remove_or_fail(path):
        removals.append(Path(path))
        if cleanup_fails:
            raise OSError("cleanup failed: private-cleanup-marker")
        return remove(path)

    monkeypatch.setattr(module, "remove_secret_temp_file", remove_or_fail)

    try:
        with pytest.raises(OSError) as raised:
            module.check_ssl_and_init(settings)
        assert raised.value is failure
        assert len(created) == 1
        assert removals == created
        if not cleanup_fails:
            assert not Path(created[0]).exists()
        assert user_path.read_text() == "user-owned"
        assert getattr(settings.consumerConfig, "ssl.ca.location") == str(user_path)
        if cleanup_fails:
            assert "Failed to remove SSL files after manager initialization failed" in caplog.text
        assert "private-certificate-marker" not in caplog.text
        assert "private-cleanup-marker" not in caplog.text
    finally:
        for path in created:
            Path(path).unlink(missing_ok=True)
