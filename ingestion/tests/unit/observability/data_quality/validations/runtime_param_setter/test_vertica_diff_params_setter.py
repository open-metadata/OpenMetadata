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
"""Vertica table-diff connection parameters and data-diff wire integration."""

import logging
import uuid
from unittest.mock import MagicMock, patch

import data_diff
import pytest
from vertica_python.vertica.connection import _AddressList

from metadata.data_quality.validations.models import (
    TableDiffRuntimeParameters,
    TableParameter,
)
from metadata.data_quality.validations.runtime_param_setter.base_diff_params_setter import (
    BaseTableParameter,
    ServiceSpecPatch,
    SupportsConnectionDict,
)
from metadata.generated.schema.entity.data.table import Column, DataType
from metadata.generated.schema.entity.services.connections.connectionBasicType import (
    ConnectionArguments,
    ConnectionOptions,
)
from metadata.generated.schema.entity.services.connections.database.verticaConnection import (
    VerticaConnection as VerticaConnectionConfig,
)
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseConnection,
    DatabaseService,
    DatabaseServiceType,
)
from metadata.generated.schema.entity.services.serviceType import ServiceType
from metadata.ingestion.connections.test_connections import SourceConnectionException
from metadata.ingestion.source.database.vertica.connection import (
    DEFAULT_VERTICA_PORT,
    VerticaConnection,
)
from metadata.ingestion.source.database.vertica.data_diff.data_diff import (
    VerticaTableParameter,
)


def _config(**kwargs) -> VerticaConnectionConfig:
    defaults = {
        "username": "dbadmin",
        "password": "secret",
        "hostPort": "vertica.corp.local:5433",
        "database": "vmart",
    }
    defaults.update(kwargs)
    return VerticaConnectionConfig(**defaults)


