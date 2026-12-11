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

"""Regressions for isolated retry and source-discovery handoffs."""

import pytest

from metadata.generated.schema.metadataIngestion.workflow import Source
from metadata.utils.helpers import retry_with_docker_host, with_docker_host


def source(host):
    return Source.model_validate(
        {
            "type": "postgres",
            "serviceName": "test",
            "serviceConnection": {"config": {"type": "Postgres", "username": "test", "database": "", "hostPort": host}},
            "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
        }
    )


def test_retry_preserves_returns_and_uses_each_invocation():
    seen = []

    @retry_with_docker_host()
    def connect(config):
        host = config.serviceConnection.root.config.hostPort
        seen.append(host)
        if "localhost" in host:
            raise RuntimeError("unreachable")
        return host

    first = source("localhost:5432")
    second = source("other:5432")
    assert connect(first) == "host.docker.internal:5432"
    assert connect(config=second) == "other:5432"
    assert first.serviceConnection.root.config.hostPort == "localhost:5432"
    assert seen == ["localhost:5432", "host.docker.internal:5432", "other:5432"]


def test_failed_fallback_keeps_configured_host():
    configured = source("localhost:5432")

    @retry_with_docker_host()
    def connect(config):
        raise RuntimeError(config.serviceConnection.root.config.hostPort)

    with pytest.raises(RuntimeError, match=r"host\.docker\.internal"):
        connect(configured)
    assert configured.serviceConnection.root.config.hostPort == "localhost:5432"


def test_docker_host_copy_retains_nested_driver_options():
    configured = source("localhost:5432").serviceConnection.root.config
    working = with_docker_host(configured)
    assert working.hostPort == "host.docker.internal:5432"
    assert configured.hostPort == "localhost:5432"


@pytest.mark.parametrize("close_early", [False, True])
def test_discovery_uses_prepared_settings_and_disposes_attempts(monkeypatch, close_early):
    from contextlib import contextmanager
    from pathlib import Path

    from metadata.ingestion.source.database import query_parser_source
    from metadata.ingestion.source.database.postgres.query_parser import PostgresQueryParserSource

    engines = []

    class Engine:
        def __init__(self, settings):
            self.database = settings.database
            self.arguments = settings.connectionArguments.root
            self.closed = False

        @contextmanager
        def connect(self):
            yield self

        def execute(self, _):
            return self

        def all(self):
            return [("one",), ("two",)]

        def dispose(self):
            self.closed = True

    def build(settings):
        engine = Engine(settings)
        engines.append(engine)
        return engine

    class Probe(PostgresQueryParserSource):
        def _iter(self):
            yield from self.get_table_query()

        def test_connection(self):
            pass

        def process_table_query(self):
            assert Path(self.engine.arguments["sslrootcert"]).is_file()
            assert self.engine.arguments["sslmode"] == "verify-full"
            yield self.engine.database

    data = source("server:5432").model_dump()
    data["sourceConfig"] = {"config": {"type": "DatabaseUsage"}}
    data["serviceConnection"]["config"].update(
        {
            "sslMode": "verify-full",
            "sslConfig": {"caCertificate": "ca-content", "sslCertificate": "cert-content", "sslKey": "key-content"},
        }
    )
    configured = Source.model_validate(data)
    monkeypatch.setattr(query_parser_source, "get_connection", build)
    probe = Probe(configured, None)
    root_engine = probe.engine
    paths = [root_engine.arguments[key] for key in ("sslrootcert", "sslcert", "sslkey")]
    results = probe.get_table_query()
    if close_early:
        assert next(results) == "one"
        results.close()
    else:
        assert list(results) == ["one", "two"]
        assert list(probe.get_table_query()) == ["one", "two"]
    assert probe.engine is root_engine
    assert all(engine.closed for engine in engines[1:])
    assert all(Path(path).is_file() for path in paths)
    assert configured.serviceConnection.root.config.database == ""
    assert configured.serviceConnection.root.config.sslConfig.root.caCertificate.get_secret_value() == "ca-content"
    probe.close()
    assert root_engine.closed
    assert all(not Path(path).exists() for path in paths)


