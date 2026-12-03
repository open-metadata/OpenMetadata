import math
import time
import unittest
from unittest.mock import patch

import pytest
import sqlalchemy as sqa
from pytest import fixture

# Ensure the DependencyContainer is initialized in every pytest-xdist worker.
# metadata/__init__.py registers critical singletons (MetricRegistry, SourceLoader,
# ProfilerResolver, etc.) into the DependencyContainer.  Without this import, xdist
# workers whose first collected test only imports sub-modules may never trigger
# __init__.py, causing @inject-decorated functions to raise DependencyNotFoundError.
import metadata  # noqa: F401
from metadata.ingestion.models.secret_masker import clear_registered_secrets

# Prevent unit tests from connecting to the OpenMetadata server.
# Three code paths trigger HTTP calls to localhost:8585:
#   1. OpenMetadata.__init__() → validate_versions() → GET /system/version
#   2. Workflow.__init__() → metadata.log_server_version() → GET /system/version
#   3. create_ometa_client() → health_check() → GET /system/version
# Unit tests don't need any — they test transformation logic.
# TODO: Once topology/workflow/profiler tests are migrated from TestCase to pytest,
#       replace these with a session-scoped fixture.
_mock_validate = patch("metadata.ingestion.ometa.ometa_api.OpenMetadata.validate_versions")
_mock_validate.start()

_mock_log_server_version = patch("metadata.ingestion.ometa.ometa_api.OpenMetadata.log_server_version")
_mock_log_server_version.start()

_mock_health = patch("metadata.ingestion.ometa.ometa_api.OpenMetadata.health_check")
_mock_health.start()


@fixture(scope="session")
def worker_id(request):
    """Fallback worker_id fixture for when pytest-xdist is not installed.

    When xdist is active, request.config.workerinput contains the worker id.
    Otherwise, return "master" (single-process mode).
    """
    if hasattr(request.config, "workerinput"):
        return request.config.workerinput["workerid"]
    return "master"


@fixture
def local_tz(monkeypatch):
    """Set the process-local timezone that a naive ``datetime.timestamp()`` reads.

    A naive-vs-aware UTC bug is numerically invisible on a UTC host, so tests
    pinning one must run under a non-UTC zone.
    """
    if not hasattr(time, "tzset"):
        pytest.skip("time.tzset is unavailable on this platform")

    def _set(tz_name: str) -> None:
        monkeypatch.setenv("TZ", tz_name)
        time.tzset()
        # tzset silently falls back to UTC when the zone can't be loaded, which
        # would let a timezone regression test pass without the fix.
        assert time.timezone != 0, f"TZ={tz_name} did not load; is tzdata installed?"

    yield _set
    monkeypatch.undo()
    time.tzset()


@fixture(autouse=True)
def forget_registered_secrets():
    """Tests share one process, and a password one test registers is masked in every log line
    after it. Each test starts with none, so a fixture password such as `password` cannot change
    what another test's log assertions see."""
    clear_registered_secrets()
    yield


@fixture(scope="session", autouse=True)
def register_sqlite_math_functions():
    """
    Register custom math functions for SQLite used in unit tests.

    SQLite doesn't have built-in SQRT function, so we register Python's math.sqrt
    to make it available for all SQLite connections in tests.

    This runs automatically for all unit tests (autouse=True) and only once
    per test session (scope="session").
    """

    def safe_sqrt(x):
        """
        Safe square root that handles floating-point precision issues.

        When computing variance using AVG(x*x) - AVG(x)*AVG(x), floating-point
        precision can result in slightly negative values (e.g., -1e-15) when
        the true variance is zero. This function treats near-zero negative
        values as zero, matching the behavior in stddev.py:254-256.
        """
        if x is None:
            return None
        if x < 0:
            if abs(x) < 1e-10:
                return 0.0
            raise ValueError(f"Cannot compute square root of negative number: {x}")
        return math.sqrt(x)

    @sqa.event.listens_for(sqa.engine.Engine, "connect")
    def register_functions(dbapi_conn, connection_record):
        if "sqlite" in str(type(dbapi_conn)):
            dbapi_conn.create_function("SQRT", 1, safe_sqrt)

    yield

    # Clean up event listener after tests
    sqa.event.remove(sqa.engine.Engine, "connect", register_functions)


def pytest_pycollect_makeitem(collector, name, obj):
    # pytest >= 8.2 instantiates every TestCase method at collection and keeps the instance
    # until that test's teardown, so work in __init__ runs for the whole suite up front, once
    # per xdist worker. Building sources there peaked the unit run at ~3.5 GB per worker and
    # OOM-killed the swapless nightly runner.
    if isinstance(obj, type) and issubclass(obj, unittest.TestCase):
        owner = next(c for c in obj.__mro__ if "__init__" in vars(c))
        if not owner.__module__.startswith("unittest"):
            pytest.fail(
                f"{obj.__qualname__} overrides TestCase.__init__ (via {owner.__qualname__}); move that setup into setUp",
                pytrace=False,
            )
    try:
        if obj.__name__ in ("TestSuiteSource", "TestSuiteInterfaceFactory"):
            return []
        if obj.__base__.__name__ in ("BaseModel", "Enum"):
            return []
    except AttributeError:
        pass
