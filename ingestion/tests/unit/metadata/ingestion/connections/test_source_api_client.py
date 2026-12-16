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
Tests for the source API calls TrackedREST records and the paths it records them under.

Regression coverage for #29141: opaque identifier segments embedded deep in a path
(e.g. Sigma's /workbooks/{id}/lineage/elements/{elementId}) must collapse to {id} so
the cardinality of "source_api_calls" stays bounded.
"""

import pytest
from requests import Response

from metadata.ingestion.connections.source_api_client import (
    TrackedREST,
    _is_id_segment,
    normalize_api_path,
)
from metadata.ingestion.ometa.client import ClientConfig, LimitsException
from metadata.utils.operation_metrics import OperationMetricsState

SOURCE_NAME = "example"
REFRESHES_PATH = "/groups/3f2a1b4c-1111-2222-3333-444455556666/refreshes"
REFRESHES_OPERATION = "GET:/groups/{id}/refreshes"


@pytest.fixture
def client_answering(monkeypatch):
    """A TrackedREST whose HTTP session answers every request with one status."""

    def build(status):
        client = TrackedREST(ClientConfig(base_url="https://api.example.com"), source_name=SOURCE_NAME)
        requests_sent = []
        waits = []

        def request(method, url, **_):
            requests_sent.append((method, str(url)))
            response = Response()
            response.status_code = status
            response.url = str(url)
            response._content = b"{}"
            return response

        monkeypatch.setattr(client._session, "request", request)
        monkeypatch.setattr("metadata.ingestion.ometa.client.time.sleep", waits.append)
        return client, requests_sent, waits

    OperationMetricsState().reset()
    yield build
    OperationMetricsState().reset()


def recorded_calls(operation):
    calls = OperationMetricsState().get_summary().get("source_api_calls", {})
    return calls.get(operation, {}).get(SOURCE_NAME, {}).get("count", 0)


@pytest.mark.parametrize(
    "segment",
    [
        "12345",  # numeric id
        "3f2a1b4c-1111-2222-3333-444455556666",  # uuid (dashed)
        "3f2a1b4c11112222333344445555666a",  # uuid (no dashes, 32 hex)
        "507f1f77bcf86cd799439011",  # mongo objectid (24 hex)
        "_8j4kP9x",  # sigma-style opaque token with digits
        "pg-9f2a1",  # hyphenated id with digits
        "elem123abc",  # alphanumeric element id
    ],
)
def test_should_treat_token_as_id_when_segment_is_identifier(segment):
    assert _is_id_segment(segment) is True


@pytest.mark.parametrize(
    "segment",
    [
        "workbooks",
        "lineage",
        "elements",
        "pages",
        "queries",
        "members",
        "files",
        "auth",
        "token",
        "v1",  # api version, not an id
        "v2",
        "ab",  # too short, no digit
        "ec2",  # digit-bearing but under the 4-char minimum, so preserved
    ],
)
def test_should_preserve_segment_when_not_an_identifier(segment):
    assert _is_id_segment(segment) is False


@pytest.mark.parametrize(
    "segment",
    [
        "oauth2",  # protocol/auth word
        "utf8",  # encoding word
        "log4j",  # library word
        "s3api",  # service word
        "v1beta1",  # compound version not matched by the exact ^v\\d+$ version guard
    ],
)
def test_should_collapse_digit_bearing_static_word_as_accepted_tradeoff(segment):
    # Documented, accepted trade-off (#29141): static path words containing a digit are
    # collapsed to {id} to keep metric cardinality bounded. This pins the known behavior
    # so a future change to _OPAQUE_ID_RE does not silently alter it.
    assert _is_id_segment(segment) is True


@pytest.mark.parametrize(
    "raw_path,expected",
    [
        # The Sigma paths that caused the field explosion in #29141
        (
            "/workbooks/3f2a1b4c-1111-2222-3333-444455556666/lineage/elements/_8j4kP9x",
            "/workbooks/{id}/lineage/elements/{id}",
        ),
        (
            "/workbooks/2hQ9xAbc123/pages/pg-9f2a1/elements",
            "/workbooks/{id}/pages/{id}/elements",
        ),
        ("/files/node-12ab", "/files/{id}"),
        ("/members/12345", "/members/{id}"),
        # No identifier segments -> unchanged
        ("/workbooks", "/workbooks"),
        ("/auth/token", "/auth/token"),
        # API version segments are preserved
        ("/v1/workbooks", "/v1/workbooks"),
        # Query strings are stripped
        ("/workbooks?page=2", "/workbooks"),
        # Edge cases
        ("/", "/"),
        ("", "/"),
    ],
)
def test_should_normalize_identifier_segments_when_extracting_api_path(raw_path, expected):
    assert normalize_api_path(raw_path) == expected


def test_raw_get_is_counted_and_keeps_its_status_and_retries(client_answering):
    client, requests_sent, waits = client_answering(503)

    response = client.get_raw(REFRESHES_PATH, retries=0)

    assert response.status_code == 503
    assert len(requests_sent) == 1
    assert waits == []
    assert recorded_calls(REFRESHES_OPERATION) == 1


def test_raw_get_that_raises_is_still_counted(client_answering):
    client, _, _ = client_answering(429)

    with pytest.raises(LimitsException):
        client.get_raw(REFRESHES_PATH, retries=0)

    assert recorded_calls(REFRESHES_OPERATION) == 1
