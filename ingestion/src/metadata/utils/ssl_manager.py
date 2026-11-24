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
Module to manage SSL certificates
"""

import traceback
from functools import singledispatch, singledispatchmethod
from ssl import CERT_REQUIRED, SSLContext
from typing import cast

from pydantic import SecretStr

from metadata.generated.schema.entity.services.connections.connectionBasicType import (
    ConnectionOptions,
)
from metadata.generated.schema.entity.services.connections.dashboard.qlikSenseConnection import (
    QlikSenseConnection,
)
from metadata.generated.schema.entity.services.connections.database.cassandraConnection import (
    CassandraConnection,
)
from metadata.generated.schema.entity.services.connections.database.db2Connection import (
    Db2Connection,
)
from metadata.generated.schema.entity.services.connections.database.dorisConnection import (
    DorisConnection,
)
from metadata.generated.schema.entity.services.connections.database.greenplumConnection import (
    GreenplumConnection,
)
from metadata.generated.schema.entity.services.connections.database.hiveConnection import (
    HiveConnection,
)
from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import (
    MongoDBConnection,
)
from metadata.generated.schema.entity.services.connections.database.mssqlConnection import (
    MssqlConnection,
)
from metadata.generated.schema.entity.services.connections.database.mysqlConnection import (
    MysqlConnection,
)
from metadata.generated.schema.entity.services.connections.database.postgresConnection import (
    PostgresConnection,
)
from metadata.generated.schema.entity.services.connections.database.redshiftConnection import (
    RedshiftConnection,
)
from metadata.generated.schema.entity.services.connections.database.salesforceConnection import (
    SalesforceConnection,
)
from metadata.generated.schema.entity.services.connections.database.starrocksConnection import (
    StarRocksConnection,
)
from metadata.generated.schema.entity.services.connections.messaging.kafkaConnection import (
    KafkaConnection,
)
from metadata.generated.schema.entity.services.connections.pipeline.matillionConnection import (
    MatillionConnection,
)
from metadata.generated.schema.security.ssl import verifySSLConfig
from metadata.generated.schema.security.ssl.verifySSLConfig import SslMode
from metadata.ingestion.connections.builders import (
    init_empty_connection_arguments,
    init_empty_connection_options,
)
from metadata.ingestion.connections.secrets import copy_connection_settings
from metadata.ingestion.models.custom_pydantic import CustomSecretStr, _CustomSecretStr
from metadata.ingestion.source.connections import get_connection
from metadata.utils.logger import utils_logger
from metadata.utils.secure_tempfile import (
    remove_secret_temp_file,
    write_secret_temp_file,
)

logger = utils_logger()

_PYMYSQL_SSL_OPTIONS = ("ssl_ca", "ssl_cert", "ssl_key", "ssl_verify_cert", "ssl_verify_identity")
_PYMYSQL_SSL_PATHS = (("ssl_ca", "ca"), ("ssl_cert", "cert"), ("ssl_key", "key"))


def _nest_pymysql_ssl_options(args: dict, ssl_args: dict) -> None:
    """
    Move PyMySQL's top-level SSL options into the ``ssl`` dict.

    PyMySQL replaces the whole ``ssl`` dict when any top-level SSL option is truthy, which would
    drop the sslConfig certificates. Values are resolved here because secrets are only resolved
    for top-level connection arguments.
    """
    options = {
        key: _CustomSecretStr(args[key]).get_secret_value() if isinstance(args[key], str) else args[key]
        for key in (*_PYMYSQL_SSL_OPTIONS, "ssl_key_password")
        if key in args
    }
    args.pop("ssl_key_password", None)
    if options.get("ssl_key_password") is not None:
        ssl_args["password"] = options["ssl_key_password"]
    if not any(options.get(key) for key in _PYMYSQL_SSL_OPTIONS):
        return
    for key in _PYMYSQL_SSL_OPTIONS:
        args.pop(key, None)
    for top_level, nested in _PYMYSQL_SSL_PATHS:
        if options.get(top_level) is not None:
            ssl_args[nested] = options[top_level]
    verify_cert = options.get("ssl_verify_cert")
    verify_identity = options.get("ssl_verify_identity")
    if verify_cert is not None:
        ssl_args["verify_mode"] = verify_cert
        ssl_args["check_hostname"] = False
    if verify_identity is not None:
        ssl_args["check_hostname"] = bool(verify_identity)


class SSLManager:
    "SSL Manager to manage SSL certificates for service connections"

    def __init__(self, ca=None, key=None, cert=None, *args, **kwargs):  # pylint: disable=keyword-arg-before-vararg
        self.temp_files = []
        self.ca_file_path = None
        self.cert_file_path = None
        self.key_file_path = None
        try:
            if ca:
                self.ca_file_path = self.create_temp_file(ca)
            if cert:
                self.cert_file_path = self.create_temp_file(cert)
            if key:
                self.key_file_path = self.create_temp_file(key)
            if args:
                for arg in args:
                    if arg:
                        setattr(self, f"{arg}", self.create_temp_file(arg))
            if kwargs:
                for dict_key, value in kwargs.items():
                    if value:
                        setattr(self, f"{dict_key}", self.create_temp_file(value))
        except Exception:
            try:
                self.cleanup_temp_files()
            except Exception:
                logger.warning("Failed to remove SSL files after manager initialization failed")
            raise

    def create_temp_file(self, content: SecretStr) -> str:
        """
        Materialise a certificate for the lifetime of this manager.

        Scoped to the connection rather than a ``with`` block, so this uses the
        write/remove pair instead of ``secret_temp_file``: callers hold the path
        until they call :meth:`cleanup_temp_files` on teardown.
        """
        path = write_secret_temp_file(content.get_secret_value())
        self.temp_files.append(str(path))

        return str(path)

    def cleanup_temp_files(self) -> None:
        self.temp_files = [temp_file for temp_file in self.temp_files if not remove_secret_temp_file(temp_file)]

    @singledispatchmethod
    def setup_ssl(self, connection):
        raise NotImplementedError(f"Connection {type(connection)} type not supported")

    @setup_ssl.register(MysqlConnection)
    @setup_ssl.register(DorisConnection)
    @setup_ssl.register(StarRocksConnection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        # PyMySQL's ``ssl`` dict takes ``ca``/``cert``/``key``. The ``ssl_``-prefixed names only
        # exist as URL query params and top-level kwargs; inside the dict they are ignored, which
        # leaves TLS on but the server certificate unverified.
        connection = cast(MysqlConnection | DorisConnection | StarRocksConnection, connection)  # noqa: TC006
        # Work on a copy: top-level SSL options are moved into ``ssl`` below, and callers such as
        # get_ssl_connection set up the same config more than once.
        connection.connectionArguments = connection.connectionArguments or init_empty_connection_arguments()
        ssl_args = connection.connectionArguments.root.get("ssl", {})
        if connection.sslConfig.root.caCertificate:
            ssl_args["ca"] = self.ca_file_path
        if connection.sslConfig.root.sslCertificate:
            ssl_args["cert"] = self.cert_file_path
        if connection.sslConfig.root.sslKey:
            ssl_args["key"] = self.key_file_path
        connection.connectionArguments.root["ssl"] = ssl_args
        _nest_pymysql_ssl_options(connection.connectionArguments.root, ssl_args)
        return connection

    @setup_ssl.register(MatillionConnection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        matillion_connection = cast(MatillionConnection, connection)  # noqa: TC006
        if (  # noqa: SIM102
            matillion_connection.connection
            and hasattr(matillion_connection.connection, "sslConfig")
            and matillion_connection.connection.sslConfig
        ):
            if matillion_connection.connection.sslConfig.root.caCertificate:
                setattr(  # noqa: B010
                    matillion_connection.connection.sslConfig.root,
                    "caCertificate",
                    self.ca_file_path,
                )
        return connection

    @setup_ssl.register(PostgresConnection)
    @setup_ssl.register(RedshiftConnection)
    @setup_ssl.register(GreenplumConnection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        connection = cast(
            PostgresConnection | RedshiftConnection | GreenplumConnection,  # noqa: TC006
            connection,
        )

        if not connection.connectionArguments:
            connection.connectionArguments = init_empty_connection_arguments()
        connection.connectionArguments.root["sslmode"] = connection.sslMode.value
        if connection.sslMode in (
            verifySSLConfig.SslMode.verify_ca,
            verifySSLConfig.SslMode.verify_full,
        ):
            if self.ca_file_path:
                connection.connectionArguments.root["sslrootcert"] = self.ca_file_path
            else:
                raise ValueError("CA certificate is required for SSL mode verify-ca or verify-full")
        # sslcert and sslkey enable mutual TLS (client certificate authentication).
        # Previously these fields were extracted by check_ssl_and_init but never
        # forwarded to psycopg2, causing FATAL: connection requires a valid client
        # certificate when pg_hba.conf uses cert auth.
        if self.cert_file_path:
            connection.connectionArguments.root["sslcert"] = self.cert_file_path
        if self.key_file_path:
            connection.connectionArguments.root["sslkey"] = self.key_file_path
        return connection

    @setup_ssl.register(SalesforceConnection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        import requests  # pylint: disable=import-outside-toplevel

        connection: SalesforceConnection = cast(SalesforceConnection, connection)  # noqa: TC006
        connection.connectionArguments = connection.connectionArguments or init_empty_connection_arguments()
        session = requests.Session()
        if self.ca_file_path:
            session.verify = self.ca_file_path
        if self.cert_file_path and self.key_file_path:
            session.cert = (self.cert_file_path, self.key_file_path)
        connection.connectionArguments.root = connection.connectionArguments.root or {}  # to satisfy mypy
        connection.connectionArguments.root["session"] = session
        return connection

    @setup_ssl.register(QlikSenseConnection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        return {
            "ca_certs": self.ca_file_path,
            "certfile": self.cert_file_path,
            "keyfile": self.key_file_path,
            "check_hostname": connection.validateHostName,
        }

    @setup_ssl.register(MongoDBConnection)
    def _(self, connection: MongoDBConnection):
        connection = copy_connection_settings(connection)
        connection.connectionOptions = connection.connectionOptions or ConnectionOptions(root={})
        connection.connectionOptions.root["tls"] = "true"
        if self.key_file_path:
            connection.connectionOptions.root["tlsCertificateKeyFile"] = self.key_file_path
        if self.ca_file_path:
            connection.connectionOptions.root["tlsCAFile"] = self.ca_file_path
        return connection

    @setup_ssl.register(KafkaConnection)
    def _(self, connection) -> KafkaConnection:
        connection = copy_connection_settings(connection)
        connection = cast(KafkaConnection, connection)  # noqa: TC006
        # Both configs are models whose undeclared keys are extras, so the file locations are
        # set as extras under their librdkafka names.
        for ssl_config, config, suffix in (
            (connection.consumerConfigSSL, connection.consumerConfig, "consumer_config"),
            (connection.schemaRegistrySSL, connection.schemaRegistryConfig, "schema_registry"),
        ):
            if ssl_config and config is not None:
                for field, prefix in (
                    ("ssl.ca.location", "ca"),
                    ("ssl.key.location", "key"),
                    ("ssl.certificate.location", "cert"),
                ):
                    path = getattr(self, f"{prefix}_{suffix}", None)
                    if path:
                        setattr(config, field, path)
        return connection

    @setup_ssl.register(CassandraConnection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        connection = cast(CassandraConnection, connection)  # noqa: TC006

        ssl_context = None
        if connection.sslMode != SslMode.disable:
            ssl_context = SSLContext()
            ssl_context.load_verify_locations(cafile=self.ca_file_path)
            ssl_context.verify_mode = CERT_REQUIRED
            ssl_context.load_cert_chain(certfile=self.cert_file_path, keyfile=self.key_file_path)

        connection.connectionArguments = connection.connectionArguments or init_empty_connection_arguments()
        connection.connectionArguments.root["ssl_context"] = ssl_context
        return connection

    @setup_ssl.register(HiveConnection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        connection = cast(HiveConnection, connection)  # noqa: TC006

        if not connection.connectionArguments:
            connection.connectionArguments = init_empty_connection_arguments()

        # CustomHiveConnection consumes these as explicit top-level kwargs that are
        # forwarded to puretransport.transport_factory via socket_kwargs (see
        # custom_hive_connection.py:104-109). The nested MySQL-style ssl dict is
        # not accepted by CustomHiveConnection and will raise TypeError if present.
        # Pop it defensively to maintain backward compatibility with stored configs
        # that may have been written by a previous version of this handler.
        connection.connectionArguments.root.pop("ssl", None)
        if self.ca_file_path:
            connection.connectionArguments.root["ssl_ca_certs"] = self.ca_file_path
        if self.cert_file_path:
            connection.connectionArguments.root["ssl_certfile"] = self.cert_file_path
        if self.key_file_path:
            connection.connectionArguments.root["ssl_keyfile"] = self.key_file_path

        return connection

    @staticmethod
    def _setup_mssql_pyodbc_ssl(connection) -> None:
        """
        ODBC takes both switches natively, so pyodbc is the only MSSQL scheme
        that can enforce encryption without a CA certificate.
        """
        if connection.encrypt:
            connection.connectionArguments.root["Encrypt"] = "yes"

        if connection.trustServerCertificate:
            connection.connectionArguments.root["TrustServerCertificate"] = "yes"

    def _setup_mssql_pytds_ssl(self, connection) -> None:
        """
        pytds supports cafile, certfile, and keyfile as native connection params.
        certfile and keyfile were previously extracted by check_ssl_and_init but
        never applied here, making mutual TLS silently non-functional for pytds.

        pytds has no encrypt switch: it enables TLS only when a CA certificate is
        supplied, and then always verifies the chain (tls.create_context sets
        VERIFY_PEER). Host validation is the one check it can drop, which is what
        a certificate issued to a name other than the configured host needs, so
        that is where trustServerCertificate maps. Encrypt with no CA certificate
        cannot be honoured by this driver, and saying so beats connecting in the
        clear while the configuration claims otherwise.
        """
        if self.ca_file_path:
            connection.connectionArguments.root["cafile"] = self.ca_file_path
            if connection.trustServerCertificate:
                connection.connectionArguments.root["validate_host"] = False
        if self.cert_file_path:
            connection.connectionArguments.root["certfile"] = self.cert_file_path
        if self.key_file_path:
            connection.connectionArguments.root["keyfile"] = self.key_file_path

        if connection.encrypt and not self.ca_file_path:
            logger.warning(
                "Encrypt Connection is enabled but no CA certificate is configured: the "
                "mssql+pytds driver enables TLS only when one is supplied, so this connection "
                "will NOT be encrypted. Add the CA certificate under SSL Configuration, or use "
                "the mssql+pyodbc scheme."
            )

    @staticmethod
    def _warn_mssql_pymssql_ssl(connection) -> None:
        """
        pymssql takes no TLS parameters at all - FreeTDS configuration decides
        whether the connection is encrypted - so every TLS setting configured
        against this scheme is inert.
        """
        if connection.encrypt or connection.trustServerCertificate or connection.sslConfig:
            logger.warning(
                "TLS settings are configured but the mssql+pymssql scheme cannot apply them: "
                "pymssql leaves encryption to FreeTDS configuration (encryption = require in "
                "freetds.conf), so this connection may NOT be encrypted. Use mssql+pyodbc, or "
                "mssql+pytds with a CA certificate, to enforce TLS from OpenMetadata."
            )

    @setup_ssl.register(MssqlConnection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        connection = cast(MssqlConnection, connection)  # noqa: TC006

        if not connection.connectionArguments:
            connection.connectionArguments = init_empty_connection_arguments()

        # Handle driver-specific SSL configuration
        if connection.scheme.value == "mssql+pyodbc":
            self._setup_mssql_pyodbc_ssl(connection)
        elif connection.scheme.value == "mssql+pytds":
            self._setup_mssql_pytds_ssl(connection)
        else:
            self._warn_mssql_pymssql_ssl(connection)

        return connection

    @setup_ssl.register(Db2Connection)
    def _(self, connection):
        connection = copy_connection_settings(connection)
        connection = cast(Db2Connection, connection)  # noqa: TC006

        if not connection.connectionOptions:
            connection.connectionOptions = init_empty_connection_options()

        if connection.sslMode and connection.sslMode != SslMode.disable:
            connection.connectionOptions.root["SECURITY"] = "SSL"

            if self.ca_file_path:
                connection.connectionOptions.root["SSLServerCertificate"] = self.ca_file_path

            if self.cert_file_path:
                connection.connectionOptions.root["SSLClientKeystoredb"] = self.cert_file_path

            if self.key_file_path:
                connection.connectionOptions.root["SSLClientKeystash"] = self.key_file_path

        return connection


@singledispatch
def check_ssl_and_init(
    _,
    *args,
    **kwargs,  # pylint: disable=unused-argument
) -> SSLManager | list[SSLManager] | None:
    return None


@check_ssl_and_init.register(MatillionConnection)
def _(connection) -> SSLManager | None:
    service_connection = cast(MatillionConnection, connection)  # noqa: TC006
    if service_connection.connection and hasattr(service_connection.connection, "sslConfig"):
        ssl: verifySSLConfig.SslConfig | None = service_connection.connection.sslConfig
        if ssl and isinstance(ssl.root.caCertificate, SecretStr):
            ssl_dict: dict[str, CustomSecretStr | None] = {"ca": ssl.root.caCertificate}
            return SSLManager(**ssl_dict)
    return None


@check_ssl_and_init.register(cls=SalesforceConnection)
def _(connection) -> SSLManager | None:
    service_connection = cast(SalesforceConnection, connection)  # noqa: TC006
    ssl: verifySSLConfig.SslConfig | None = service_connection.sslConfig
    if ssl and ssl.root.caCertificate:
        ssl_dict: dict[str, CustomSecretStr | None] = {"ca": ssl.root.caCertificate}
        if (ssl.root.sslCertificate) and (ssl.root.sslKey):
            ssl_dict["cert"] = ssl.root.sslCertificate
            ssl_dict["key"] = ssl.root.sslKey
        return SSLManager(**ssl_dict)
    return None


@check_ssl_and_init.register(MysqlConnection)
@check_ssl_and_init.register(DorisConnection)
@check_ssl_and_init.register(StarRocksConnection)
def _(connection):
    service_connection = cast(MysqlConnection | DorisConnection | StarRocksConnection, connection)  # noqa: TC006
    ssl: verifySSLConfig.SslConfig | None = service_connection.sslConfig
    if ssl and (ssl.root.caCertificate or ssl.root.sslCertificate or ssl.root.sslKey):
        return SSLManager(
            ca=ssl.root.caCertificate,
            cert=ssl.root.sslCertificate,
            key=ssl.root.sslKey,
        )
    return None


@check_ssl_and_init.register(MssqlConnection)
def _(connection):
    service_connection = cast(MssqlConnection, connection)  # noqa: TC006
    ssl: verifySSLConfig.SslConfig | None = service_connection.sslConfig or verifySSLConfig.SslConfig(
        **{"caCertificate": None}  # noqa: PIE804
    )
    return SSLManager(
        ca=ssl.root.caCertificate,
        cert=ssl.root.sslCertificate,
        key=ssl.root.sslKey,
    )


@check_ssl_and_init.register(MongoDBConnection)
def _(connection):
    service_connection = cast(MysqlConnection | DorisConnection, connection)  # noqa: TC006
    ssl: verifySSLConfig.SslConfig | None = service_connection.sslConfig
    if ssl and ssl.root.sslCertificate:
        raise ValueError(
            "MongoDB connection does not support SSL certificate. Only CA certificate is supported.\n"
            "More information about configuring MongoDB connection can be found at:\n"
            "https://www.mongodb.com/docs/manual/tutorial/configure-ssl-clients/#mongodb-shell"
        )
    if ssl and (ssl.root.caCertificate or ssl.root.sslKey):
        return SSLManager(
            ca=ssl.root.caCertificate,
            key=ssl.root.sslKey,
        )
    return None


@check_ssl_and_init.register(KafkaConnection)
def _(connection, *args, **kwargs):

    service_connection: KafkaConnection = cast(KafkaConnection, connection)  # noqa: TC006
    ssl_consumer_config: verifySSLConfig.SslConfig | None = service_connection.consumerConfigSSL
    ssl_schema_registry: verifySSLConfig.SslConfig | None = service_connection.schemaRegistrySSL

    ssl_consumer_config_dict = {}

    if ssl_consumer_config:
        ssl_consumer_config_dict = {
            "ca_consumer_config": ssl_consumer_config.root.caCertificate,
            "cert_consumer_config": ssl_consumer_config.root.sslCertificate,
            "key_consumer_config": ssl_consumer_config.root.sslKey,
        }
    ssl_schema_registry_dict = {}

    if ssl_schema_registry:
        ssl_schema_registry_dict = {
            "ca_schema_registry": ssl_schema_registry.root.caCertificate,
            "cert_schema_registry": ssl_schema_registry.root.sslCertificate,
            "key_schema_registry": ssl_schema_registry.root.sslKey,
        }
    if ssl_consumer_config_dict or ssl_schema_registry_dict:
        return SSLManager(**ssl_consumer_config_dict, **ssl_schema_registry_dict)
    return None


@check_ssl_and_init.register(PostgresConnection)
@check_ssl_and_init.register(RedshiftConnection)
@check_ssl_and_init.register(GreenplumConnection)
def _(connection):
    connection = cast(
        PostgresConnection | RedshiftConnection | GreenplumConnection,  # noqa: TC006
        connection,
    )
    # Previously only caCertificate was extracted, causing sslCertificate and sslKey
    # to be silently dropped. All three are now passed so setup_ssl can forward
    # sslcert and sslkey to psycopg2 for mutual TLS authentication.
    ssl = connection.sslConfig
    if connection.sslMode:
        return SSLManager(
            ca=ssl.root.caCertificate if ssl else None,
            cert=ssl.root.sslCertificate if ssl else None,
            key=ssl.root.sslKey if ssl else None,
        )
    return None


@check_ssl_and_init.register(CassandraConnection)
def _(connection):
    service_connection = cast(CassandraConnection, connection)  # noqa: TC006
    ssl: verifySSLConfig.SslConfig | None = service_connection.sslConfig
    if ssl and (ssl.root.caCertificate or ssl.root.sslCertificate or ssl.root.sslKey):
        return SSLManager(ca=ssl.root.caCertificate, cert=ssl.root.sslCertificate, key=ssl.root.sslKey)
    return None


@check_ssl_and_init.register(HiveConnection)
def _(connection):
    service_connection = cast(HiveConnection, connection)  # noqa: TC006
    if hasattr(service_connection, "useSSL") and service_connection.useSSL:  # noqa: SIM102
        # Check if SSL config is provided in sslConfig (following MySQL pattern)
        if hasattr(service_connection, "sslConfig") and service_connection.sslConfig:  # noqa: SIM102
            if (
                service_connection.sslConfig.root.caCertificate
                or service_connection.sslConfig.root.sslCertificate
                or service_connection.sslConfig.root.sslKey
            ):
                return SSLManager(
                    ca=service_connection.sslConfig.root.caCertificate,
                    cert=service_connection.sslConfig.root.sslCertificate,
                    key=service_connection.sslConfig.root.sslKey,
                )
    return None


@check_ssl_and_init.register(Db2Connection)
def _(connection):
    service_connection = cast(Db2Connection, connection)  # noqa: TC006
    if service_connection.sslMode and service_connection.sslMode != SslMode.disable:
        ssl: verifySSLConfig.SslConfig | None = service_connection.sslConfig
        if ssl and (ssl.root.caCertificate or ssl.root.sslCertificate or ssl.root.sslKey):
            return SSLManager(
                ca=ssl.root.caCertificate,
                cert=ssl.root.sslCertificate,
                key=ssl.root.sslKey,
            )
    return None


def get_ssl_connection(service_config):
    ssl_manager = None
    try:
        # To be cleaned up as part of https://github.com/open-metadata/OpenMetadata/issues/15913
        ssl_manager: SSLManager = check_ssl_and_init(service_config)
        if ssl_manager:
            service_config = ssl_manager.setup_ssl(service_config)
    except Exception:
        logger.debug("Failed to setup SSL for the connection")
        logger.debug(traceback.format_exc())
        if ssl_manager:
            ssl_manager.cleanup_temp_files()
    try:
        return get_connection(service_config)
    except Exception:
        if ssl_manager:
            try:
                ssl_manager.cleanup_temp_files()
            except Exception:
                logger.warning("Failed to remove SSL files after client construction failed", exc_info=True)
        raise
