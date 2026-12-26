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
Source connection handler
"""

import atexit
import os
import re
import threading
import uuid
import weakref
from functools import partial, update_wrapper
from pathlib import Path
from urllib.parse import quote_plus

from sqlalchemy import event, inspect
from sqlalchemy.engine import Engine

from metadata.generated.schema.entity.automations.workflow import (
    Workflow as AutomationWorkflow,
)
from metadata.generated.schema.entity.services.connections.database.irisConnection import (
    IrisConnection as IrisConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.database.irisConnection import (
    IrisScheme,
    IrisType,
)
from metadata.generated.schema.entity.services.connections.testConnectionResult import (
    TestConnectionResult,
)
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.connections.builders import (
    create_generic_db_connection,
    get_connection_args_common,
    get_connection_options_dict,
    get_password_secret,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.test_connections import (
    execute_inspector_func,
    test_connection_engine_step,
    test_connection_steps,
    test_query,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections_utils import kill_active_connections
from metadata.ingestion.source.database.iris.queries import (
    IRIS_CLASS_DICTIONARY_PROBE,
    IRIS_ZVERSION,
)
from metadata.utils.constants import THREE_MIN
from metadata.utils.filters import filter_by_schema
from metadata.utils.importer import MissingPluginException
from metadata.utils.secure_tempfile import remove_secret_temp_file, write_secret_temp_file
from metadata.utils.ssl_manager import SSLManager

# "IRIS for UNIX (...) 2026.1 (Build 233U) ..." or "... 2025.3.0L (Build 226U) ..."
_ZVERSION_RE = re.compile(r"\b(\d{4})\.(\d+)(?:\.(\d+))?[A-Za-z]*\s*\(Build")
_PRESET_LOCK = threading.Lock()

_SETTINGS_ENV = "ISC_SSLconfigurations"
_TLS_LOCK = threading.Lock()
# shortcut: ISC_SSLconfigurations is process-wide, so one process serves one set of TLS settings files; an
# ingestion workflow is one service per process. Upgrade if a process must hold two IRIS services with TLS.
_tls_state: dict[str, str | None] = {"file": None, "previous": None}


def get_connection_url(connection: IrisConnectionConfig) -> str:
    """
    iris://<user>:<password>@<host:port>/<namespace>[?options]

    The common builder is not used: it would put `databaseSchema` in the path, and the
    dialect reads the path as the Namespace. The Namespace is not URL-quoted because
    SQLAlchemy does not unquote the database part (`%SYS` must stay `%SYS`).
    """
    scheme = connection.scheme or IrisScheme.iris
    url = f"{scheme.value}://"
    if connection.username:
        password = get_password_secret(connection).get_secret_value()
        url += f"{quote_plus(connection.username)}:{quote_plus(password)}@"
    url += f"{connection.hostPort}/{connection.namespace}"
    options = get_connection_options_dict(connection) or {}
    query = "&".join(f"{key}={quote_plus(value)}" for key, value in options.items() if value)
    if query:
        url += "?" + query
    return url


def preset_dialect_state(dialect, connect_args, connect_kwargs) -> None:
    """
    ADR:2026-12-17-the-iris-dialect-state-is-preset-from-plain-sql-reads: set two state attributes the official dialect
    already defines, so a
    login with only SELECT can connect and reflect. No SQL is rewritten and nothing is patched.

    - server_version_info: read with plain SQL, because the dialect's own read uses the Native API
      and needs the %Native_ClassExecution resource.
    - _dictionary_access: from a real read of %Dictionary.PropertyDefinition, because the dialect's
      %CHECKPRIV probe answers "yes" for every login.

    Runs before the first pooled connection, with the connect arguments the pool is about to use.
    Remove when the dialect fixes both defects.
    """
    if dialect.server_version_info is not None and dialect._dictionary_access is not None:
        return
    with _PRESET_LOCK:
        connection = dialect.dbapi.connect(*connect_args, **connect_kwargs)
        try:
            cursor = connection.cursor()
            if dialect.server_version_info is None:
                cursor.execute(IRIS_ZVERSION)
                version = str(cursor.fetchone()[0])
                match = _ZVERSION_RE.search(version)
                if not match:
                    raise RuntimeError(f"Unrecognized IRIS version string {version!r}")
                dialect.server_version_info = (int(match[1]), int(match[2]), int(match[3] or 0))
            if dialect._dictionary_access is None:
                try:
                    cursor.execute(IRIS_CLASS_DICTIONARY_PROBE)
                    cursor.fetchone()
                    dialect._dictionary_access = True
                except dialect.dbapi.Error:
                    dialect._dictionary_access = False
        finally:
            connection.close()


def _ssl_values(connection: IrisConnectionConfig):
    """The sslConfig body when at least one of its three fields is filled in, else None."""
    ssl = connection.sslConfig.root if connection.sslConfig else None
    if ssl and (ssl.caCertificate or ssl.sslCertificate or ssl.sslKey):
        return ssl
    return None


def drop_tls_settings_file() -> None:
    """Remove the per-process settings file and put ISC_SSLconfigurations back as it was."""
    with _TLS_LOCK:
        path, previous = _tls_state["file"], _tls_state["previous"]
        if path is None:
            return
        remove_secret_temp_file(path)
        if os.environ.get(_SETTINGS_ENV) == path:
            if previous is None:
                os.environ.pop(_SETTINGS_ENV, None)
            else:
                os.environ[_SETTINGS_ENV] = previous
        _tls_state.update(file=None, previous=None)


def _append_tls_section(section: str) -> str:
    """Append one section to the per-process settings file, creating it on first use; return its path."""
    with _TLS_LOCK:
        path = _tls_state["file"]
        if path is None:
            inherited = os.environ.get(_SETTINGS_ENV)
            # An unreadable user file raises here: silently dropping the user's sections would break their other
            # configurations.
            text = Path(inherited).read_text() if inherited else ""
            text = text if not text or text.endswith("\n") else text + "\n"
            path = str(write_secret_temp_file(text, suffix=".ini"))
            _tls_state.update(file=path, previous=inherited)
            atexit.register(drop_tls_settings_file)
        with Path(path).open("a", encoding="utf-8") as stream:
            stream.write(section)
        os.environ[_SETTINGS_ENV] = path
        return path


def prepare_tls(connection: IrisConnectionConfig) -> tuple[dict[str, str], SSLManager | None]:
    """
    TLS through the driver's `sslconfig`. The CA, certificate and key become user-only
    temp files; one section naming them is appended to the process's settings file; the section name is the
    `sslconfig` connect argument. Nothing is done without sslConfig. The caller cleans up the returned manager.
    """
    ssl = _ssl_values(connection)
    if ssl is None:
        return {}, None
    if ssl.sslCertificate and not ssl.sslKey:
        raise ValueError("SSL Key is missing: a client certificate needs its private key")
    if ssl.sslKey and not ssl.sslCertificate:
        raise ValueError("SSL Certificate is missing: a private key needs its client certificate")
    manager = SSLManager(ca=ssl.caCertificate, cert=ssl.sslCertificate, key=ssl.sslKey)
    name = f"omd_{uuid.uuid4().hex[:8]}"
    lines = [f"[{name}]", "TLSMinVersion=16", "TLSMaxVersion=32"]
    if manager.ca_file_path:
        lines += ["VerifyPeer=2", "VerifyHost=1", f"CAFile={manager.ca_file_path}"]
    else:
        lines += ["VerifyPeer=0"]  # encrypts, does not authenticate the server (documented)
    if manager.cert_file_path:
        lines += [f"CertFile={manager.cert_file_path}", f"KeyFile={manager.key_file_path}", "KeyType=2"]
    try:
        _append_tls_section("\n".join(lines) + "\n")
    except Exception:
        manager.cleanup_temp_files()
        raise
    return {"sslconfig": name}, manager


def with_timeout_hint(step, has_ssl_config: bool):
    """Wrap a Test Connection step: a bare "Communication timed out" without sslConfig often means the server requires TLS."""

    def run(*args, **kwargs):
        try:
            return step(*args, **kwargs)
        except Exception as exc:
            if has_ssl_config or "Communication timed out" not in str(exc):
                raise
            raise RuntimeError(f"{exc}. The server may require TLS: fill in the SSL settings.") from exc

    return update_wrapper(run, step, assigned=(), updated=())


def _schemas_in_scope(engine: Engine, schema_filter: FilterPattern | None) -> list:
    return [schema for schema in inspect(engine).get_schema_names() if not filter_by_schema(schema_filter, schema)]


def _check_tables(engine: Engine, schema_filter: FilterPattern | None) -> None:
    """
    A visible table or view is enough: this step is mandatory, and a Namespace may hold views only.
    See ADR:2026-12-22-iris-test-connection-passes-when-a-table-or-a-view-is-visible.
    """
    inspector = inspect(engine)
    for schema in _schemas_in_scope(engine, schema_filter):
        if inspector.get_table_names(schema) or inspector.get_view_names(schema):
            return
    raise RuntimeError(
        "No table or view is visible in any schema that passes the schema filter pattern; "
        "check the Namespace and the login's SELECT privileges"
    )


def _check_views(engine: Engine, schema_filter: FilterPattern | None) -> None:
    schemas = _schemas_in_scope(engine, schema_filter)
    if not schemas:
        raise RuntimeError("No schema passes the schema filter pattern")
    inspect(engine).get_view_names(schemas[0])


class IrisConnection(BaseConnection[IrisConnectionConfig, Engine]):
    def _get_client(self) -> Engine:
        try:
            # Imported here because the driver is an optional extra: a missing one raises MissingPluginException.
            import sqlalchemy_intersystems_iris  # noqa: F401  pylint: disable=import-outside-toplevel
        except ImportError as exc:
            raise MissingPluginException("iris") from exc

        tls_arguments, ssl_manager = prepare_tls(self.service_connection)
        if ssl_manager:
            # `close()` removes the files when the owner is closed. The framework's helpers drop the owner and keep the
            # engine, so the files also go when the engine is garbage collected or the interpreter exits. A disposed
            # engine can still open connections, so disposing does not remove them.
            self._on_close(ssl_manager.cleanup_temp_files)

        engine = create_generic_db_connection(
            connection=self.service_connection,
            get_connection_url_fn=get_connection_url,
            get_connection_args_fn=lambda connection: {**get_connection_args_common(connection), **tls_arguments},
        )
        event.listen(
            engine,
            "do_connect",
            lambda dialect, _record, args, kwargs: preset_dialect_state(dialect, args, kwargs),
        )
        if ssl_manager:
            weakref.finalize(engine, ssl_manager.cleanup_temp_files)
        return engine

    def test_connection(
        self,
        metadata: OpenMetadata,
        automation_workflow: AutomationWorkflow | None = None,
        timeout_seconds: int | None = THREE_MIN,
    ) -> TestConnectionResult:
        engine = self.client
        schema_filter = self.service_connection.schemaFilterPattern
        test_fn = {
            "CheckAccess": with_timeout_hint(
                partial(test_connection_engine_step, engine), _ssl_values(self.service_connection) is not None
            ),
            "GetSchemas": partial(execute_inspector_func, engine, "get_schema_names"),
            "GetTables": partial(_check_tables, engine, schema_filter),
            "GetViews": partial(_check_views, engine, schema_filter),
            "GetClassDictionary": partial(test_query, engine, IRIS_CLASS_DICTIONARY_PROBE),
        }
        result = test_connection_steps(
            metadata=metadata,
            test_fn=test_fn,
            service_type=(self.service_connection.type or IrisType.Iris).value,
            automation_workflow=automation_workflow,
            timeout_seconds=timeout_seconds,
        )
        kill_active_connections(engine)
        return result
