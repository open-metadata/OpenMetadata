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

"""Configured settings survive individual driver builds."""

import pytest
from pydantic import BaseModel, ConfigDict, PrivateAttr

from metadata.ingestion.connections.connection import (
    BaseConnection,
    IsolatedConnection,
)
from metadata.ingestion.connections.secrets import copy_connection_settings


class Settings(BaseModel):
    model_config = ConfigDict(arbitrary_types_allowed=True, extra="allow")
    options: dict
    _private: dict = PrivateAttr(default_factory=dict)


class LiveSession:
    def __deepcopy__(self, memo):
        raise AssertionError("Live resources must not be deep-copied")


class Connection(IsolatedConnection):
    def _get_client_from_settings(self, settings):
        settings.options.setdefault("attempts", []).append("built")
        return settings


def test_copy_preserves_aliases_cycles_private_extras_and_live_resources():
    shared = []
    shared.append(shared)
    session = LiveSession()
    settings = Settings(options={"one": shared, "two": shared, "session": session}, extra={"items": []})
    settings._private["shared"] = shared
    copied = copy_connection_settings(settings)
    assert copied is not settings
    assert copied.options["one"] is copied.options["two"]
    assert copied.options["one"][0] is copied.options["one"]
    assert copied._private["shared"] is copied.options["one"]
    assert copied.options["session"] is session
    copied.extra["items"].append("new")
    assert settings.extra == {"items": []}


def test_isolated_owner_snapshots_and_rebuilds_but_caches_current_client():
    settings = Settings(options={"attempts": []})
    owner = Connection(settings)
    settings.options["attempts"].append("caller")
    owner.service_connection.options["attempts"].append("reader")
    first = owner.client
    assert owner.client is first
    assert first.options["attempts"] == ["built"]
    owner.close()
    assert owner.client is not first
    assert owner.client.options["attempts"] == ["built"]
    assert owner.service_connection.options["attempts"] == []
    with pytest.raises(AttributeError):
        owner.service_connection = settings


def test_legacy_owner_keeps_writable_settings():
    class Legacy(BaseConnection):
        def _get_client(self):
            return self.service_connection

    initial = Settings(options={})
    replacement = Settings(options={"new": True})
    owner = Legacy(initial)
    assert owner.service_connection is initial
    owner.service_connection = replacement
    assert owner.client is replacement
