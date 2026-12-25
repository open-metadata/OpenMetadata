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
The data-quality step records a table that the IRIS sampler skips as a warning and no failure
(ADR:2026-12-17-iris-access-gaps-and-unsupported-features-are-warnings-never-failures). The real `TestCaseRunner` runs
on an IRIS service. Either the runner's creation raises, as the sampler's constructor does, or the real sampler refuses
the table. No IRIS.
"""

import uuid
from types import SimpleNamespace

import pytest
from sqlalchemy import create_engine

from metadata.data_quality.api.models import TestCaseResults
from metadata.data_quality.processor.test_case_runner import TestCaseRunner
from metadata.data_quality.runner import base_test_suite_source
from metadata.generated.schema.entity.data.table import Column, ColumnName, DataType, Table
from metadata.generated.schema.entity.services.connections.database.common.basicAuth import BasicAuth
from metadata.generated.schema.entity.services.connections.database.irisConnection import IrisConnection
from metadata.generated.schema.entity.services.databaseService import DatabaseConnection
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.source.database.iris.sampler import IrisSampler, IrisSamplingSkippedError
from metadata.sampler.sqlalchemy import sampler as sqa_sampler

FQN = "iris_test.USER.Clinic.Patient"
HALF = {
    "sampleConfigType": "STATIC",
    "config": {"profileSampleType": "PERCENTAGE", "profileSample": 50},
}


class _Client:
    """Answers the schema and Database lookups of the sampler's table build."""

    def __init__(self, names: dict[str, str]):
        self.names = names

    def get_by_id(self, entity, entity_id, **_kw):  # pylint: disable=unused-argument
        return SimpleNamespace(name=SimpleNamespace(root=self.names[str(getattr(entity_id, "root", entity_id))]))


def _table_and_client() -> tuple[Table, _Client]:
    schema_id, database_id = uuid.uuid4(), uuid.uuid4()
    table = Table(
        id=uuid.uuid4(),
        name="Patient",
        fullyQualifiedName=FQN,
        database=EntityReference(id=database_id, type="database", name="USER"),
        databaseSchema=EntityReference(id=schema_id, type="databaseSchema", name="Clinic"),
        columns=[Column(name=ColumnName("Id"), dataType=DataType.INT)],
    )
    return table, _Client({str(schema_id): "Clinic", str(database_id): "USER"})


def _run(error: Exception | None = None, sample: dict | None = None):
    """Run the processor on one IRIS table; with `error`, creating the test-suite runner raises it."""
    table, client = _table_and_client()
    runner = TestCaseRunner.__new__(TestCaseRunner)
    TestCaseRunner.__mro__[1].__init__(runner)
    runner.processor_config = SimpleNamespace(testCases=None)
    runner.metadata = client
    source_config = {"type": "TestSuite", "entityFullyQualifiedName": FQN}
    if sample:
        source_config["profileSampleConfig"] = sample
    runner.config = SimpleNamespace(
        source=SimpleNamespace(serviceConnection=None, sourceConfig=SimpleNamespace(config=source_config))
    )
    if error is not None:

        def refuse(_table):
            raise error

        runner.get_test_suite_runner = refuse
    service = DatabaseConnection(
        config=IrisConnection(hostPort="127.0.0.1:1", username="u", authType=BasicAuth(password="p"), namespace="USER")
    )
    record = SimpleNamespace(executable_test_suite=None, test_cases=[], table=table, service_connection=service)
    return runner.run(record), runner.status


def _assert_skipped(result, status, reason: str) -> None:
    assert result == TestCaseResults(test_results=[])
    assert status.failures == []
    (warning,) = [entry[FQN] for entry in status.warnings if FQN in entry]
    assert reason in warning


@pytest.mark.parametrize(
    "message",
    [
        "IRIS-PROFILER-UNSUPPORTED: percentage sampling is not supported on IRIS; the table was not profiled",
        "IRIS-ACCESS: cannot read profile of Clinic.Patient: [SQLCODE: <-99>:<Privilege violation>]",
    ],
    ids=["percentage", "access"],
)
def test_a_skip_is_a_warning_and_no_failure(message):
    result, status = _run(IrisSamplingSkippedError(message))
    _assert_skipped(result, status, message)


def test_the_real_sampler_refusing_a_percentage_is_a_warning_and_no_failure(monkeypatch):
    monkeypatch.setattr(IrisSampler, "_check_readable", lambda self: None)
    monkeypatch.setattr(sqa_sampler, "get_ssl_connection", lambda _config: create_engine("iris://u:p@127.0.0.1:1/USER"))
    monkeypatch.setattr(base_test_suite_source, "get_context_entities", lambda **_kw: (None, None, None))
    result, status = _run(sample=HALF)
    _assert_skipped(result, status, "percentage sampling is not supported on IRIS")
    assert len(status.warnings) == 2  # the table's own, and the sampler's one per run


def test_any_other_error_is_still_a_failure():
    result, status = _run(ValueError("a bug is not a skip"))
    assert result is None
    assert len(status.failures) == 1
    assert "a bug is not a skip" in status.failures[0].error
    assert status.warnings == []
