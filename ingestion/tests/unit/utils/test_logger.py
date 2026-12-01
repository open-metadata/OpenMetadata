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

import json
import logging
from copy import deepcopy

import pytest

from metadata.cli.ingest import run_ingest
from metadata.utils.logger import (
    DATA_DIFF_PROGRESS_LOGGER,
    METADATA_LOGGER,
    configure_log_format,
    redacted_config,
    sanitize_url_credentials,
    set_loggers_level,
)


def test_redacted_config_masks_nested_credentials_without_mutating_input():
    example_obj = {
        "serviceConnection": {"config": {"password": "synthetic-db-password"}},
        "securityConfig": {"jwtToken": "synthetic-jwt-token"},
        "serviceName": "demo_service",
        "nested": {
            "serviceConnection": {"config": {"privateKey": "synthetic-private-key"}},
            "list": [
                {"serviceConnection": {"config": {"password": "synthetic-list-password"}}},
                {"databaseName": "demo_db"},
                [{"securityConfig": {"clientSecret": "synthetic-client-secret"}}],
                "include_tables",
                None,
                3,
            ],
        },
    }
    original = deepcopy(example_obj)

    result = redacted_config(example_obj)

    expected = {
        "serviceConnection": "REDACTED",
        "securityConfig": "REDACTED",
        "serviceName": "demo_service",
        "nested": {
            "serviceConnection": "REDACTED",
            "list": [
                {"serviceConnection": "REDACTED"},
                {"databaseName": "demo_db"},
                [{"securityConfig": "REDACTED"}],
                "include_tables",
                None,
                3,
            ],
        },
    }
    assert result == expected
    assert example_obj == original


@pytest.mark.parametrize(
    ("message", "expected"),
    [
        (
            "Authentication failed: https://synthetic-pat@dev.azure.com/org/repo",
            "Authentication failed: https://****@dev.azure.com/org/repo",
        ),
        (
            "Clone failed: https://x-oauth-basic:synthetic-token@github.com/owner/repo.git",
            "Clone failed: https://****@github.com/owner/repo.git",
        ),
        (
            "Clone failed: https://x-token-auth:synthetic-secret@gitlab.com/owner/repo.git",
            "Clone failed: https://****@gitlab.com/owner/repo.git",
        ),
        (
            "Could not fetch https://synthetic-first@example.com/repo.git; "
            "retry https://demo-user:synthetic-second@example.org/repo.git?ref=main failed",
            "Could not fetch https://****@example.com/repo.git; "
            "retry https://****@example.org/repo.git?ref=main failed",
        ),
        (
            "Repository unavailable: https://example.com/owner/repo.git?ref=main",
            "Repository unavailable: https://example.com/owner/repo.git?ref=main",
        ),
        ("no url here", "no url here"),
    ],
)
def test_sanitize_url_credentials_preserves_error_context(message, expected):
    assert sanitize_url_credentials(message) == expected


def test_ingest_debug_config_redacts_credentials_before_workflow_validation(tmp_path, caplog):
    config = {
        "source": {
            "serviceName": "demo_service",
            "serviceConnection": {"config": {"password": "synthetic-db-password"}},
        },
        "workflowConfig": {
            "openMetadataServerConfig": {
                "hostPort": "http://localhost:8585/api",
                "securityConfig": {"jwtToken": "synthetic-jwt-token"},
            }
        },
    }
    config_path = tmp_path / "workflow.json"
    config_path.write_text(json.dumps(config), encoding="utf-8")

    with caplog.at_level(logging.DEBUG, logger="metadata.Metadata"), pytest.raises(SystemExit) as exc:
        run_ingest(config_path)

    assert exc.value.code == 1
    config_messages = [
        record.getMessage() for record in caplog.records if "Using workflow config:" in record.getMessage()
    ]
    assert len(config_messages) == 1
    message = config_messages[0]
    assert "synthetic-db-password" not in message
    assert "synthetic-jwt-token" not in message
    assert "demo_service" in message
    assert "http://localhost:8585/api" in message
    assert json.loads(config_path.read_text(encoding="utf-8")) == config


@pytest.fixture
def restore_logger_levels():
    levels = {name: logging.getLogger(name).level for name in (METADATA_LOGGER, DATA_DIFF_PROGRESS_LOGGER)}
    yield
    for name, level in levels.items():
        logging.getLogger(name).setLevel(level)