def test_sampler_uses_inline_tls_for_both_driver_paths(monkeypatch):
    import hashlib
    from pathlib import Path
    from unittest.mock import MagicMock

    from metadata.generated.schema.entity.services.connections.messaging.kafkaConnection import KafkaConnection
    from metadata.generated.schema.type.basic import FullyQualifiedEntityName
    from metadata.ingestion.source.messaging.kafka import connection as driver
    from metadata.sampler.messaging.kafka import sampler as sampler_module

    configured = KafkaConnection.model_validate(
        {
            "bootstrapServers": "broker:9093",
            "securityProtocol": "SASL_SSL",
            "saslUsername": "user",
            "saslPassword": "password",
            "schemaRegistryURL": "https://registry:8081",
            "consumerConfig": {
                "group.id": "custom",
                "auto.offset.reset": "latest",
                "enable.auto.commit": True,
                "session.timeout.ms": 20000,
            },
            "consumerConfigSSL": {"caCertificate": "ca", "sslCertificate": "cert", "sslKey": "key"},
            "schemaRegistrySSL": {"caCertificate": "registry-ca"},
        }
    )
    registry_configs = []
    consumer_configs = []
    monkeypatch.setattr(driver, "AdminClient", lambda config: object())
    monkeypatch.setattr(driver, "SchemaRegistryClient", lambda config: registry_configs.append(config) or object())
    consumer = MagicMock()
    consumer.poll.return_value.error.return_value = None
    consumer.poll.return_value.value.return_value = b'{"x": 1}'
    monkeypatch.setattr(sampler_module, "Consumer", lambda config: consumer_configs.append(config) or consumer)
    entity = MagicMock(fullyQualifiedName=FullyQualifiedEntityName("svc.topic"))
    sampler = sampler_module.KafkaSampler(configured, MagicMock(), entity)
    sampler.get_client()
    assert sampler._fetch_messages(1) == [{"x": 1}]
    actual = consumer_configs[0]
    expected_group = "openmetadata-auto-classification-" + hashlib.sha256(b"svc.topic").hexdigest()[:16]
    assert actual["group.id"] == expected_group
    assert actual["auto.offset.reset"] == "latest"
    assert actual["enable.auto.commit"] is False
    assert actual["session.timeout.ms"] == 20000
    configured_options = configured.consumerConfig.model_dump(by_alias=True)
    assert configured_options["group.id"] == "custom"
    assert configured_options["enable.auto.commit"] is True
    assert actual["sasl.username"] == "user"
    assert actual["sasl.password"] == "password"
    paths = [actual[key] for key in ("ssl.ca.location", "ssl.certificate.location", "ssl.key.location")]
    paths.append(registry_configs[0]["ssl.ca.location"])
    assert all(Path(path).is_file() for path in paths)
    consumer.close.assert_called_once()
    assert configured_options.get("ssl.ca.location") is None
    sampler.close()
    sampler.close()
    assert all(not Path(path).exists() for path in paths)


def test_retry_constructor_retains_effective_config_and_borrowed_client():
    client = object()
    configured = source("localhost:5432")

    class Consumer:
        @retry_with_docker_host()
        def __init__(self, config, borrowed):
            self.config = config
            self.borrowed = borrowed
            if "localhost" in config.serviceConnection.root.config.hostPort:
                raise RuntimeError("unreachable")

    consumer = Consumer(configured, borrowed=client)
    assert consumer.config.serviceConnection.root.config.hostPort == "host.docker.internal:5432"
    assert consumer.borrowed is client
    assert configured.serviceConnection.root.config.hostPort == "localhost:5432"


