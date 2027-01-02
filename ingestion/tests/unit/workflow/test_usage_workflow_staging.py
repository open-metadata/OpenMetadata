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
Regression tests for concurrent usage-ingestion staging isolation (#41867).

The table-usage stage clears its staging directory on startup and the
metadata-usage bulk sink removes it on close, so concurrent executions
configured with the same staging directory used to delete each other's
files. Each workflow execution must stage into its own subdirectory,
shared only between its stage and its bulk sink.
"""

from pathlib import Path

from metadata.workflow.usage import UsageWorkflow


def _workflow() -> UsageWorkflow:
    return UsageWorkflow.__new__(UsageWorkflow)


def test_stage_and_bulk_sink_share_one_execution_dir(tmp_path):
    workflow = _workflow()
    base = str(tmp_path / "usage")
    stage_config = workflow._isolate_staging_dir({"filename": base})
    bulk_sink_config = workflow._isolate_staging_dir({"filename": base})
    assert stage_config["filename"] == bulk_sink_config["filename"]
    assert Path(stage_config["filename"]).parent == Path(base)
    assert stage_config["filename"] != base


def test_concurrent_executions_get_isolated_dirs(tmp_path):
    base = str(tmp_path / "usage")
    first = _workflow()._isolate_staging_dir({"filename": base})["filename"]
    second = _workflow()._isolate_staging_dir({"filename": base})["filename"]
    assert first != second


def test_equivalent_spellings_share_one_execution_dir(tmp_path):
    workflow = _workflow()
    base = tmp_path / "usage"
    stage_config = workflow._isolate_staging_dir({"filename": str(base)})
    bulk_sink_config = workflow._isolate_staging_dir({"filename": str(base / ".")})
    assert stage_config["filename"] == bulk_sink_config["filename"]


def test_config_without_filename_is_unchanged():
    assert _workflow()._isolate_staging_dir({}) == {}


def test_different_filenames_keep_separate_stable_dirs(tmp_path):
    workflow = _workflow()
    stage_base = str(tmp_path / "stage-usage")
    sink_base = str(tmp_path / "sink-usage")
    stage_dir = workflow._isolate_staging_dir({"filename": stage_base})["filename"]
    sink_dir = workflow._isolate_staging_dir({"filename": sink_base})["filename"]
    assert stage_dir != sink_dir
    # A later call for the first base must not be desynced by the second.
    assert workflow._isolate_staging_dir({"filename": stage_base})["filename"] == stage_dir
    assert workflow._isolate_staging_dir({"filename": sink_base})["filename"] == sink_dir


def test_discard_removes_all_created_staging_dirs(tmp_path):
    workflow = _workflow()
    dirs = [
        workflow._isolate_staging_dir({"filename": str(tmp_path / name)})["filename"]
        for name in ("stage-usage", "sink-usage")
    ]
    for staging_dir in dirs:
        Path(staging_dir).mkdir(parents=True)
        (Path(staging_dir) / "staged.json").write_text("{}")
    workflow._discard_staging_dir()
    assert all(not Path(staging_dir).exists() for staging_dir in dirs)