class TestVerticaConnectionDict:
    def test_satisfies_supports_connection_dict_protocol(self):
        assert isinstance(VerticaConnection(_config()), SupportsConnectionDict)

    def test_standard_host_and_port(self):
        connection_dict = VerticaConnection(_config()).get_connection_dict()

        assert connection_dict == {
            "driver": "vertica",
            "host": "vertica.corp.local",
            "port": 5433,
            "user": "dbadmin",
            "password": "secret",
            "database": "vmart",
        }

    def test_defaults_port_when_host_has_no_port(self):
        connection_dict = VerticaConnection(_config(hostPort="vertica.corp.local")).get_connection_dict()

        assert connection_dict["host"] == "vertica.corp.local"
        assert connection_dict["port"] == DEFAULT_VERTICA_PORT

    @pytest.mark.parametrize(
        "host_port, host, port",
        [
            ("[::1]:5433", "::1", 5433),
            ("[fd00::5]", "fd00::5", DEFAULT_VERTICA_PORT),
        ],
    )
    def test_bracketed_ipv6_host_port(self, host_port: str, host: str, port: int):
        connection_dict = VerticaConnection(_config(hostPort=host_port)).get_connection_dict()

        assert (connection_dict["host"], connection_dict["port"]) == (host, port)

    @pytest.mark.parametrize(
        "bad_host_port",
        [
            None,
            "",
            ":5433",
            "vertica.corp.local:not-a-port",
            "vertica.corp.local:\u00b2",
            "vertica.corp.local:70000",
            "[::1",
            "::1",
            "user:topsecret@vertica.corp.local:5433",
            "vertica.corp.local:5433/vmart",
            "vertica.corp.local/vmart",
            "vertica.corp.local?x=1",
            "vertica.corp.local:5433#frag",
            "[::1]:5433/vmart",
            "vertica.corp.local:5433\n",
        ],
    )
    def test_bad_host_port_is_not_swallowed_by_base_table_parameter(self, bad_host_port):
        """BaseTableParameter._get_service_connection_config catches ValueError; this must propagate."""
        config = _config()
        config.hostPort = bad_host_port  # type: ignore[assignment]

        with pytest.raises(SourceConnectionException) as exc_info:
            BaseTableParameter._get_service_connection_config(config)

        assert "topsecret" not in str(exc_info.value)

    def test_special_characters_in_credentials_preserved_verbatim(self):
        username = "svc:user/a?b#c%d+e@corp f"
        password = "p:a/s?s#w%0+r@d !"
        connection_dict = VerticaConnection(_config(username=username, password=password)).get_connection_dict()

        assert connection_dict["user"] == username
        assert connection_dict["password"] == password

    def test_options_and_arguments_pass_through_and_core_keys_win(self):
        config = _config(
            connectionOptions=ConnectionOptions(root={"tlsmode": "require", "host": "evil.example"}),
            connectionArguments=ConnectionArguments(
                root={
                    "tlsmode": "verify-full",
                    "connection_load_balance": False,
                    "connection_timeout": 30,
                    "backup_server_node": ["node2.corp.local"],
                    "password": "wrong",
                }
            ),
        )

        connection_dict = VerticaConnection(config).get_connection_dict()

        assert connection_dict["tlsmode"] == "verify-full"
        assert connection_dict["connection_load_balance"] is False
        assert connection_dict["connection_timeout"] == 30
        assert connection_dict["backup_server_node"] == ["node2.corp.local"]
        assert connection_dict["host"] == "vertica.corp.local"
        assert connection_dict["password"] == "secret"

    def test_resolves_secrets_manager_refs_without_mutating_caller_config(self):
        config = _config(
            connectionOptions=ConnectionOptions(root={"tlsmode": "secret:/vertica/tlsmode"}),
            connectionArguments=ConnectionArguments(root={"oauth_access_token": "secret:/vertica/oauth"}),
        )
        secrets_by_id = {
            "/vertica/tlsmode": "verify-full",
            "/vertica/oauth": "resolved-oauth-token",
        }
        mock_manager = MagicMock()
        mock_manager.get_string_value.side_effect = secrets_by_id.__getitem__
        mock_factory = MagicMock()
        mock_factory.get_secrets_manager.return_value = mock_manager

        with patch(
            "metadata.utils.secrets.secrets_manager_factory.SecretsManagerFactory",
            return_value=mock_factory,
        ):
            connection_dict = VerticaConnection(config).get_connection_dict()

        assert connection_dict["tlsmode"] == "verify-full"
        assert connection_dict["oauth_access_token"] == "resolved-oauth-token"
        assert config.connectionOptions is not None
        assert config.connectionArguments is not None
        assert config.connectionOptions.root["tlsmode"] == "secret:/vertica/tlsmode"
        assert config.connectionArguments.root["oauth_access_token"] == "secret:/vertica/oauth"


class TestVerticaTableParameter:
    @pytest.fixture
    def db_service(self) -> DatabaseService:
        return DatabaseService(
            id=uuid.uuid4(),
            name="vertica_service",
            serviceType=DatabaseServiceType.Vertica,
            connection=DatabaseConnection(config=_config(database=None)),
        )

    def test_service_spec_registers_vertica_connection_and_data_diff(self):
        spec_patch = ServiceSpecPatch(ServiceType.Database, "vertica")

        assert spec_patch.get_connection_class() is VerticaConnection
        assert spec_patch.get_data_diff_class() is VerticaTableParameter

    def test_stamps_per_table_database_on_fresh_copy(self, db_service: DatabaseService):
        param_setter = VerticaTableParameter()
        base_config = param_setter.get_service_connection_config(db_service)
        assert isinstance(base_config, dict)
        assert base_config["database"] is None

        table1_conf = param_setter.get_data_diff_url(
            db_service, "vertica_service.db_alpha.public.orders", override_url=base_config
        )
        table2_conf = param_setter.get_data_diff_url(
            db_service, "vertica_service.db_beta.analytics.orders", override_url=table1_conf
        )

        assert isinstance(table1_conf, dict)
        assert isinstance(table2_conf, dict)
        assert table1_conf["database"] == "db_alpha"
        assert table2_conf["database"] == "db_beta"
        assert base_config["database"] is None
        assert table1_conf is not base_config
        assert table2_conf is not table1_conf

    def test_handles_string_override_url(self, db_service: DatabaseService):
        param_setter = VerticaTableParameter()

        result = param_setter.get_data_diff_url(
            db_service,
            "vertica_service.db_beta.public.orders",
            override_url="vertica+vertica_python://dbadmin:secret@vertica.corp.local:5433/db_alpha",
        )

        assert result == "vertica://dbadmin:secret@vertica.corp.local:5433/db_beta"


