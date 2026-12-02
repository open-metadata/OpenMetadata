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
from unittest.mock import patch

import pytest

from metadata.cli.common import parse_and_log_workflow_config
from metadata.cli.ingest import run_ingest
from metadata.ingestion.models.secret_masker import SECRET_MASK
from metadata.utils.logger import (
    DATA_DIFF_PROGRESS_LOGGER,
    METADATA_LOGGER,
    sanitize_url_credentials,
    set_loggers_level,
)
from metadata.workflow.metadata import MetadataWorkflow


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


def test_ingest_debug_logs_the_parsed_config_with_its_secrets_masked_before_building_the_workflow(
    restore_logger_levels, tmp_path, caplog
):
    """`metadata ingest --debug` shows the config even when building the workflow fails, and even
    though building it resets the log level to the config's own (INFO here)."""
    config = {
        "source": {
            "type": "mysql",
            "serviceName": "demo_service",
            "serviceConnection": {
                "config": {
                    "type": "Mysql",
                    "username": "demo_user",
                    "authType": {"password": "root"},
                    "hostPort": "localhost:3306",
                    "connectionArguments": {"ssl_key_password": "synthetic-key-password"},
                }
            },
            "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
        },
        "sink": {"type": "metadata-rest", "config": {}},
        "workflowConfig": {
            "openMetadataServerConfig": {
                "hostPort": "http://localhost:8585/api",
                "authProvider": "openmetadata",
                "securityConfig": {"jwtToken": "synthetic-jwt-token"},
            }
        },
    }
    config_path = tmp_path / "workflow.json"
    config_path.write_text(json.dumps(config), encoding="utf-8")
    set_loggers_level(logging.DEBUG)

    with (
        caplog.at_level(logging.DEBUG),
        patch.object(MetadataWorkflow, "post_init", side_effect=RuntimeError("source unreachable")),
        pytest.raises(SystemExit),
    ):
        run_ingest(config_path)

    (message,) = [record.getMessage() for record in caplog.records if "Using workflow config:" in record.getMessage()]
    assert f'"password": "{SECRET_MASK}"' in message, "a 4 character password is masked in the config line too"
    assert f'"jwtToken": "{SECRET_MASK}"' in message
    assert '"root"' not in message
    assert f'"connectionArguments": {{"ssl_key_password": "{SECRET_MASK}"}}' in message
    assert "synthetic-key-password" not in caplog.text
    assert "synthetic-jwt-token" not in caplog.text
    assert "demo_user" in message
    assert "http://localhost:8585/api" in message


def _workflow_config(source_type: str, connection: dict, source_config_type: str) -> dict:
    return {
        "source": {
            "type": source_type,
            "serviceName": "demo_service",
            "serviceConnection": {"config": connection},
            "sourceConfig": {"config": {"type": source_config_type}},
        },
        "sink": {"type": "metadata-rest", "config": {}},
        "workflowConfig": {
            "openMetadataServerConfig": {
                "hostPort": "http://localhost:8585/api",
                "authProvider": "openmetadata",
                "securityConfig": {"jwtToken": "synthetic-jwt-token"},
            }
        },
    }


@pytest.mark.parametrize(
    ("config", "shown"),
    [
        (
            _workflow_config(
                "trino",
                {
                    "type": "Trino",
                    "hostPort": "localhost:8080",
                    "username": "demo_user",
                    "proxies": {"https": "http://proxyuser:synthetic-proxy-pass@proxy:3128"},
                },
                "DatabaseMetadata",
            ),
            f'"proxies": {{"https": "{SECRET_MASK}"}}',
        ),
        (
            _workflow_config(
                "kafka",
                {
                    "type": "Kafka",
                    "bootstrapServers": "localhost:9092",
                    "consumerConfig": {"some.extra.setting": "synthetic-extra-value"},
                },
                "MessagingMetadata",
            ),
            f'"some.extra.setting": "{SECRET_MASK}"',
        ),
    ],
    ids=["dict-typed field", "extra key of a model"],
)
def test_the_config_line_hides_the_values_of_free_form_maps(caplog, config, shown):
    with caplog.at_level(logging.DEBUG, logger="metadata.Metadata"):
        parse_and_log_workflow_config(config)

    (message,) = [record.getMessage() for record in caplog.records if "Using workflow config:" in record.getMessage()]
    assert shown in message, "the key stays readable, its value is the mask"
    assert "synthetic-proxy-pass" not in message
    assert "synthetic-extra-value" not in message
    assert "demo_service" in message


def test_ingest_logs_no_config_it_could_not_parse(tmp_path, caplog):
    config = {"source": {"serviceConnection": {"config": {"password": "synthetic-db-password"}}}}
    config_path = tmp_path / "workflow.json"
    config_path.write_text(json.dumps(config), encoding="utf-8")

    with caplog.at_level(logging.DEBUG, logger="metadata.Metadata"), pytest.raises(SystemExit) as exc:
        run_ingest(config_path)

    assert exc.value.code == 1
    assert not [record for record in caplog.records if "Using workflow config:" in record.getMessage()]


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
