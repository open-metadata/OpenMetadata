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

"""Connection to the Apache Cloudberry coordinator."""

from typing import cast

from sqlalchemy import event
from sqlalchemy.engine import Engine, make_url

from metadata.generated.schema.entity.services.connections.database.cloudberryConnection import (
    CloudberryConnection as CloudberryConnectionConfig,
)
from metadata.generated.schema.security.ssl.verifySSLConfig import SslMode
from metadata.ingestion.connections.builders import (
    create_generic_db_connection,
    get_connection_args_common,
    get_connection_options_dict,
    get_password_secret,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.source.database.postgres.connection import PostgresChecks
from metadata.utils.ssl_manager import SSLManager, check_ssl_and_init

SYSTEM_SCHEMAS = PostgresChecks.SYSTEM_SCHEMAS | {"gp_toolkit", "pg_aoseg", "pg_bitmapindex"}


def validate_ssl_config(connection: CloudberryConnectionConfig) -> None:
    ssl = connection.sslConfig
    if (
        ssl
        and any((ssl.root.caCertificate, ssl.root.sslCertificate, ssl.root.sslKey))
        and connection.sslMode in (None, SslMode.disable)
    ):
        raise ValueError("Cloudberry sslConfig requires an enabled sslMode")
    if connection.sslMode in (SslMode.verify_ca, SslMode.verify_full) and not (ssl and ssl.root.caCertificate):
        raise ValueError("CA certificate is required for SSL mode verify-ca or verify-full")


class CloudberryChecks(PostgresChecks):
    SYSTEM_SCHEMAS = SYSTEM_SCHEMAS


class CloudberryConnection(BaseConnection[CloudberryConnectionConfig, Engine]):
    def _get_client(self) -> Engine:
        connection = self.service_connection.model_copy(deep=True)
        ssl_manager = cast("SSLManager | None", check_ssl_and_init(connection))
        if ssl_manager:
            self._on_close(ssl_manager.cleanup_temp_files)
            connection = ssl_manager.setup_ssl(connection)
        options = dict(get_connection_options_dict(connection) or {})
        options.pop("database", None)
        options.pop("dbname", None)
        url = make_url(f"postgresql+psycopg2://{connection.hostPort}").set(
            username=connection.username,
            password=get_password_secret(connection).get_secret_value(),
            database=connection.database,
            query=options,
        )
        arguments = dict(get_connection_args_common(connection))
        arguments.pop("database", None)
        # Per-table operations select their database; optional driver settings cannot override it.
        arguments["dbname"] = connection.database
        engine = create_generic_db_connection(
            connection=connection,
            get_connection_url_fn=lambda _: url,
            get_connection_args_fn=lambda _: arguments,
        )
        if ssl_manager:
            event.listen(engine, "engine_disposed", lambda _: ssl_manager.cleanup_temp_files())
        self._on_close(engine.dispose)
        return engine

    def checks(self) -> CloudberryChecks:
        return CloudberryChecks(self.borrow(), query_statement_source=None)