def test_profiler_returns_effective_host_with_original_certificate_content(monkeypatch):
    from pathlib import Path
    from unittest.mock import MagicMock

    from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
    from metadata.workflow import profiler

    configured_source = source("localhost:5432").model_dump()
    configured_source["serviceConnection"]["config"].update(
        {
            "sslMode": "verify-full",
            "sslConfig": {"caCertificate": "certificate-content"},
        }
    )
    config = OpenMetadataWorkflowConfig.model_validate(
        {
            "source": configured_source,
            "workflowConfig": {
                "openMetadataServerConfig": {
                    "hostPort": "http://metadata:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {"jwtToken": "test"},
                }
            },
        }
    )
    calls = []
    paths = []

    def test_connection(metadata, client, settings):
        calls.append(settings.hostPort)
        path = settings.connectionArguments.root["sslrootcert"]
        assert Path(path).is_file()
        paths.append(path)
        if "localhost" in settings.hostPort:
            raise RuntimeError("unreachable")

    monkeypatch.setattr(profiler, "test_connection_common", test_connection)
    workflow = object.__new__(profiler.ProfilerWorkflow)
    workflow.config = config
    workflow.metadata = MagicMock()
    working = workflow.test_connection()
    assert calls == ["localhost:5432", "host.docker.internal:5432"]
    assert config.source.serviceConnection.root.config.hostPort == "localhost:5432"
    assert working.source.serviceConnection.root.config.hostPort == "host.docker.internal:5432"
    assert (
        working.source.serviceConnection.root.config.sslConfig.root.caCertificate.get_secret_value()
        == "certificate-content"
    )
    assert not working.source.serviceConnection.root.config.connectionArguments
    assert all(not Path(path).exists() for path in paths)


def test_kafka_source_hands_prepared_settings_to_registered_owner(monkeypatch):
    from pathlib import Path
    from unittest.mock import MagicMock

    from metadata.ingestion.source.messaging.kafka import connection as driver
    from metadata.ingestion.source.messaging.kafka.metadata import KafkaSource
    from metadata.ingestion.source.messaging.messaging_service import MessagingServiceSource

    configured = Source.model_validate(
        {
            "type": "kafka",
            "serviceName": "test",
            "serviceConnection": {
                "config": {
                    "type": "Kafka",
                    "bootstrapServers": "broker:9093",
                    "securityProtocol": "SSL",
                    "consumerConfigSSL": {"caCertificate": "certificate-content"},
                }
            },
            "sourceConfig": {"config": {"type": "MessagingMetadata"}},
        }
    )
    settings_seen = []
    client = MagicMock()

    def build(settings):
        settings_seen.append(settings)
        return client

    monkeypatch.setattr(driver, "get_connection", build)
    monkeypatch.setattr(MessagingServiceSource, "test_connection", lambda self: None)
    source_instance = KafkaSource(configured, MagicMock())
    assert isinstance(source_instance._connection, driver.KafkaConnection)
    actual = settings_seen[0].consumerConfig.model_dump(by_alias=True)
    path = actual["ssl.ca.location"]
    assert Path(path).is_file()
    assert (
        configured.serviceConnection.root.config.consumerConfig.model_dump(by_alias=True).get("ssl.ca.location") is None
    )
    source_instance.close()
    assert not Path(path).exists()


