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
"""Owned workspaces in the real tenant are removed on success and on setup failure."""

import pytest

from . import source as source_module
from .source import fresh_powerbi_workspace, owned_workspace_names


def test_workspace_is_removed_after_use(powerbi_instance):
    api = powerbi_instance.api
    with fresh_powerbi_workspace(powerbi_instance) as workspace:
        assert workspace.name in owned_workspace_names(api)
    assert workspace.name not in owned_workspace_names(api)
    assert not workspace.active


def test_setup_failure_removes_created_workspace(powerbi_instance, monkeypatch):
    create = source_module._create_content
    created = []

    def fail_after_create(workspace, instance):
        created.append(workspace.name)
        create(workspace, instance)
        raise RuntimeError("injected setup failure")

    monkeypatch.setattr(source_module, "_create_content", fail_after_create)
    with pytest.raises(RuntimeError, match="injected setup failure"), fresh_powerbi_workspace(powerbi_instance):
        pytest.fail("Setup should not yield")
    assert created
    assert created[0] not in owned_workspace_names(powerbi_instance.api)
