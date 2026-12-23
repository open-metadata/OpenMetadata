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
"""A classification or tag PUT that loses a concurrent create is sent once more as an update."""

from unittest.mock import MagicMock
from uuid import uuid4

import pytest
from requests import HTTPError, Response

from metadata.generated.schema.api.classification.createClassification import (
    CreateClassificationRequest,
)
from metadata.generated.schema.api.classification.createTag import CreateTagRequest
from metadata.generated.schema.api.data.createDatabase import CreateDatabaseRequest
from metadata.ingestion.ometa.client import APIError
from metadata.ingestion.ometa.ometa_api import OpenMetadata

CLASSIFICATION = CreateClassificationRequest(name="owner", description="labels")
TAG = CreateTagRequest(name="cli-e2e-v2", classification="owner", description="label")
DATABASE = CreateDatabaseRequest(name="db", service="svc")


def _api_error(status: int) -> APIError:
    response = Response()
    response.status_code = status
    return APIError({"code": status, "message": "Entity already exists"}, HTTPError(response=response))


def _metadata(*put_results) -> OpenMetadata:
    metadata = OpenMetadata.__new__(OpenMetadata)
    metadata.client = MagicMock()
    metadata.client.put.side_effect = put_results
    return metadata


def _entity(request) -> dict:
    stored = {"id": str(uuid4()), "name": request.name.root, "description": "labels"}
    if isinstance(request, CreateTagRequest):
        stored["fullyQualifiedName"] = f"owner.{request.name.root}"
    return stored


@pytest.mark.parametrize("request_", [CLASSIFICATION, TAG])
def test_a_lost_create_race_is_sent_once_more(request_):
    stored = _entity(request_)
    metadata = _metadata(_api_error(409), stored)

    entity = metadata.create_or_update(request_)

    assert str(entity.id.root) == stored["id"]
    assert metadata.client.put.call_count == 2
    assert metadata.client.put.call_args_list[0] == metadata.client.put.call_args_list[1]


def test_a_second_conflict_is_raised():
    metadata = _metadata(_api_error(409), _api_error(409))

    with pytest.raises(APIError):
        metadata.create_or_update(TAG)
    assert metadata.client.put.call_count == 2


@pytest.mark.parametrize(
    ("request_", "status"),
    [(DATABASE, 409), (TAG, 400), (CLASSIFICATION, 403)],
)
def test_other_requests_and_errors_are_not_retried(request_, status):
    metadata = _metadata(_api_error(status))

    with pytest.raises(APIError):
        metadata.create_or_update(request_)
    assert metadata.client.put.call_count == 1