@pytest.mark.parametrize("classification", [False, True])
def test_workflow_factories_receive_effective_config(monkeypatch, classification):
    from unittest.mock import MagicMock

    from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
    from metadata.workflow import classification as classification_module
    from metadata.workflow import profiler

    data = source("localhost:5432").model_dump()
    data["sourceConfig"] = {"config": {"type": "AutoClassification" if classification else "Profiler"}}
    configured = OpenMetadataWorkflowConfig.model_validate(
        {
            "source": data,
            "workflowConfig": {
                "openMetadataServerConfig": {
                    "hostPort": "http://metadata:8585/api",
                    "authProvider": "openmetadata",
                    "securityConfig": {"jwtToken": "test"},
                }
            },
        }
    )
    captured = []

    class SourceFactory:
        @classmethod
        def create(cls, config, metadata):
            captured.append(config)
            return object()

    workflow_class = classification_module.AutoClassificationWorkflow if classification else profiler.ProfilerWorkflow

    class Probe(workflow_class):
        def _get_source_class(self):
            return SourceFactory

        def _get_sink(self):
            return object()

    def build(config, metadata):
        captured.append(config)
        return object()

    def test_connection(metadata, client, connection):
        if "localhost" in connection.hostPort:
            raise RuntimeError("unreachable")

    monkeypatch.setattr(profiler, "test_connection_common", test_connection)
    if classification:
        monkeypatch.setattr(classification_module.SamplerProcessor, "create", build)
        monkeypatch.setattr(
            classification_module,
            "create_pii_processor",
            lambda metadata, config, **kwargs: build(config.model_dump(), metadata),
        )
    else:
        monkeypatch.setattr(profiler.ProfilerProcessor, "create", build)
    workflow = object.__new__(Probe)
    workflow.config = configured
    workflow.metadata = MagicMock()
    workflow.set_steps()
    assert len(captured) == (3 if classification else 2)
    assert all(
        config["source"]["serviceConnection"]["config"]["hostPort"] == "host.docker.internal:5432"
        for config in captured
    )
    assert configured.source.serviceConnection.root.config.hostPort == "localhost:5432"


def test_sql_source_retains_prepared_tls_across_registered_owner_rebuilds(monkeypatch):
    from pathlib import Path
    from unittest.mock import MagicMock

    from metadata.ingestion.source.database.common_db_source import CommonDbSourceService
    from metadata.ingestion.source.database.postgres import connection as driver
    from metadata.ingestion.source.database.postgres.metadata import PostgresSource

    data = source("server:5432").model_dump()
    data["serviceConnection"]["config"].update(
        {
            "sslMode": "verify-full",
            "sslConfig": {"caCertificate": "ca", "sslCertificate": "cert", "sslKey": "key"},
        }
    )
    configured = Source.model_validate(data)
    seen = []

    def build(strategy):
        seen.append(strategy._connection)
        return MagicMock()

    monkeypatch.setattr(driver.BasicAuthStrategy, "build", build)
    monkeypatch.setattr(CommonDbSourceService, "test_connection", lambda self: None)
    instance = PostgresSource(configured, MagicMock())
    assert isinstance(instance._connection, driver.PostgresConnection)
    instance.set_inspector("other")
    assert [settings.database for settings in seen] == ["", "other"]
    paths = [seen[0].connectionArguments.root[key] for key in ("sslrootcert", "sslcert", "sslkey")]
    assert all(Path(path).is_file() for path in paths)
    assert seen[1].connectionArguments.root == seen[0].connectionArguments.root
    assert configured.serviceConnection.root.config.database == ""
    instance.close()
    assert all(not Path(path).exists() for path in paths)


def test_nosql_source_retains_tls_until_registered_client_closes(monkeypatch):
    from pathlib import Path
    from unittest.mock import MagicMock

    from metadata.ingestion.source.database.common_nosql_source import CommonNoSQLSource
    from metadata.ingestion.source.database.mongodb import connection as driver
    from metadata.ingestion.source.database.mongodb.metadata import MongodbSource

    configured = Source.model_validate(
        {
            "type": "mongodb",
            "serviceName": "test",
            "serviceConnection": {
                "config": {
                    "type": "MongoDB",
                    "hostPort": "server:27017",
                    "sslConfig": {"caCertificate": "ca"},
                }
            },
            "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
        }
    )
    arguments = []
    client = MagicMock()

    def build(url, **kwargs):
        arguments.append(kwargs)
        return client

    monkeypatch.setattr(driver, "MongoClient", build)
    monkeypatch.setattr(CommonNoSQLSource, "test_connection", lambda self: None)
    instance = MongodbSource(configured, MagicMock())
    assert isinstance(instance._connection, driver.MongoDBConnection)
    path = arguments[0]["tlsCAFile"]
    assert Path(path).is_file()
    client.close.side_effect = lambda: Path(path).is_file() or pytest.fail("TLS released before client")
    instance.close()
    client.close.assert_called_once()
    assert not Path(path).exists()


