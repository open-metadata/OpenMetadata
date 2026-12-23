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
"""Unit tests for the MongoDB BaseConnection wiring.

MongoDB is the first non-Engine connector: its client is a ``pymongo.MongoClient``
rather than a SQLAlchemy ``Engine``, so ``BaseConnection``'s client type is
``MongoClient`` and ``test_connection`` drives pymongo calls directly.
"""

import json
from pathlib import Path
from unittest.mock import MagicMock, patch

import pytest
from pymongo.errors import OperationFailure

from metadata.core.connections.lifetime import Borrowed
from metadata.core.connections.test_connection import collect_checks
from metadata.core.connections.test_connection.check import CheckError
from metadata.core.connections.test_connection.scope import ProbeScope
from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import (
    MongoDBConnection as MongoDBConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import (
    MongoDBScheme,
)
from metadata.generated.schema.entity.services.connections.testConnectionDefinition import (
    TestConnectionDefinition,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import StatusType
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseServiceMetadataPipeline,
)
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.source.database.mongodb.connection import (
    MAX_DATABASES_TO_PROBE,
    MAX_DATABASES_TO_SCAN,
    MONGODB_ERRORS,
    MongoDBChecks,
    MongoDBConnection,
)

CONNECTION_MODULE = "metadata.ingestion.source.database.mongodb.connection"

_SEED = (
    Path(__file__).parents[6]
    / "openmetadata-service/src/main/resources/json/data"
    / "testConnections/database/mongodb.json"
)


def _config(**kwargs) -> MongoDBConnectionConfig:
    base = {
        "scheme": MongoDBScheme.mongodb,
        "username": "user",
        "password": "pass",
        "hostPort": "localhost:27017",
    }
    base.update(kwargs)
    return MongoDBConnectionConfig(**base)


def test_mongodb_connection_is_base_connection():
    assert issubclass(MongoDBConnection, BaseConnection)


def test_get_client_builds_a_mongo_client_from_the_url():
    with patch(f"{CONNECTION_MODULE}.MongoClient") as mock_mongo:
        client = MongoDBConnection(_config()).client
    args, kwargs = mock_mongo.call_args
    assert args[0].startswith("mongodb://")
    assert kwargs == {}
    assert client is mock_mongo.return_value


def test_get_client_passes_connection_options_as_kwargs():
    config = _config(connectionOptions={"serverSelectionTimeoutMS": "5000"})
    with patch(f"{CONNECTION_MODULE}.MongoClient") as mock_mongo:
        _ = MongoDBConnection(config).client
    assert mock_mongo.call_args.kwargs["serverSelectionTimeoutMS"] == "5000"


def test_close_releases_the_mongo_client_pool():
    with patch(f"{CONNECTION_MODULE}.MongoClient") as mock_mongo:
        connection = MongoDBConnection(_config())
        _ = connection.client
        connection.close()
    mock_mongo.return_value.close.assert_called_once_with()


def _client(databases: dict[str, list[str]], denied: frozenset[str] = frozenset()) -> MagicMock:
    """A MongoClient listing ``databases`` in order; ``denied`` ones refuse listCollections."""
    client = MagicMock()
    client.list_database_names.return_value = list(databases)

    def database(name: str) -> MagicMock:
        handle = MagicMock()
        if name in denied:
            handle.list_collection_names.side_effect = OperationFailure("not authorized", code=13)
        else:
            handle.list_collection_names.return_value = databases.get(name, [])
        return handle

    client.get_database.side_effect = database
    return client


def _checks(client: MagicMock, scope: ProbeScope | None = None, **config) -> MongoDBChecks:
    return MongoDBChecks(client=Borrowed.of(client), connection=_config(**config), scope=scope or ProbeScope())


def _probed(client: MagicMock) -> list[str]:
    return [call.args[0] for call in client.get_database.call_args_list]


def test_mongodb_checks_match_definition_seed():
    definition_steps = {step["name"] for step in json.loads(_SEED.read_text())["steps"]}
    assert set(collect_checks(_checks(MagicMock()))) == definition_steps


def test_get_collections_skips_a_database_the_filter_excludes():
    # open-metadata/OpenMetadata#28142: admin is listed first, excluded, and the user may not read it.
    client = _client({"admin": [], "sales": ["orders"]}, denied=frozenset({"admin"}))
    scope = ProbeScope(schema=FilterPattern(includes=["^sales$"]))

    evidence = _checks(client, scope).get_collections()

    assert evidence.summary == "1 collection in database 'sales'"
    assert _probed(client) == ["sales"]


def test_get_collections_probes_user_databases_before_mongodbs_own():
    client = _client({"admin": ["system.users"], "config": [], "local": [], "sales": ["orders"]})

    evidence = _checks(client).get_collections()

    assert evidence.summary == "1 collection in database 'sales'"
    assert _probed(client) == ["sales"]


def test_get_collections_moves_past_a_database_the_user_may_not_read():
    client = _client({"hr": ["staff"], "sales": ["orders"]}, denied=frozenset({"hr"}))

    evidence = _checks(client).get_collections()

    assert evidence.command == "listCollections (sales)"
    assert _probed(client) == ["hr", "sales"]


def test_get_collections_fails_when_every_probed_database_refuses():
    client = _client({"hr": ["staff"], "sales": ["orders"]}, denied=frozenset({"hr", "sales"}))

    with pytest.raises(CheckError) as failure:
        _checks(client).get_collections()

    assert failure.value.evidence.command == "listCollections (sales)"
    assert MONGODB_ERRORS.classify(failure.value.cause).title == "Not authorized"


def test_get_collections_fails_on_a_server_error_that_is_not_a_refusal():
    client = _client({"sales": ["orders"]})
    client.get_database.side_effect = lambda _: MagicMock(
        list_collection_names=MagicMock(side_effect=OperationFailure("interrupted", code=11601))
    )

    with pytest.raises(CheckError):
        _checks(client).get_collections()


def test_get_collections_probes_the_configured_database_without_listing():
    client = _client({"sales": ["orders"]})

    evidence = _checks(client, databaseSchema="sales").get_collections()

    assert evidence.summary == "1 collection in database 'sales'"
    client.list_database_names.assert_not_called()


def test_get_collections_fails_when_the_configured_database_refuses():
    client = _client({"sales": ["orders"]}, denied=frozenset({"sales"}))

    with pytest.raises(CheckError):
        _checks(client, databaseSchema="sales").get_collections()


def test_get_collections_warns_when_the_filter_excludes_the_configured_database():
    client = _client({"sales": ["orders"]})
    scope = ProbeScope(schema=FilterPattern(excludes=["^sales$"]))

    evidence = _checks(client, scope, databaseSchema="sales").get_collections()

    assert evidence.caveat.title == "Filters keep no database"
    client.get_database.assert_not_called()


def test_get_collections_warns_when_the_filter_keeps_nothing():
    client = _client({"hr": ["staff"]})
    scope = ProbeScope(schema=FilterPattern(includes=["^sales$"]))

    evidence = _checks(client, scope).get_collections()

    assert evidence.caveat.title == "Filters keep no database"


def test_get_collections_warns_when_kept_databases_are_empty():
    client = _client({"sales": [], "hr": []})

    evidence = _checks(client).get_collections()

    assert evidence.caveat.title == "No collections visible"


def test_get_collections_stops_after_the_probe_cap():
    databases = {f"db_{i:02d}": [] for i in range(MAX_DATABASES_TO_PROBE + 5)}
    client = _client(databases)

    _checks(client).get_collections()

    assert len(_probed(client)) == MAX_DATABASES_TO_PROBE


def test_get_collections_says_the_probe_stopped_when_the_scan_limit_hides_a_kept_database():
    databases = {f"db_{i:04d}": [] for i in range(MAX_DATABASES_TO_SCAN)} | {"sales": ["orders"]}
    client = _client(databases)
    scope = ProbeScope(schema=FilterPattern(includes=["^sales$"]))

    evidence = _checks(client, scope).get_collections()

    assert evidence.caveat.title == "Database probe stopped early"
    assert "one the filters keep" in evidence.caveat.remediation
    client.get_database.assert_not_called()


def test_get_collections_matches_fully_qualified_names_with_use_fqn_for_filtering():
    pipeline = DatabaseServiceMetadataPipeline(
        useFqnForFiltering=True, schemaFilterPattern=FilterPattern(includes=[r"^svc\.default\.sales$"])
    )
    client = _client({"admin": [], "sales": ["orders"]}, denied=frozenset({"admin"}))

    evidence = _checks(client, ProbeScope.of_pipeline(pipeline, "svc")).get_collections()

    assert evidence.summary == "1 collection in database 'sales'"


def test_get_databases_does_not_list_when_a_database_is_configured():
    client = _client({"sales": ["orders"]})

    evidence = _checks(client, databaseSchema="sales").get_databases()

    assert evidence.summary == "configured database 'sales'"
    client.list_database_names.assert_not_called()


def test_checks_probe_with_the_scope_the_ingestion_run_set():
    connection = MongoDBConnection(_config())
    scope = ProbeScope(schema=FilterPattern(includes=["^sales$"]))
    connection.scope_to(scope)

    assert connection.checks()._scope == scope


def test_checks_use_the_connection_filters_for_a_standalone_test():
    config = _config(schemaFilterPattern=FilterPattern(includes=["^sales$"]))

    assert MongoDBConnection(config).checks()._scope == ProbeScope(schema=config.schemaFilterPattern)


def test_error_pack_classifies_bad_credentials():
    assert MONGODB_ERRORS.classify(OperationFailure("auth failed", code=18)).title == "Authentication failed"


def test_test_connection_passes_when_the_filter_excludes_a_database_the_user_may_not_read():
    """open-metadata/OpenMetadata#28142, end to end through test_connection."""
    metadata = MagicMock()
    metadata.get_by_name.return_value = TestConnectionDefinition.model_validate(json.loads(_SEED.read_text()))
    client = _client({"admin": [], "sales": ["orders"]}, denied=frozenset({"admin"}))
    connection = MongoDBConnection(_config())
    connection.scope_to(ProbeScope(schema=FilterPattern(includes=["^sales$"])))

    with patch(f"{CONNECTION_MODULE}.MongoClient", return_value=client):
        result = connection.test_connection(metadata)

    assert result.status == StatusType.Successful, [(s.name, s.passed, s.message) for s in result.steps]


def test_test_connection_stops_after_a_failed_connection_check():
    metadata = MagicMock()
    metadata.get_by_name.return_value = TestConnectionDefinition.model_validate(json.loads(_SEED.read_text()))
    client = _client({"sales": ["orders"]})
    client.server_info.side_effect = OperationFailure("auth failed", code=18)

    with patch(f"{CONNECTION_MODULE}.MongoClient", return_value=client):
        result = MongoDBConnection(_config()).test_connection(metadata)

    assert result.status == StatusType.Failed
    client.list_database_names.assert_not_called()
    client.get_database.assert_not_called()
