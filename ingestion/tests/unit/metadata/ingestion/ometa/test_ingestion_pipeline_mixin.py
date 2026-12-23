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
Unit tests for OMetaIngestionPipelineMixin.

Covers:
  - run_pipeline parses the trigger endpoint response as a
    PipelineServiceClientResponse instead of an IngestionPipeline.
"""

from unittest.mock import MagicMock

import pytest
from requests import HTTPError, Response

from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipelineCheckpoint import (
    IngestionPipelineCheckpoint,
)
from metadata.generated.schema.entity.services.ingestionPipelines.pipelineServiceClientResponse import (
    PipelineServiceClientResponse,
)
from metadata.ingestion.ometa.mixins.ingestion_pipeline_mixin import (
    OMetaIngestionPipelineMixin,
)

PIPELINE_ID = "00000000-0000-0000-0000-000000000001"
RUN_ID = "00000000-0000-0000-0000-000000000002"


class _Client(OMetaIngestionPipelineMixin):
    @staticmethod
    def get_suffix(entity: type) -> str:
        return "/services/ingestionPipelines"


def _make_client(response: dict) -> _Client:
    client = _Client()
    client.client = MagicMock()
    client.client.post.return_value = response
    return client


def test_run_pipeline_returns_trigger_response():
    client = _make_client(
        {
            "code": 200,
            "reason": "Pipeline triggered successfully",
            "platform": "Kubernetes",
            "runId": RUN_ID,
        }
    )

    response = client.run_pipeline(PIPELINE_ID)

    client.client.post.assert_called_once_with(f"/services/ingestionPipelines/trigger/{PIPELINE_ID}")
    assert isinstance(response, PipelineServiceClientResponse)
    assert response.code == 200
    assert response.platform == "Kubernetes"
    assert response.runId == RUN_ID


def test_run_pipeline_without_run_id():
    client = _make_client(
        {
            "code": 200,
            "reason": "Workflow [test] triggered successfully.",
            "platform": "Airflow",
        }
    )

    response = client.run_pipeline(PIPELINE_ID)

    assert response.code == 200
    assert response.platform == "Airflow"
    assert response.runId is None


def test_checkpoint_lookup_empty_is_confirmed_and_requests_are_bounded():
    client = _make_client({})
    assert client.lookup_checkpoints("service.pipeline", RUN_ID, [PIPELINE_ID, PIPELINE_ID]) == {}
    client.client.post.assert_called_once_with(
        f"/services/ingestionPipelines/service.pipeline/checkpoints/{RUN_ID}/lookup",
        json={"entityIds": [PIPELINE_ID]},
        retries=0,
        timeout=(3, 5),
    )


def test_checkpoint_lookup_rejects_unrequested_entity():
    client = _make_client({RUN_ID: {"runId": RUN_ID, "warnings": {}}})
    with pytest.raises(ValueError):
        client.lookup_checkpoints("service.pipeline", RUN_ID, [PIPELINE_ID])


@pytest.mark.parametrize(
    "payload",
    [
        {"runId": RUN_ID, "warnings": {"sampler": -1}},
        {"runId": PIPELINE_ID, "warnings": {}},
    ],
)
def test_checkpoint_lookup_rejects_negative_counts_and_mismatched_run(payload):
    client = _make_client({PIPELINE_ID: payload})
    with pytest.raises(ValueError):
        client.lookup_checkpoints("svc.pipe", RUN_ID, [PIPELINE_ID])


def test_checkpoint_write_uses_the_table_path_and_accepts_a_bodyless_success():
    client = _make_client({})
    snapshot = IngestionPipelineCheckpoint.model_validate({"runId": RUN_ID, "warnings": {}})
    response = Response()
    response.status_code = 204
    client.client._request.return_value = response
    client.put_checkpoint("svc.pipe", RUN_ID, PIPELINE_ID, snapshot)
    client.client._request.assert_called_once_with(
        "PUT",
        f"/services/ingestionPipelines/svc.pipe/checkpoints/{RUN_ID}/{PIPELINE_ID}",
        json=snapshot.model_dump(mode="json"),
        timeout=(3, 5),
        retries=0,
        raw=True,
    )


@pytest.mark.parametrize("status_code", [302, 503])
def test_checkpoint_write_raises_for_failed_http_status(status_code: int) -> None:
    client = _make_client({})
    snapshot = IngestionPipelineCheckpoint.model_validate({"runId": RUN_ID, "warnings": {}})
    response = Response()
    response.status_code = status_code
    client.client._request.return_value = response
    with pytest.raises(HTTPError, match=f"HTTP {status_code}"):
        client.put_checkpoint("svc.pipe", RUN_ID, PIPELINE_ID, snapshot)


def test_checkpoint_write_raises_for_missing_http_response() -> None:
    client = _make_client({})
    snapshot = IngestionPipelineCheckpoint.model_validate({"runId": RUN_ID, "warnings": {}})
    client.client._request.return_value = None
    with pytest.raises(HTTPError, match="Checkpoint write returned no HTTP response"):
        client.put_checkpoint("svc.pipe", RUN_ID, PIPELINE_ID, snapshot)


def test_checkpoint_models_parse_server_scalar_counts():
    client = _make_client({PIPELINE_ID: {"runId": RUN_ID, "warnings": {"sampler": "2"}}})
    checkpoint = client.lookup_checkpoints("svc.pipe", RUN_ID, [PIPELINE_ID])
    assert checkpoint[next(iter(checkpoint))].warnings.root["sampler"] == 2


def test_checkpoint_lookup_rejects_oversized_requests_before_http():
    client = _make_client({})
    with pytest.raises(ValueError):
        client.lookup_checkpoints("svc.pipe", RUN_ID, [PIPELINE_ID] * 101)
    client.client.post.assert_not_called()