class TestVerticaDataDiffWireIntegration:
    def test_data_diff_connect_passes_typed_dict_after_runtime_params_json_round_trip(self):
        config = _config(
            username="svc:user@corp#1",
            password="p@ss/w?rd#1",
            database=None,
            connectionArguments=ConnectionArguments(
                root={
                    "ssl": True,
                    "connection_load_balance": False,
                    "connection_timeout": 30,
                    "tls_cafile": "/etc/ssl/vertica-ca.pem",
                    "backup_server_node": ["node2.corp.local", "::1"],
                    "log_path": None,
                }
            ),
        )
        db_service = DatabaseService(
            id=uuid.uuid4(),
            name="vertica_service",
            serviceType=DatabaseServiceType.Vertica,
            connection=DatabaseConnection(config=config),
        )

        conn_dict = VerticaTableParameter().get_data_diff_url(db_service, "vertica_service.analytics_db.public.orders")
        assert isinstance(conn_dict, dict)

        table_param = TableParameter(
            serviceUrl=conn_dict,
            path="public.orders",
            fullyQualifiedName="vertica_service.analytics_db.public.orders",
            columns=[Column(name="id", dataType=DataType.INT)],
            database_service_type=DatabaseServiceType.Vertica,
            privateKey=None,
            passPhrase=None,
            key_columns=["id"],
            extra_columns=[],
        )
        runtime_params = TableDiffRuntimeParameters(
            table1=table_param,
            table2=table_param,
            keyColumns=["id"],
            extraColumns=[],
            whereClause=None,
            table_profile_config=None,
        )
        round_tripped = TableDiffRuntimeParameters.model_validate_json(runtime_params.model_dump_json())
        wire_conf = round_tripped.table1.data_diff_service_url
        assert isinstance(wire_conf, dict)

        mock_cursor = MagicMock()
        mock_cursor.fetchall.return_value = [(1,)]
        mock_connection = MagicMock()
        mock_connection.cursor.return_value = mock_cursor

        with patch("vertica_python.connect", return_value=mock_connection) as mock_connect:
            db = data_diff.connect(wire_conf, thread_count=2, shared=False)
            try:
                assert db.query("SELECT 1", int) == 1
            finally:
                db.close()

        assert mock_connect.called
        connect_kwargs = mock_connect.call_args.kwargs
        assert "driver" not in connect_kwargs
        assert connect_kwargs["host"] == "vertica.corp.local"
        assert connect_kwargs["port"] == 5433
        assert connect_kwargs["user"] == "svc:user@corp#1"
        assert connect_kwargs["password"] == "p@ss/w?rd#1"
        assert connect_kwargs["database"] == "analytics_db"
        assert connect_kwargs["ssl"] is True
        assert connect_kwargs["connection_load_balance"] is False
        assert connect_kwargs["connection_timeout"] == 30
        assert connect_kwargs["log_path"] is None
        assert connect_kwargs["tls_cafile"] == "/etc/ssl/vertica-ca.pem"
        assert connect_kwargs["backup_server_node"] == ["node2.corp.local", "::1"]
        assert connect_kwargs["AUTOCOMMIT"] is False

        # Prove vertica-python accepts the address list after the JSON round trip.
        address_list = _AddressList(
            connect_kwargs["host"],
            connect_kwargs["port"],
            connect_kwargs["backup_server_node"],
            logging.getLogger("test_vertica_wire"),
        )
        assert len(address_list.address_deque) == 3

        executed_sql = [call.args[0] for call in mock_cursor.execute.call_args_list]
        assert "SET TIME ZONE TO 'UTC'" in executed_sql
        assert "SELECT 1" in executed_sql
