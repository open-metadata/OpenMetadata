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
Source connection handler
"""

from collections.abc import Callable
from copy import deepcopy
from enum import Enum
from functools import partial, singledispatch
from typing import Any, cast
from urllib.parse import quote_plus

from pydantic import ValidationError
from sqlalchemy.engine import Engine

from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.generated.schema.entity.services.connections.database.hiveConnection import (
    HiveConnection as HiveConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.database.hiveConnection import (
    HiveScheme,
    HiveType,
)
from metadata.generated.schema.entity.services.connections.database.mysqlConnection import (
    MysqlConnection,
)
from metadata.generated.schema.entity.services.connections.database.postgresConnection import (
    PostgresConnection,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import (
    TestConnectionResult,
)
from metadata.ingestion.connections.builders import (
    create_generic_db_connection,
    get_connection_args_common,
    get_connection_options_dict,
    get_connection_url_common,
    init_empty_connection_arguments,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.test_connections import (
    SourceConnectionException,
    db_schema_test_fn,
    test_connection_db_schema_sources,
    test_connection_steps,
)
from metadata.ingestion.models.custom_pydantic import _CustomSecretStr
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections_utils import kill_active_connections
from metadata.ingestion.source.database.hive.custom_hive_connection import (
    CustomHiveConnection,
)
from metadata.utils.constants import THREE_MIN
from metadata.utils.logger import ingestion_logger
from metadata.utils.ssl_manager import check_ssl_and_init

logger = ingestion_logger()

HIVE_POSTGRES_SCHEME = "hive+postgres"
HIVE_MYSQL_SCHEME = "hive+mysql"

# Monkey-patch the pyhive.hive module to use our custom connection
import pyhive.hive  # noqa: E402

pyhive.hive.Connection = CustomHiveConnection


class HiveConnection(BaseConnection[HiveConnectionConfig, Engine]):
    def __init__(self, service_connection: HiveConnectionConfig) -> None:
        super().__init__(service_connection)
        self._metastore_client: Engine | None = None
        self._metastore_checked = False

    @property
    def metastore_client(self) -> Engine | None:
        """Metastore engine for metadata extraction, or None when not configured.

        Kept separate from ``client`` because profiler, data quality and other
        data-plane consumers must query HiveServer2, where the tables live,
        not the metastore catalog database.
        """
        if not self._metastore_checked:
            metastore_conn = get_validated_metastore_connection(self.service_connection.metastoreConnection)
            if metastore_conn:
                self.service_connection.metastoreConnection = metastore_conn
                metastore_client = get_metastore_connection(metastore_conn)
                self._metastore_client = metastore_client
                self._on_close(metastore_client.dispose)
            self._metastore_checked = True
        return self._metastore_client

    def close(self) -> None:
        super().close()
        self._metastore_client = None
        self._metastore_checked = False

    @staticmethod
    def get_connection_url(connection: HiveConnectionConfig) -> str:
        """
        Build the URL handling auth requirements
        """
        url = f"{connection.scheme.value}://"  # pyright: ignore[reportOptionalMemberAccess]
        if connection.username and connection.auth and connection.auth.value in ("LDAP", "CUSTOM"):
            url += quote_plus(connection.username)
            if not connection.password:
                connection.password = _CustomSecretStr("")
            url += f":{quote_plus(connection.password.get_secret_value())}"  # pyright: ignore[reportOptionalMemberAccess]
            url += "@"

        elif connection.username:
            url += quote_plus(connection.username)
            if connection.password:
                url += f":{quote_plus(connection.password.get_secret_value())}"
            url += "@"

        url += connection.hostPort
        url += f"/{connection.databaseSchema}" if connection.databaseSchema else ""

        options = get_connection_options_dict(connection)
        if options:
            params = "&".join(f"{key}={quote_plus(value)}" for (key, value) in options.items() if value)
            url = f"{url}?{params}"
        if connection.authOptions:
            return f"{url};{connection.authOptions}"
        return url

    def _get_client(self) -> Engine:
        connection = self.service_connection

        # The default client is always HiveServer2: profiler, data quality and
        # other consumers of ``client`` query table data. Metadata extraction
        # uses ``metastore_client`` instead when a metastore is configured.
        if connection.auth:
            auth_key = (
                "auth"
                if connection.scheme in {HiveScheme.hive, HiveScheme.hive_http, HiveScheme.hive_https}
                else "auth_mechanism"
            )
            self._connection_arguments_root(connection)[auth_key] = connection.auth.value

        if connection.kerberosServiceName:
            self._connection_arguments_root(connection)["kerberos_service_name"] = connection.kerberosServiceName

        # SSL cert paths (ssl_ca_certs, ssl_certfile, ssl_keyfile) are set by ssl_manager.setup_ssl()
        # via SSLManager.create_temp_file(). Do not assign sslConfig fields here directly —
        # SecretStr values are not file paths and will cause a driver-level file-not-found error.
        ssl_manager = check_ssl_and_init(connection)
        if ssl_manager:
            connection = ssl_manager.setup_ssl(connection)  # pyright: ignore[reportAttributeAccessIssue]
            connection._ssl_manager = ssl_manager  # pyright: ignore[reportAttributeAccessIssue]

        # use_ssl=True is a Hive-specific driver flag not set by ssl_manager, so it is handled here.
        if hasattr(connection, "useSSL") and connection.useSSL:
            self._connection_arguments_root(connection)["use_ssl"] = True

        engine = create_generic_db_connection(
            connection=connection,
            get_connection_url_fn=self.get_connection_url,
            get_connection_args_fn=get_connection_args_common,
        )
        self._on_close(engine.dispose)
        return engine

    @staticmethod
    def _connection_arguments_root(connection: HiveConnectionConfig) -> dict[str, Any]:
        """Get-or-create the connectionArguments root dict for in-place key injection."""
        arguments = connection.connectionArguments or init_empty_connection_arguments()
        connection.connectionArguments = arguments
        if arguments.root is None:
            arguments.root = {}
        return arguments.root

    def test_metastore_connection(self, metadata: OpenMetadata) -> TestConnectionResult | None:
        """Validate only the metastore engine, for metadata ingestion."""
        metastore = self.metastore_client
        if metastore is None:
            return None
        return test_connection_db_schema_sources(
            metadata=metadata,
            engine=metastore,
            service_connection=self.service_connection,
        )

    def test_connection(
        self,
        metadata: OpenMetadata,
        automation_workflow: AutomationWorkflow | None = None,
        timeout_seconds: int | None = THREE_MIN,
    ) -> TestConnectionResult:
        """
        Test connection. This can be executed either as part
        of a metadata workflow or during an Automation Workflow
        """
        if automation_workflow is None:
            # Callers without an automation workflow (profiler,
            # auto-classification) read table data from HiveServer2 only.
            # Metadata and lineage ingestion validate the metastore through
            # test_metastore_connection instead, so nothing here may depend
            # on the metastore.
            return test_connection_db_schema_sources(
                metadata=metadata,
                engine=self.client,
                service_connection=self.service_connection,
                automation_workflow=automation_workflow,
                timeout_seconds=timeout_seconds,
            )
        # The UI test saves one run per automation workflow, so every step
        # runs on HiveServer2 and then on the metastore inside that single
        # run; a second run would overwrite the first run's steps.
        test_fn = {
            name: partial(self._run_on_both_engines, name, step)
            for name, step in db_schema_test_fn(self.client, self.service_connection).items()
        }
        try:
            result = test_connection_steps(
                metadata=metadata,
                test_fn=test_fn,
                service_type=HiveType.Hive.value,
                automation_workflow=automation_workflow,
                timeout_seconds=timeout_seconds,
            )
        finally:
            try:
                kill_active_connections(self.client)
            finally:
                if self._metastore_client is not None:
                    kill_active_connections(self._metastore_client)
        return result

    def _run_on_both_engines(self, step_name: str, hiveserver2_step: Callable[[], object]) -> None:
        hiveserver2_step()
        if get_validated_metastore_connection(self.service_connection.metastoreConnection) is None:
            return
        try:
            # Built inside the step so an engine that cannot be built (for
            # example an IAM failure) fails the step instead of the run.
            metastore = cast("Engine", self.metastore_client)
            db_schema_test_fn(metastore, self.service_connection)[step_name]()
        except Exception as exc:
            raise SourceConnectionException(f"Hive metastore: {exc}") from exc


def get_validated_metastore_connection(
    metastore_connection: Any,
) -> PostgresConnection | MysqlConnection | None:
    """
    Return the metastore connection as a validated model, or None when no metastore is configured.
    """
    validated = None
    if isinstance(metastore_connection, (PostgresConnection, MysqlConnection)):
        validated = metastore_connection
    # Picking "None" for the metastore in the UI submits an empty object, which the server expands
    # into a defaults-only payload carrying no hostPort. That means "no metastore", not a broken one.
    elif isinstance(metastore_connection, dict) and metastore_connection.get("hostPort"):
        validated = _validate_metastore_dict(metastore_connection)
    return validated


def _validate_metastore_dict(
    metastore_connection: dict[str, Any],
) -> PostgresConnection | MysqlConnection | None:
    """
    Validate a raw metastore payload against the supported metastore backends.
    """
    validated = None
    for candidate in (PostgresConnection, MysqlConnection):
        try:
            validated = candidate.model_validate(metastore_connection)
            break
        except ValidationError:
            continue

    if validated is None:
        logger.warning(
            "Ignoring the Hive metastore connection: it matches neither a Postgres nor a MySQL "
            "metastore. Falling back to HiveServer2 for metadata extraction."
        )
    return validated


@singledispatch
def get_metastore_connection(connection: Any) -> Engine:
    """
    Create connection
    """
    raise NotImplementedError("Metastore not implemented")


@get_metastore_connection.register
def _(connection: PostgresConnection):
    # import required to load sqlalchemy plugin
    # pylint: disable=import-outside-toplevel,unused-import
    from metadata.ingestion.source.database.hive.metastore_dialects.postgres import (  # nopycln: import
        HivePostgresMetaStoreDialect,  # noqa: F401
    )

    class CustomPostgresScheme(Enum):
        HIVE_POSTGRES = HIVE_POSTGRES_SCHEME

    class CustomPostgresConnection(PostgresConnection):
        scheme: CustomPostgresScheme | None

    connection_copy = deepcopy(connection.__dict__)
    connection_copy["scheme"] = CustomPostgresScheme.HIVE_POSTGRES

    custom_connection = CustomPostgresConnection(**connection_copy)

    return create_generic_db_connection(
        connection=custom_connection,
        get_connection_url_fn=get_connection_url_common,
        get_connection_args_fn=get_connection_args_common,
    )


@get_metastore_connection.register
def _(connection: MysqlConnection):
    # import required to load sqlalchemy plugin
    # pylint: disable=import-outside-toplevel,unused-import
    from metadata.ingestion.source.database.hive.metastore_dialects.mysql import (  # nopycln: import
        HiveMysqlMetaStoreDialect,  # noqa: F401
    )

    class CustomMysqlScheme(Enum):
        HIVE_MYSQL = HIVE_MYSQL_SCHEME

    class CustomMysqlConnection(MysqlConnection):
        scheme: CustomMysqlScheme | None

    connection_copy = deepcopy(connection.__dict__)
    connection_copy["scheme"] = CustomMysqlScheme.HIVE_MYSQL

    custom_connection = CustomMysqlConnection(**connection_copy)

    return create_generic_db_connection(
        connection=custom_connection,
        get_connection_url_fn=get_connection_url_common,
        get_connection_args_fn=get_connection_args_common,
    )
