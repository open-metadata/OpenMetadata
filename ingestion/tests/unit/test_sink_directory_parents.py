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
"""Nested directories reach the server in one run with the default bulk batch size."""

from types import SimpleNamespace

from metadata.generated.schema.api.data.createDirectory import CreateDirectoryRequest
from metadata.generated.schema.type.basic import Status
from metadata.ingestion.sink.metadata_rest import MetadataRestSink, MetadataRestSinkConfig


class FakeServer:
    """Resolves a directory's parent the way the server does: only among directories already stored,
    so a bulk call cannot store a directory whose parent is in the same call."""

    def __init__(self) -> None:
        self.stored: list[str] = []

    @staticmethod
    def _fqn(request: CreateDirectoryRequest) -> str:
        return f"{request.parent.root if request.parent else request.service.root}.{request.name.root}"

    @staticmethod
    def _missing_parent(request: CreateDirectoryRequest, known: list[str]) -> str | None:
        parent = request.parent.root if request.parent else None
        return parent if parent is not None and parent not in known else None

    def create_or_update(self, request: CreateDirectoryRequest) -> CreateDirectoryRequest:
        if missing := self._missing_parent(request, self.stored):
            raise ValueError(f"Entity not found: directory {missing}")
        self.stored.append(self._fqn(request))
        return request

    def bulk_create_or_update(self, entities: list[CreateDirectoryRequest], **_) -> SimpleNamespace:
        known = list(self.stored)
        stored = [entity for entity in entities if not self._missing_parent(entity, known)]
        failed = [entity for entity in entities if self._missing_parent(entity, known)]
        self.stored += [self._fqn(entity) for entity in stored]
        return SimpleNamespace(
            status=Status.partialSuccess if failed else Status.success, successRequest=stored, failedRequest=failed
        )


def directory(name: str, parent: str | None) -> CreateDirectoryRequest:
    return CreateDirectoryRequest.model_validate({"name": name, "service": "svc", "parent": parent})


def test_a_folder_and_its_sub_folders_land_in_one_run():
    server = FakeServer()
    sink = MetadataRestSink(MetadataRestSinkConfig(), server)  # pyright: ignore[reportArgumentType]

    for name, parent in [("site", None), ("library", "svc.site"), ("folder", "svc.site.library")]:
        assert sink.write_create_request(directory(name, parent)).left is None
    sink.close()

    assert server.stored == ["svc.site", "svc.site.library", "svc.site.library.folder"]
