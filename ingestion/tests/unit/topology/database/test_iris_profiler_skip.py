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
The profiler step records a table that the IRIS sampler skips as a warning and no failure
(ADR:2026-12-17-iris-access-gaps-and-unsupported-features-are-warnings-never-failures). The real `ProfilerProcessor`
runs on a fake profiler source whose runner creation raises, as the sampler's constructor does. No IRIS.
"""

from types import SimpleNamespace

from metadata.ingestion.source.database.iris.sampler import IrisSampler, IrisSamplingSkippedError
from metadata.profiler.processor.processor import ProfilerProcessor
from metadata.profiler.source.model import ProfilerSourceAndEntity

FQN = "iris_test.USER.S.Patient"


class _Source:
    """A profiler source whose runner cannot be created; the skip hook is the IRIS sampler's own."""

    def __init__(self, error: Exception):
        self.error = error
        self.interface = SimpleNamespace(status=SimpleNamespace(records=[], failures=[]))

    def get_profiler_runner(self, entity, profiler_config):
        raise self.error

    def is_skippable_sampling_error(self, exc: Exception) -> bool:
        return IrisSampler.is_skippable_sampling_error(exc)


def _run(error: Exception):
    processor = ProfilerProcessor.__new__(ProfilerProcessor)
    ProfilerProcessor.__mro__[1].__init__(processor)
    processor.profiler_config = None
    entity = SimpleNamespace(
        name=SimpleNamespace(root="Patient"), columns=[object()], fullyQualifiedName=SimpleNamespace(root=FQN)
    )
    record = ProfilerSourceAndEntity.model_construct(profiler_source=_Source(error), entity=entity)
    result = processor.run(record)
    return result, processor.status


def test_a_percentage_skip_is_a_warning_and_no_failure():
    message = "IRIS-PROFILER-UNSUPPORTED: percentage sampling is not supported on IRIS; the table was not profiled"
    result, status = _run(IrisSamplingSkippedError(message))
    assert result is None
    assert status.failures == []
    assert len(status.warnings) == 1
    assert FQN in status.warnings[0] and message in status.warnings[0][FQN]


def test_an_access_skip_is_a_warning_and_no_failure():
    message = "IRIS-ACCESS: cannot read profile of S.Patient: <PROTECT> no SELECT privilege"
    result, status = _run(IrisSamplingSkippedError(message))
    assert result is None
    assert status.failures == []
    assert len(status.warnings) == 1
    assert FQN in status.warnings[0] and message in status.warnings[0][FQN]


def test_any_other_error_is_still_a_failure():
    result, status = _run(ValueError("a bug is not a skip"))
    assert result is None
    assert len(status.failures) == 1
    assert status.warnings == []