@pytest.mark.parametrize("fallback_fails", [False, True])
def test_automation_cleans_tls_without_mutating_request(monkeypatch, fallback_fails):
    from pathlib import Path
    from unittest.mock import MagicMock

    from metadata.automations import runner
    from metadata.generated.schema.entity.automations.testServiceConnection import TestServiceConnectionRequest

    data = source("localhost:5432").model_dump()["serviceConnection"]
    data["config"].update({"sslMode": "verify-full", "sslConfig": {"caCertificate": "ca"}})
    request = TestServiceConnectionRequest.model_validate({"connection": data})
    hosts = []
    paths = []
    metadata = MagicMock()
    automation = MagicMock()

    def test_connection(actual_metadata, settings, automation_workflow=None):
        assert actual_metadata is metadata
        hosts.append(settings.hostPort)
        path = settings.connectionArguments.root["sslrootcert"]
        paths.append(path)
        assert Path(path).is_file()
        if "localhost" in settings.hostPort or fallback_fails:
            raise RuntimeError("unreachable")
        assert automation_workflow is automation

    monkeypatch.setattr(runner, "_test_connection", test_connection)
    if fallback_fails:
        with pytest.raises(RuntimeError, match="unreachable"):
            runner.run_workflow(request, automation, metadata)
    else:
        runner.run_workflow(request, automation, metadata)
    assert hosts == ["localhost:5432", "host.docker.internal:5432"]
    assert request.connection.config.hostPort == "localhost:5432"
    assert request.connection.config.sslConfig.root.caCertificate.get_secret_value() == "ca"
    assert all(not Path(path).exists() for path in paths)


def test_sampler_preserves_explicit_protocol_with_top_level_sasl_credentials():
    from unittest.mock import MagicMock

    from metadata.generated.schema.entity.services.connections.messaging.kafkaConnection import KafkaConnection
    from metadata.sampler.messaging.kafka.sampler import KafkaSampler

    settings = KafkaConnection.model_validate(
        {
            "bootstrapServers": "broker:9093",
            "saslUsername": "user",
            "saslPassword": "password",
            "consumerConfig": {"security.protocol": "SASL_SSL", "enable.ssl.certificate.verification": False},
        }
    )
    sampler = KafkaSampler(settings, MagicMock(), MagicMock(fullyQualifiedName=None))
    actual = sampler._build_consumer_config()
    assert actual["security.protocol"] == "SASL_SSL"
    assert actual["enable.ssl.certificate.verification"] is False
    assert actual["sasl.username"] == "user"


@pytest.mark.parametrize("has_dispose", [False, True])
def test_query_parser_close_tolerates_non_sqlalchemy_engine(has_dispose):
    """Sources built with get_engine=False may keep a REST or S3 client as ``engine``."""
    from metadata.ingestion.source.database.query_parser_source import QueryParserSource

    class Probe(QueryParserSource):
        def get_table_query(self):
            yield from ()

        def prepare(self):
            pass

        def _iter(self):
            yield from ()

        @classmethod
        def create(cls, config_dict, metadata, pipeline_name=None):
            raise NotImplementedError

    class Client:
        disposed = False

    client = Client()
    if has_dispose:
        client.dispose = lambda: setattr(client, "disposed", True)

    data = source("server:5432").model_dump()
    data["sourceConfig"] = {"config": {"type": "DatabaseUsage"}}
    probe = Probe(Source.model_validate(data), None, get_engine=False)
    probe.engine = client

    probe.close()

    assert probe.engine is None
    assert client.disposed is has_dispose
    probe.close()