@pytest.mark.parametrize("level, shown", [("DEBUG", True), ("INFO", True), ("WARN", False)])
def test_table_diff_progress_follows_the_workflow_log_level(restore_logger_levels, caplog, level, shown):
    """A long Table Diff shows its progress, which collate-data-diff logs at INFO on a logger of its own"""
    set_loggers_level(level)

    logging.getLogger(DATA_DIFF_PROGRESS_LOGGER).info(
        "Diffing a <> b: 1,000 rows compared in 0:01:00, 0 differing so far"
    )

    assert bool(caplog.records) is shown


class TestLogFormat:
    @staticmethod
    def _record(msg="hello %s", args=("world",), exc_info=None):
        return logging.LogRecord("metadata.Test", logging.INFO, __file__, 42, msg, args, exc_info)

    def test_json_formatter_emits_single_line_object(self):
        from metadata.utils.logger import JsonLogFormatter

        out = JsonLogFormatter().format(self._record("multi\nline %s", ("msg",)))
        parsed = json.loads(out)

        assert "\n" not in out
        assert parsed["message"] == "multi\nline msg"
        assert parsed["level"] == "INFO"
        assert parsed["logger"] == "metadata.Test"
        assert parsed["line"] == 42
        assert "trace_id" not in parsed

    def test_json_formatter_includes_stack_info(self):
        from metadata.utils.logger import JsonLogFormatter

        record = self._record()
        record.stack_info = "Stack (most recent call last):\n  File 'workflow.py', line 1, in run"

        parsed = json.loads(JsonLogFormatter().format(record))

        assert "File 'workflow.py'" in parsed["stack"]

    def test_json_formatter_works_without_opentelemetry(self, monkeypatch):
        import sys

        from metadata.utils.logger import JsonLogFormatter

        monkeypatch.setitem(sys.modules, "opentelemetry", None)

        parsed = json.loads(JsonLogFormatter().format(self._record()))

        assert parsed["message"] == "hello world"
        assert "trace_id" not in parsed

    def test_json_formatter_strips_ansi_colour_codes(self):
        from metadata.utils.logger import ANSI, JsonLogFormatter

        message = f"{ANSI.BOLD.value}{ANSI.BRIGHT_CYAN.value}Workflow Success %: 100.0{ANSI.ENDC.value}"
        out = JsonLogFormatter().format(self._record(message, ()))

        assert json.loads(out)["message"] == "Workflow Success %: 100.0"
        assert "u001b" not in out

    def test_json_formatter_includes_exception(self):

        from metadata.utils.logger import JsonLogFormatter

        with pytest.raises(ValueError, match="boom") as raised:
            raise ValueError("boom")
        record = self._record(exc_info=(raised.type, raised.value, raised.tb))

        assert "ValueError: boom" in json.loads(JsonLogFormatter().format(record))["exception"]

    def test_configure_log_format_switches_root_handlers(self, monkeypatch):
        from metadata.utils.logger import JsonLogFormatter

        handler = logging.StreamHandler()
        root = logging.getLogger()
        root.addHandler(handler)
        try:
            assert configure_log_format("json") == "json"
            assert isinstance(handler.formatter, JsonLogFormatter)

            monkeypatch.setenv("OPENMETADATA_LOG_FORMAT", "text")
            assert configure_log_format() == "text"
            assert not isinstance(handler.formatter, JsonLogFormatter)
        finally:
            root.removeHandler(handler)

    def test_import_time_default_leaves_host_handlers_alone(self, monkeypatch):
        """Airflow installs its own root handler before importing `metadata`; text mode must not reformat it"""
        from metadata.utils.logger import JsonLogFormatter, apply_requested_log_format

        host_formatter = logging.Formatter("airflow %(message)s")
        handler = logging.StreamHandler()
        handler.setFormatter(host_formatter)
        root = logging.getLogger()
        root.addHandler(handler)
        try:
            monkeypatch.delenv("OPENMETADATA_LOG_FORMAT", raising=False)
            assert apply_requested_log_format() is None
            assert handler.formatter is host_formatter

            monkeypatch.setenv("OPENMETADATA_LOG_FORMAT", "json")
            assert apply_requested_log_format() == "json"
            assert isinstance(handler.formatter, JsonLogFormatter)
        finally:
            root.removeHandler(handler)

    def test_configure_log_format_rejects_unknown_value(self, caplog):
        with caplog.at_level(logging.WARNING, logger=METADATA_LOGGER):
            assert configure_log_format("yaml") == "text"
        assert "Unsupported log format" in caplog.text
