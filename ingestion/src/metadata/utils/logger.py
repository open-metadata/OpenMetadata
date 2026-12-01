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
Module centralising logger configs
"""

import json
import logging
import os
import re
from copy import deepcopy
from datetime import datetime, timezone
from enum import Enum
from functools import singledispatch
from types import DynamicClassAttribute
from typing import Any

from metadata.data_quality.api.models import (
    TableAndTests,
    TestCaseResultResponse,
    TestCaseResults,
)
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.datacontract.dataContractResult import (
    DataContractResult,
)
from metadata.generated.schema.type.queryParserData import QueryParserData
from metadata.generated.schema.type.tableQuery import TableQueries
from metadata.ingestion.api.models import Entity
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.models.life_cycle import OMetaLifeCycleData
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.ometa_lineage import OMetaFQNLineageRequest
from metadata.ingestion.models.patch_request import PatchRequest
from metadata.ingestion.models.pipeline_status import OMetaPipelineStatus
from metadata.ingestion.models.user import OMetaUserProfile
from metadata.ingestion.ometa.utils import model_str

METADATA_LOGGER = "metadata"
# collate-data-diff logs a long Table Diff's progress here, at INFO: about once a minute, and when it completes
DATA_DIFF_PROGRESS_LOGGER = "data_diff.progress"
BASE_LOGGING_FORMAT = "[%(asctime)s] %(levelname)-8s {%(name)s:%(module)s:%(lineno)d} - %(message)s"
LOG_FORMAT_ENV_VAR = "OPENMETADATA_LOG_FORMAT"
LOG_FORMAT_TEXT = "text"
LOG_FORMAT_JSON = "json"
SUPPORTED_LOG_FORMATS = (LOG_FORMAT_TEXT, LOG_FORMAT_JSON)


_ANSI_ESCAPE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")


def _strip_ansi(text: str) -> str:
    """Terminal colour codes mean nothing to a log collector; they only show up as \\u001b noise in JSON"""
    return _ANSI_ESCAPE.sub("", text)


class JsonLogFormatter(logging.Formatter):
    """
    Render each record as a single-line JSON object so log collectors can parse it
    without multiline or regex rules. ANSI colour codes are stripped from the text.
    When an OpenTelemetry span is active, its trace_id/span_id are added so logs can
    be correlated with traces.
    """

    def format(self, record: logging.LogRecord) -> str:
        payload: dict[str, Any] = {
            "timestamp": datetime.fromtimestamp(record.created, tz=timezone.utc).isoformat(timespec="milliseconds"),
            "level": record.levelname,
            "logger": record.name,
            "module": record.module,
            "line": record.lineno,
            "message": _strip_ansi(record.getMessage()),
        }
        if record.exc_info:
            payload["exception"] = _strip_ansi(self.formatException(record.exc_info))
        if record.stack_info:
            payload["stack"] = _strip_ansi(self.formatStack(record.stack_info))
        payload.update(_current_trace_context())
        return json.dumps(payload, default=str)


def _current_trace_context() -> dict[str, str]:
    """trace_id/span_id of the active span, empty when OpenTelemetry is absent or no span is recording"""
    try:
        from opentelemetry import trace  # pylint: disable=import-outside-toplevel
    except ImportError:
        return {}
    context = trace.get_current_span().get_span_context()
    if not context.is_valid:
        return {}
    return {"trace_id": format(context.trace_id, "032x"), "span_id": format(context.span_id, "016x")}


def configure_log_format(log_format: str | None = None) -> str:
    """
    Apply the `text` or `json` format to the root logger handlers.

    :param log_format: `text` or `json`. Defaults to the OPENMETADATA_LOG_FORMAT env var, then `text`.
    :return: the format applied. An unsupported value is reported and `text` is used.
    """
    requested = (log_format or os.getenv(LOG_FORMAT_ENV_VAR) or LOG_FORMAT_TEXT).strip().lower()
    applied = requested
    if requested not in SUPPORTED_LOG_FORMATS:
        applied = LOG_FORMAT_TEXT
        logging.getLogger(METADATA_LOGGER).warning(
            "Unsupported log format [%s]; expected one of %s. Using [%s].",
            requested,
            ", ".join(SUPPORTED_LOG_FORMATS),
            applied,
        )

    formatter: logging.Formatter = (
        JsonLogFormatter()
        if applied == LOG_FORMAT_JSON
        else logging.Formatter(BASE_LOGGING_FORMAT, datefmt="%Y-%m-%d %H:%M:%S")
    )
    for handler in logging.getLogger().handlers:
        handler.setFormatter(formatter)
    return applied


def apply_requested_log_format() -> str | None:
    """
    Apply OPENMETADATA_LOG_FORMAT when it is set, and leave the root handlers alone when it is not.

    A host application such as Airflow installs its own root handler and formatter before importing
    `metadata`; `basicConfig()` never touches it, so neither may the default text format.

    :return: the format applied, or None when none was requested
    """
    if not os.getenv(LOG_FORMAT_ENV_VAR):
        return None
    return configure_log_format()


logging.basicConfig(format=BASE_LOGGING_FORMAT, datefmt="%Y-%m-%d %H:%M:%S")
apply_requested_log_format()

REDACTED_KEYS = {"serviceConnection", "securityConfig"}


class Loggers(Enum):
    """
    Enum for loggers
    """

    OMETA = "OMetaAPI"
    CLI = "Metadata"
    PROFILER = "Profiler"
    SAMPLER = "Sampler"
    PII = "PII"
    INGESTION = "Ingestion"
    UTILS = "Utils"
    GREAT_EXPECTATIONS = "GreatExpectations"
    PROFILER_INTERFACE = "ProfilerInterface"
    TEST_SUITE = "TestSuite"
    QUERY_RUNNER = "QueryRunner"
    APP = "App"
    REVERSE_INGESTION = "ReverseIngestion"
    DIAGNOSTICS = "Diagnostics"

    @DynamicClassAttribute
    def value(self):
        """Centralize the metadata logger under `metadata.NAME`"""
        # Disabling linting, false positive as it does not find _value_
        return METADATA_LOGGER + "." + self._value_  # pylint: disable=no-member


class ANSI(Enum):
    BRIGHT_RED = "\u001b[31;1m"
    BOLD = "\u001b[1m"
    BRIGHT_CYAN = "\u001b[36;1m"
    YELLOW = "\u001b[33;1m"
    GREEN = "\u001b[32;1m"
    ENDC = "\033[0m"
    BLUE = "\u001b[34;1m"
    MAGENTA = "\u001b[35;1m"


def ometa_logger():
    """
    Method to get the OMETA logger
    """

    return logging.getLogger(Loggers.OMETA.value)


def cli_logger():
    """
    Method to get the CLI logger
    """

    return logging.getLogger(Loggers.CLI.value)


def profiler_logger():
    """
    Method to get the PROFILER logger
    """

    return logging.getLogger(Loggers.PROFILER.value)


def sampler_logger():
    """
    Method to get the SAMPLER logger
    """

    return logging.getLogger(Loggers.SAMPLER.value)


def pii_logger():
    """
    Method to get the PROFILER logger
    """

    return logging.getLogger(Loggers.PII.value)


def test_suite_logger():
    """
    Method to get the TEST SUITE logger
    """

    return logging.getLogger(Loggers.TEST_SUITE.value)


def profiler_interface_registry_logger():
    """
    Method to get the PROFILER INTERFACE logger
    """

    return logging.getLogger(Loggers.PROFILER_INTERFACE.value)


def ingestion_logger():
    """
    Method to get the INGESTION logger
    """

    return logging.getLogger(Loggers.INGESTION.value)


def reverse_ingestion_logger():
    """
    Method to get the REVERSE INGESTION logger
    """

    return logging.getLogger(Loggers.REVERSE_INGESTION.value)


def utils_logger():
    """
    Method to get the UTILS logger
    """

    return logging.getLogger(Loggers.UTILS.value)


def great_expectations_logger():
    """
    Method to get the GREAT EXPECTATIONS logger
    """

    return logging.getLogger(Loggers.GREAT_EXPECTATIONS.value)


def app_logger():
    """
    Method to get the APP logger
    """

    return logging.getLogger(Loggers.APP.value)


def query_runner_logger():
    """
    Method to get the QUERY_RUNNER logger
    """

    return logging.getLogger(Loggers.QUERY_RUNNER.value)


def diag_logger():
    """
    Method to get the DIAGNOSTICS logger.

    The diagnostics subsystem (heartbeats, watchdog warnings,
    non-signal-context dumps) emits through this logger so output is
    picked up by whatever handlers the workflow has configured —
    console, StreamableLogHandler (S3), file, etc. Signal-handler
    paths still write to raw stderr because Python's logging module is
    not signal-safe (per-handler RLocks).
    """

    return logging.getLogger(Loggers.DIAGNOSTICS.value)


def set_loggers_level(level: int | str = logging.INFO):
    """
    Set all loggers levels
    :param level: logging level
    """
    logging.getLogger(METADATA_LOGGER).setLevel(level)
    # data-diff's other loggers stay quiet below the root logger's WARNING: they log every segment
    logging.getLogger(DATA_DIFF_PROGRESS_LOGGER).setLevel(level)


def log_ansi_encoded_string(
    color: ANSI | None = None,
    bold: bool = False,
    message: str = "",
    level=logging.INFO,
):
    utils_logger().log(
        level=level,
        msg=f"{ANSI.BOLD.value if bold else ''}{color.value if color else ''}{message}{ANSI.ENDC.value}",
    )


@singledispatch
def get_log_name(record: Entity) -> str | None:
    try:
        if hasattr(record, "name"):
            return f"{type(record).__name__} [{getattr(record, 'name').root}]"  # noqa: B009
        if hasattr(record, "table") and hasattr(record.table, "name"):
            return f"{type(record).__name__} [{record.table.name.root}]"
        return f"{type(record).__name__} [{record.entity.name.root}]"
    except Exception:
        return str(record)


@get_log_name.register
def _(record: OMetaTagAndClassification) -> str:
    """
    Given a LineageRequest, parse its contents to return
    a string that we can log
    """
    name = record.fqn.root if record.fqn else record.classification_request.name.root
    return f"{type(record).__name__} [{name}]"


@get_log_name.register
def _(record: AddLineageRequest) -> str:
    """
    Given a LineageRequest, parse its contents to return
    a string that we can log
    """

    from_entity = record.edge.fromEntity
    type_ = from_entity.type

    # name can be informed or not
    name_str = f"name: {from_entity.name}, " if from_entity.name else ""

    if from_entity.id:
        identifier = f"id: {model_str(from_entity.id)}"
    elif from_entity.fullyQualifiedName:
        identifier = f"fullyQualifiedName: {model_str(from_entity.fullyQualifiedName)}"
    else:
        identifier = "unresolved reference"

    return f"{type_} [{name_str}{identifier}]"


@get_log_name.register
def _(record: OMetaFQNLineageRequest) -> str:
    return (
        f"{type(record).__name__} "
        f"[{record.from_entity_type}: {record.from_entity_fqn} -> {record.to_entity_type}: {record.to_entity_fqn}]"
    )


@get_log_name.register
def _(record: Barrier) -> None:
    """A Barrier is a control record, not an ingested asset.

    Returning None keeps it out of Status.scanned, which would otherwise report the
    flush as a scanned record and inflate the connector's record count.
    """
    return


@get_log_name.register
def _(record: DeleteEntity) -> str:
    """
    Capture information about the deleted Entity
    """
    return f"{type(record.entity).__name__} [{record.entity.name.root}]"


@get_log_name.register
def _(record: OMetaLifeCycleData) -> str:
    """
    Capture the lifecycle changes of an Entity
    """
    return f"{record.entity.__name__} Lifecycle [{record.entity_fqn}]"


@get_log_name.register
def _(record: TableAndTests) -> str:
    if record.table:
        return f"Tests for [{record.table.fullyQualifiedName.root}]"

    return f"Test Suite [{record.executable_test_suite.name.root}]"


@get_log_name.register
def _(record: TestCaseResults) -> str:
    """We don't want to log this in the status"""
    return ",".join(set(result.testCase.name.root for result in record.test_results))  # noqa: C401


