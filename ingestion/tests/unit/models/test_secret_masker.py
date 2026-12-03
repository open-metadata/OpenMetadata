#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Every secret value ingestion holds or resolves is masked in every log line."""

import io
import json
import logging
import pickle
import traceback
from urllib.parse import quote_plus

import pytest

from metadata.generated.schema.entity.services.connections.connectionBasicType import (
    ConnectionArguments,
)
from metadata.generated.schema.entity.services.connections.database.common.basicAuth import (
    BasicAuth,
)
from metadata.generated.schema.entity.services.connections.database.mysqlConnection import (
    MysqlConnection,
)
from metadata.generated.schema.security.secrets.secretsManagerClientLoader import (
    SecretsManagerClientLoader,
)
from metadata.generated.schema.security.secrets.secretsManagerProvider import (
    SecretsManagerProvider,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import Source
from metadata.ingestion.connections.builders import (
    get_connection_args_common,
    get_connection_url_common,
)
from metadata.ingestion.models import secret_masker
from metadata.ingestion.models.custom_pydantic import CustomSecretStr
from metadata.ingestion.models.secret_masker import (
    MIN_MASKED_LENGTH,
    SECRET_MASK,
    register_secret,
)
from metadata.utils.secrets.secrets_manager import SecretsManager
from metadata.utils.secrets.secrets_manager_factory import SecretsManagerFactory
from metadata.utils.singleton import Singleton
from metadata.utils.ssl_manager import _nest_pymysql_ssl_options

PASSWORD = "synthetic-pw/with@url+chars"
LOGGER = "metadata.test_secret_masker"


def own_records(caplog) -> list[logging.LogRecord]:
    """This test's records only: an earlier test may leave the `metadata` loggers at INFO."""
    return [record for record in caplog.records if record.name == LOGGER]


def own_messages(caplog) -> list[str]:
    return [record.getMessage() for record in own_records(caplog)]


def mysql_connection(password: str = PASSWORD) -> MysqlConnection:
    return MysqlConnection(username="user", authType=BasicAuth(password=password), hostPort="localhost:3306")


class FailingSource(Source):
    """A source whose driver echoes the password back in its error, as some drivers do."""

    def __init__(self, connection: MysqlConnection):
        super().__init__()
        self.connection = connection

    def _iter(self):
        password = self.connection.authType.password.get_secret_value()
        raise ConnectionError(f"Access denied for user 'user'@'localhost' (using password: '{password}')")
        yield Either()  # pylint: disable=unreachable

    def prepare(self):
        pass

    def test_connection(self):
        pass

    def close(self):
        pass

    @classmethod
    def create(cls, config_dict, metadata, pipeline_name=None):
        raise NotImplementedError


def fail_with(message: str):
    raise RuntimeError(message)


class _ReadableSecretsManager(SecretsManager):
    def __init__(self, values: dict[str, str]):
        super().__init__()
        self.values = values

    def get_string_value(self, secret_id: str) -> str:
        return self.values[secret_id]


@pytest.fixture
def stream_handler():
    """A handler attached after the secrets registered, on a logger that does not propagate."""
    stream = io.StringIO()
    handler = logging.StreamHandler(stream)
    handler.setFormatter(logging.Formatter("%(message)s"))
    logger = logging.getLogger("third_party.driver")
    logger.propagate = False
    logger.setLevel(logging.DEBUG)
    logger.addHandler(handler)
    yield logger, stream
    logger.removeHandler(handler)


def test_a_source_error_holding_the_password_is_masked_in_the_message_and_the_traceback(caplog):
    source = FailingSource(mysql_connection())

    with caplog.at_level(logging.DEBUG, logger="metadata"):
        assert list(source.run()) == []

    traceback_records = [record for record in caplog.records if "Traceback" in record.getMessage()]
    assert traceback_records, "the step logs the traceback at debug"
    assert f"using password: '{SECRET_MASK}'" in caplog.text
    assert PASSWORD not in caplog.text
    assert source.status.failures, "the run still records the failure"


def test_a_logged_exception_is_masked_in_its_traceback(caplog):
    password = mysql_connection().authType.password.get_secret_value()

    with caplog.at_level(logging.INFO, logger=LOGGER):
        try:
            fail_with(f"connect failed with {password}")
        except RuntimeError:
            logging.getLogger(LOGGER).exception("Could not connect")

    (record,) = own_records(caplog)
    assert f"RuntimeError: connect failed with {SECRET_MASK}" in record.exc_text
    assert record.exc_info is None, "a handler formatting the exception itself would print it unmasked"
    assert PASSWORD not in caplog.text


def test_a_formatted_traceback_in_the_message_is_masked(caplog):
    password = mysql_connection().authType.password.get_secret_value()

    with caplog.at_level(logging.DEBUG, logger=LOGGER):
        try:
            fail_with(password)
        except RuntimeError:
            logging.getLogger(LOGGER).debug(traceback.format_exc())

    assert f"RuntimeError: {SECRET_MASK}" in caplog.text
    assert PASSWORD not in caplog.text


def test_the_url_encoded_password_in_a_connection_url_is_masked(caplog):
    url = get_connection_url_common(mysql_connection())
    assert quote_plus(PASSWORD) in url

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Connecting to %s", url)

    assert f"user:{SECRET_MASK}@localhost:3306" in caplog.text
    assert quote_plus(PASSWORD) not in caplog.text


def test_a_handler_added_after_startup_on_a_logger_that_does_not_propagate_gets_masked_text(stream_handler):
    mysql_connection()
    logger, stream = stream_handler

    logger.error("driver said: %s", PASSWORD)

    assert stream.getvalue() == f"driver said: {SECRET_MASK}\n"


def test_a_value_resolved_from_a_secret_reference_is_masked(caplog, secrets_manager):
    resolved = "synthetic-value-from-the-vault"
    secrets_manager.secrets_manager = _ReadableSecretsManager({"/vault/db/password": resolved})

    assert CustomSecretStr("secret:/vault/db/password").get_secret_value() == resolved
    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Login rejected for %s, read from %s", resolved, "secret:/vault/db/password")

    assert own_messages(caplog) == [f"Login rejected for {SECRET_MASK}, read from secret:/vault/db/password"], (
        "the reference itself is not a secret and stays readable"
    )


@pytest.fixture
def secrets_manager():
    """Install a secrets manager on the factory singleton, and clear it afterwards."""
    Singleton.clear_all()
    factory = SecretsManagerFactory(SecretsManagerProvider.db, SecretsManagerClientLoader.noop)
    yield factory
    Singleton.clear_all()


def test_a_secret_value_under_the_db_provider_is_masked(caplog, secrets_manager):
    literal = "secret:literal-db-password"

    assert CustomSecretStr(literal).get_secret_value() == literal
    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Login rejected for %s", literal)

    assert own_messages(caplog)[0] == f"Login rejected for {SECRET_MASK}"


def test_a_connection_built_without_validation_registers_its_secret_when_read(caplog):
    connection = MysqlConnection.model_construct(
        username="user", authType=BasicAuth.model_construct(password=CustomSecretStr(PASSWORD)), hostPort="h:1"
    )
    secret_masker.clear_registered_secrets()

    password = connection.authType.password.get_secret_value()
    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info(password)

    assert own_messages(caplog)[0] == SECRET_MASK


def test_connection_arguments_are_not_masked_but_a_reference_among_them_is(caplog, secrets_manager):
    resolved = "synthetic-argument-from-the-vault"
    secrets_manager.secrets_manager = _ReadableSecretsManager({"/vault/token": resolved})
    connection = MysqlConnection(
        username="user",
        authType=BasicAuth(password=PASSWORD),
        hostPort="localhost:3306",
        connectionArguments={"http_scheme": "https", "charset": "utf8mb4", "token": "secret:/vault/token"},
    )

    arguments = get_connection_args_common(connection)
    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Fetching https://host charset utf8mb4 with %s", arguments["token"])

    assert arguments["token"] == resolved
    assert own_messages(caplog)[0] == f"Fetching https://host charset utf8mb4 with {SECRET_MASK}"


def test_an_ssl_key_password_among_the_connection_arguments_is_masked(caplog):
    connection = mysql_connection()
    connection.connectionArguments = ConnectionArguments(root={"ssl_key_password": "synthetic-key-password"})
    secret_masker.clear_registered_secrets()

    ssl_args = {}
    _nest_pymysql_ssl_options(get_connection_args_common(connection), ssl_args)
    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("SSL key password %s", ssl_args["password"])

    assert own_messages(caplog)[0] == f"SSL key password {SECRET_MASK}"


class _Unprintable:
    def __str__(self):
        raise RuntimeError("no text")


def test_an_argument_that_cannot_be_printed_never_makes_the_log_call_raise(caplog):
    mysql_connection()

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Value %s next to %s", _Unprintable(), PASSWORD)

    (record,) = own_records(caplog)
    assert record.args == ("<unprintable _Unprintable>", SECRET_MASK)


def test_a_record_that_cannot_be_masked_is_withheld(caplog, monkeypatch):
    mysql_connection()

    def broken(record):
        raise RuntimeError("masking failed")

    monkeypatch.setattr(secret_masker, "mask_record", broken)
    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Password is %s", PASSWORD)

    assert own_messages(caplog) == ["A log record was withheld: it could not be checked for secret values"]


def test_a_connection_loaded_from_the_api_registers_its_secrets(caplog):
    payload = json.dumps(
        {"type": "Mysql", "username": "user", "authType": {"password": PASSWORD}, "hostPort": "localhost:3306"}
    )
    MysqlConnection.model_validate_json(payload)

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Service response: %s", payload)

    assert PASSWORD not in caplog.text
    assert SECRET_MASK in caplog.text


def test_a_connection_unpickled_in_another_process_registers_its_secrets(caplog):
    pickled = pickle.dumps(mysql_connection())
    secret_masker.clear_registered_secrets()

    pickle.loads(pickled)
    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info(PASSWORD)

    assert own_messages(caplog)[0] == SECRET_MASK


@pytest.mark.parametrize("value", ["a", "ab", "abc", "x" * (MIN_MASKED_LENGTH - 1)])
def test_short_values_are_not_masked(caplog, value):
    mysql_connection(password=value)

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("token=%s", value)

    assert own_messages(caplog)[0] == f"token={value}"


def test_a_value_of_the_minimum_length_is_masked(caplog):
    value = "y" * MIN_MASKED_LENGTH
    mysql_connection(password=value)

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("token=%s", value)

    assert own_messages(caplog)[0] == f"token={SECRET_MASK}"


def test_a_secret_reference_is_not_registered_as_a_value(caplog):
    CustomSecretStr("secret:/vault/db/password")

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Reading secret:/vault/db/password")

    assert own_messages(caplog)[0] == "Reading secret:/vault/db/password"


def test_a_record_without_a_secret_keeps_its_message_and_arguments(caplog):
    mysql_connection()

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Processed %d tables in %s", 3, "schema")

    (record,) = own_records(caplog)
    assert record.msg == "Processed %d tables in %s"
    assert record.args == (3, "schema")


def test_the_oldest_value_is_dropped_past_the_cap(monkeypatch, caplog):
    monkeypatch.setattr(secret_masker, "MAX_REGISTERED_SECRETS", 2)
    for value in ("first-secret", "second-secret", "third-secret"):
        register_secret(value)

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("first-secret second-secret third-secret")

    assert own_messages(caplog)[0] == f"first-secret {SECRET_MASK} {SECRET_MASK}"


def test_a_value_read_again_stays_masked_past_the_cap(caplog):
    """The password is registered first and read during the first half of the run only, so more
    values than the cap register after its first registration but fewer after its last read."""
    password = mysql_connection().authType.password
    for index in range(secret_masker.MAX_REGISTERED_SECRETS + 200):
        register_secret(f"other-secret-{index}")
        if index < secret_masker.MAX_REGISTERED_SECRETS // 2:
            password.get_secret_value()

    with caplog.at_level(logging.INFO, logger=LOGGER):
        logging.getLogger(LOGGER).info("Connecting with %s, then other-secret-0", PASSWORD)

    assert own_messages(caplog)[0] == f"Connecting with {SECRET_MASK}, then other-secret-0"
