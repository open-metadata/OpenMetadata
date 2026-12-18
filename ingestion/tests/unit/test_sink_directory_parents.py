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
"""Nested directories reach the server in one run, in bulk, with the default bulk batch size."""

import pytest

from metadata.generated.schema.api.data.createDirectory import CreateDirectoryRequest
from metadata.generated.schema.api.data.createFile import CreateFileRequest
from metadata.generated.schema.type.bulkOperationResult import BulkOperationResult, Response
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.sink.metadata_rest import MetadataRestSink, MetadataRestSinkConfig
from metadata.utils.fqn import quote_name


def parent_of(entity: CreateDirectoryRequest | CreateFileRequest) -> str | None:
    parent = entity.parent if isinstance(entity, CreateDirectoryRequest) else entity.directory
    return parent.root if parent else None


class FakeBulkEndpoint:
    """Answers a bulk call the way the server does: it resolves the parent directory of every
    entity in the call before it stores any, so a child whose parent is in the same call fails."""

    def __init__(self) -> None:
        self.stored: list[str] = []
        self.calls: list[list[str]] = []

    def __call__(self, entities: list[CreateDirectoryRequest | CreateFileRequest], *_, **__) -> BulkOperationResult:
        self.calls.append([entity.name.root for entity in entities])
        known = list(self.stored)
        failed = [entity for entity in entities if parent_of(entity) not in (None, *known)]
        for entity in entities:
            if entity not in failed:
                self.stored.append(f"{parent_of(entity) or entity.service.root}.{quote_name(entity.name.root)}")
        return BulkOperationResult(
            numberOfRowsProcessed=len(entities),
            numberOfRowsFailed=len(failed),
            successRequest=[],
            failedRequest=[
                Response(request=entity.name.root, message="Entity not found", status=404) for entity in failed
            ],
        )


def directory(name: str, parent: str | None) -> CreateDirectoryRequest:
    return CreateDirectoryRequest.model_validate({"name": name, "service": "svc", "parent": parent})


# A flush that holds files as well takes the bulk client's one-call-per-type path
@pytest.mark.parametrize(
    "files, file_calls",
    [
        ([], []),
        ([CreateFileRequest(name="report.csv", service="svc", directory="svc.site.library.Reports")], [["report.csv"]]),
    ],
)
def test_nested_directories_are_sent_in_bulk_one_tree_level_at_a_time(files, file_calls):
    endpoint = FakeBulkEndpoint()
    ometa = OpenMetadata.__new__(OpenMetadata)
    ometa._execute_bulk_operation = endpoint  # pyright: ignore[reportAttributeAccessIssue]
    sink = MetadataRestSink(MetadataRestSinkConfig(), ometa)

    # Depth-first, the order Google Drive yields folders: every parent comes before its children
    for name, parent in [
        ("site", None),
        ("library", "svc.site"),
        ("Release v1.2", "svc.site.library"),
        ("notes", 'svc.site.library."Release v1.2"'),
        ("Reports", "svc.site.library"),
        ("2026", "svc.site.library.Reports"),
    ]:
        assert sink.write_create_request(directory(name, parent)).left is None
    for file in files:
        assert sink.write_create_request(file).left is None
    sink.close()

    assert endpoint.calls == [["site"], ["library"], ["Release v1.2", "Reports"], ["notes", "2026"], *file_calls]
    assert len(endpoint.stored) == 6 + len(files)


def test_a_directory_whose_parent_is_not_a_valid_fqn_fails_alone():
    """The split must not fail the whole flush: the server rejects only that row, as before the split"""
    endpoint = FakeBulkEndpoint()
    ometa = OpenMetadata.__new__(OpenMetadata)
    ometa._execute_bulk_operation = endpoint  # pyright: ignore[reportAttributeAccessIssue]
    sink = MetadataRestSink(MetadataRestSinkConfig(), ometa)

    for request in [
        directory("site", None),
        directory("broken", "svc..missing"),
        CreateFileRequest(name="report.csv", service="svc", directory="svc.site"),
    ]:
        assert sink.write_create_request(request).left is None
    sink.close()

    assert endpoint.stored == ["svc.site", 'svc.site."report.csv"']
    assert len(sink.status.failures) == 1 and "broken" in sink.status.failures[0].error