@get_log_name.register
def _(record: TestCaseResultResponse) -> str:
    return record.testCase.fullyQualifiedName.root


@get_log_name.register
def _(record: OMetaPipelineStatus) -> str:
    return f"Pipeline Status [{record.pipeline_fqn}]"


@get_log_name.register
def _(record: PatchRequest) -> str:
    """Get the log of the new entity"""
    return get_log_name(record.new_entity)


@get_log_name.register
def _(record: TableQueries) -> str:
    """Get the log of the TableQuery"""
    return f"Table Queries [{len(record.queries)}]"


@get_log_name.register
def _(record: QueryParserData) -> str:
    """Get the log of the ParsedData"""
    return f"Usage ParsedData [{len(record.parsedData)}]"


@get_log_name.register
def _(record: DataContractResult) -> str:
    """Get the log of the DataContractResult"""
    return f"DataContractResult for [{record.dataContractFQN.root}]; status: {record.contractExecutionStatus.value}]"


@get_log_name.register
def _(record: OMetaUserProfile) -> str:
    """Get the log of the new entity"""
    return (
        f"User Profile: {get_log_name(record.user)},"
        f"Teams: {record.teams if record.teams else 'None'}, \nRoles: {record.roles if record.roles else 'None'}"
    )


class StatusWarningHandler(logging.Handler):
    """
    Logging handler that intercepts WARNING-level records from our metadata
    loggers and forwards them to the workflow Status object so the final
    summary reflects the true warning count.

    Records from Status.failed() (module="status") and the Step framework
    error handling (module="step") are skipped — those are already counted
    as failures, not warnings.
    """

    _SKIP_MODULES = frozenset({"status", "step"})

    def __init__(self, status: Any) -> None:
        super().__init__(level=logging.WARNING)
        self._status = status

    def emit(self, record: logging.LogRecord) -> None:
        # Only capture WARNING; ERROR/CRITICAL are already tracked as failures by Step.run()
        if record.levelno != logging.WARNING:
            return
        if record.module in self._SKIP_MODULES:
            return
        try:
            self._status.warning(
                key=record.module,
                reason=record.getMessage(),
            )
        except Exception:  # pylint: disable=broad-except
            self.handleError(record)


def sanitize_url_credentials(message: str) -> str:
    """Mask credentials embedded in URLs (e.g., https://token@host)"""
    return re.sub(r"https://[^@]+@", "https://****@", message)


def redacted_config(config: dict[str, str | dict]) -> dict[str, str | dict]:
    config_copy = deepcopy(config)

    def traverse_and_modify(obj):
        if isinstance(obj, dict):
            for key, value in obj.items():
                if key in REDACTED_KEYS:
                    obj[key] = "REDACTED"
                else:
                    traverse_and_modify(value)
        elif isinstance(obj, list):
            for item in obj:
                traverse_and_modify(item)

    traverse_and_modify(config_copy)
    return config_copy
