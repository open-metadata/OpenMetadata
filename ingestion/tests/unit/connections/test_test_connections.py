from contextlib import contextmanager
from unittest.mock import Mock

import pytest
from sqlalchemy import create_engine

from metadata.generated.schema.entity.services.connections.testConnectionResult import (
    StatusType,
    TestConnectionResult,
    TestConnectionStepResult,
)
from metadata.ingestion.connections.test_connections import (
    MAX_TEST_CONNECTION_ERROR_LENGTH,
    SourceConnectionException,
    raise_test_connection_exception,
)
from metadata.ingestion.connections.test_connections import (
    test_connection_engine_step as fn_test_connection_engine_step,  # renamed to avoid getting picked up as test by pytest
)


def assert_execute(engine, expected_query):
    def inner(query, *_, **__):
        assert str(query.compile(dialect=engine.dialect)) == expected_query

    return inner


def create_mock_connect(mock):
    @contextmanager
    def mock_connect(*_, **__):
        yield mock

    return mock_connect


@pytest.fixture(autouse=True, scope="function")
def bigquery(monkeypatch):
    monkeypatch.setattr(
        "sqlalchemy_bigquery._helpers.create_bigquery_client",
        Mock(),
    )


@pytest.mark.parametrize(
    "dialect,expected_test_fn",
    (
        [
            ("sqlite", "SELECT 42"),
            ("mysql+pymysql", "SELECT 42"),
            ("bigquery", "SELECT SESSION_USER()"),
            # TODO this is skipped because installing ibm_db_sa requires going through hoops
            # ("ibmi", "SELECT 42 FROM SYSIBM.SYSDUMMY1;"),
        ]
    ),
)
def test_test_connection_engine_step(dialect, expected_test_fn):
    engine = create_engine(dialect + "://")
    mock_connect = Mock()
    mock_connect.execute = assert_execute(engine, expected_test_fn)
    if dialect != "sqlite":
        engine.connect = create_mock_connect(mock_connect)
    fn_test_connection_engine_step(engine)


def _result(*steps):
    return TestConnectionResult(status=StatusType.Failed, steps=list(steps))


def test_failed_mandatory_step_raises_with_its_error():
    error = "db.example.com:5432 is not reachable: [Errno -2] Name or service not known"
    result = _result(TestConnectionStepResult(name="CheckAccess", mandatory=True, passed=False, errorLog=error))
    with pytest.raises(SourceConnectionException) as raised:
        raise_test_connection_exception(result)
    assert str(raised.value) == f"Failed to run the test connection step: CheckAccess: {error}"


def test_failed_mandatory_step_error_is_capped():
    error = "x" * (MAX_TEST_CONNECTION_ERROR_LENGTH + 1)
    result = _result(TestConnectionStepResult(name="CheckAccess", mandatory=True, passed=False, errorLog=error))
    with pytest.raises(SourceConnectionException) as raised:
        raise_test_connection_exception(result)
    assert str(raised.value).endswith(": " + "x" * MAX_TEST_CONNECTION_ERROR_LENGTH)


def test_failed_mandatory_step_without_error_names_the_step():
    result = _result(TestConnectionStepResult(name="CheckAccess", mandatory=True, passed=False))
    with pytest.raises(SourceConnectionException, match=r"^Failed to run the test connection step: CheckAccess$"):
        raise_test_connection_exception(result)
