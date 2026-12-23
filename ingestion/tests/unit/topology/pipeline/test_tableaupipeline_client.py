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
TableauPipelineClient against a fake Tableau at the HTTP transport.

Only ``HTTPAdapter.send`` is replaced, so tableauserverclient builds every
request, parses every XML body and drives ``Pager`` exactly as it would against
a real server. Bodies follow the REST and Metadata API reference examples.
"""

import json
import logging
import socket
import threading
from collections.abc import Iterator
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse
from xml.etree.ElementTree import ParseError, fromstring

import pytest
import requests
from pydantic import SecretStr
from requests.adapters import HTTPAdapter
from tableauserverclient import PersonalAccessTokenAuth
from tableauserverclient.server.endpoint.exceptions import (
    FailedSignInError,
    GraphQLError,
    ServerResponseError,
)

from metadata.generated.schema.entity.services.connections.pipeline.tableauPipelineConnection import (
    TableauPipelineConnection,
)
from metadata.ingestion.source.dashboard.tableau.connection import build_server_config
from metadata.ingestion.source.pipeline.tableaupipeline import client as client_module
from metadata.ingestion.source.pipeline.tableaupipeline.client import (
    TableauFlowRecordError,
    TableauMetadataApiError,
    TableauPipelineClient,
    TableauSiteAdminRequiredError,
)
from metadata.utils.ssl_manager import SSLManager

from ....utils.tableau_connected_app import CONNECTED_APP  # noqa: TID252

HOST = "https://tableau.example.com"
SITE_ID = "site-luid"
NS = 'xmlns="http://tableau.com/api"'

SERVER_INFO = f"""<tsResponse {NS}><serverInfo>
<productVersion build="20241.24.0312.0830">2024.1.0</productVersion>
<restApiVersion>3.22</restApiVersion></serverInfo></tsResponse>"""

SIGN_IN = f"""<tsResponse {NS}><credentials token="token">
<site id="{SITE_ID}" contentUrl="MarketingTeam"/><user id="api-user"/></credentials></tsResponse>"""


def _flow_xml(flow_id: str, name: str) -> str:
    return (
        f'<flow id="{flow_id}" name="{name}" description="{name} flow" '
        f'webpageUrl="{HOST}/#/site/MarketingTeam/flows/{flow_id}" '
        'createdAt="2025-01-01T00:00:00Z" updatedAt="2025-01-02T00:00:00Z">'
        '<project id="project-1" name="Finance"/><owner id="owner-1"/>'
        '<tags><tag label="pii"/><tag label="finance"/></tags></flow>'
    )


def _flows_page(page: int, total: int, flows: list[str]) -> str:
    return (
        f'<tsResponse {NS}><pagination pageNumber="{page}" pageSize="1" totalAvailable="{total}"/>'
        f"<flows>{''.join(flows)}</flows></tsResponse>"
    )


def _run_xml(run_id: str, started: str, status: str = "Success") -> str:
    return (
        f'<flowRuns id="{run_id}" flowId="flow-1" status="{status}" startedAt="{started}" '
        f'completedAt="{started.replace(":00Z", ":05Z")}" progress="100" backgroundJobId="job-{run_id}"/>'
    )


def _runs(*runs: str) -> str:
    return (
        f'<tsResponse {NS}><pagination pageNumber="1" pageSize="100" totalAvailable="{len(runs)}"/>'
        f"<flowRuns>{''.join(runs)}</flowRuns></tsResponse>"
    )


def _error(code: str) -> str:
    return (
        f'<tsResponse {NS}><error code="{code}"><summary>Bad Request</summary>'
        "<detail>sort is not supported</detail></error></tsResponse>"
    )


def _task_xml(task_id: str, target_type: str, target_id: str) -> str:
    return (
        f'<task><extractRefresh id="{task_id}" priority="50" consecutiveFailedCount="0" type="RefreshExtractTask">'
        '<schedule frequency="Daily" nextRunAt="2025-03-04T06:00:00Z"><frequencyDetails start="06:00:00"/></schedule>'
        f'<{target_type} id="{target_id}"/></extractRefresh></task>'
    )


def _content_xml(kind: str, content_id: str, name: str) -> str:
    return (
        f'<tsResponse {NS}><{kind} id="{content_id}" name="{name}" '
        f'webpageUrl="{HOST}/#/site/MarketingTeam/{kind}s/{content_id}">'
        f'<project id="project-1" name="Finance"/><owner id="owner-9"/><tags/></{kind}></tsResponse>'
    )


def _background_job_xml(job_id: str, created: str, status: str = "Success", started: bool = True) -> str:
    times = f'startedAt="{created}" endedAt="{created.replace(":00Z", ":09Z")}"' if started else ""
    return (
        f'<backgroundJob id="{job_id}" status="{status}" createdAt="{created}" {times} '
        'priority="50" jobType="refresh_extracts"/>'
    )


def _job_detail_xml(job_id: str, target_type: str, target_id: str, notes: str = "") -> str:
    return (
        f'<tsResponse {NS}><job id="{job_id}" mode="Asynchronous" type="RefreshExtract" progress="100" '
        f'finishCode="0"><extractRefreshJob><notes>{notes}</notes>'
        f'<{target_type} id="{target_id}" name="n"/></extractRefreshJob></job></tsResponse>'
    )


class FakeTableau:
    """Answers TSC's HTTP calls from canned bodies and records every request."""

    def __init__(self):
        self.requests: list[requests.PreparedRequest] = []
        self.transport_kwargs: list[dict] = []
        self.server_info_status = 200
        self.flow_pages = [
            _flows_page(1, 2, [_flow_xml("flow-1", "Sales")]),
            _flows_page(2, 2, [_flow_xml("flow-2", "Ops")]),
        ]
        self.runs_response: tuple[int, str] = (200, _runs())
        # Runs a server that rejects the sort answers with, paged by pageSize.
        self.unsorted_runs: list[str] | None = None
        self.users: dict[str, str] = {}
        self.graphql_response: dict = {"data": {"flows": []}}
        # Answered one per Metadata API call, before graphql_response.
        self.graphql_pages: list[dict] = []
        self.tasks: list[str] | None = []
        self.content: dict[str, str] = {}
        self.jobs: list[str] = []
        self.jobs_status = 200
        self.jobs_reject_sort = False
        self.job_details: dict[str, str] = {}
        self.job_detail_status = 200
        self.graphql_status = 200
        self.table_queries_response: dict = {"data": {"databaseTables": []}}
        self.table_queries_status = 200
        self.field_lineage_response: dict = {"data": {"flows": []}}
        self.field_lineage_status = 200
        # Path suffix answered once with 401, as after another sign-in with the same token.
        self.end_session_on: str | None = None
        # Path suffix answered with 401 every time, as when a fresh session is refused too.
        self.refuse_on: str | None = None

    def send(self, request: requests.PreparedRequest, **kwargs) -> requests.Response:
        self.requests.append(request)
        self.transport_kwargs.append(kwargs)
        path = urlparse(request.url).path
        query = parse_qs(urlparse(request.url).query)
        answer = (
            self._session_ended(path)
            or self._rest_answer(path, query)
            or self._jobs_or_metadata_answer(path, query, request)
        )
        if answer is None:
            raise AssertionError(f"Unexpected Tableau call {request.method} {request.url}")
        status, body, content_type = answer

        response = requests.Response()
        response.status_code = status
        response._content = body.encode()
        response.headers["Content-Type"] = content_type
        response.url = request.url
        response.request = request
        return response

    def _session_ended(self, path: str) -> tuple[int, str, str] | None:
        if self.refuse_on is not None and path.endswith(self.refuse_on):
            return 401, _error("401002"), "text/xml"
        if self.end_session_on is None or not path.endswith(self.end_session_on):
            return None
        self.end_session_on = None
        return 401, _error("401002"), "text/xml"

    def _rest_answer(self, path: str, query: dict) -> tuple[int, str, str] | None:
        if path.endswith("/serverInfo"):
            return (200, SERVER_INFO, "text/xml") if self.server_info_status == 200 else (500, "", "text/xml")
        if path.endswith("/auth/signin"):
            token = f"token-{len(self.calls_to('/auth/signin'))}"
            return 200, SIGN_IN.replace('token="token"', f'token="{token}"'), "text/xml"
        if path.endswith("/auth/signout"):
            return 204, "", "text/xml"
        if path.endswith("/flows/runs") and "sort" not in query and self.unsorted_runs is not None:
            return 200, self._page(query, self.unsorted_runs, "flowRuns"), "text/xml"
        if path.endswith("/flows/runs"):
            return *self.runs_response, "text/xml"
        if path.endswith("/flows"):
            return 200, self.flow_pages[int(query.get("pageNumber", ["1"])[0]) - 1], "text/xml"
        if "/users/" in path:
            return self._lookup(self.users, path, "404002")
        if path.endswith("/tasks/extractRefreshes"):
            if self.tasks is None:
                return 500, _error("500000"), "text/xml"
            return 200, self._page({"pageSize": ["100"]}, self.tasks, "tasks"), "text/xml"
        if "/datasources/" in path or "/workbooks/" in path:
            return self._lookup(self.content, path, "404004")
        return None

    def _jobs_or_metadata_answer(
        self, path: str, query: dict, request: requests.PreparedRequest
    ) -> tuple[int, str, str] | None:
        if path.endswith("/jobs") and self.jobs_reject_sort and "sort" in query:
            return 400, _error("400006"), "text/xml"
        if path.endswith("/jobs"):
            return self.jobs_status, self._jobs_page(query), "text/xml"
        if "/jobs/" in path and self.job_detail_status != 200:
            return self.job_detail_status, _error(f"{self.job_detail_status}004"), "text/xml"
        if "/jobs/" in path:
            return self._lookup(self.job_details, path, "404003")
        if path.endswith("/api/metadata/graphql") and "databaseTables" in str(request.body):
            return self.table_queries_status, json.dumps(self.table_queries_response), "application/json"
        if path.endswith("/api/metadata/graphql") and "outputSteps {\\n      outputFields" in str(request.body):
            return self.field_lineage_status, json.dumps(self.field_lineage_response), "application/json"
        if path.endswith("/api/metadata/graphql") and self.graphql_pages:
            return 200, json.dumps(self.graphql_pages.pop(0)), "application/json"
        if path.endswith("/api/metadata/graphql"):
            return self.graphql_status, json.dumps(self.graphql_response), "application/json"
        return None

    @staticmethod
    def _lookup(items: dict[str, str], path: str, not_found_code: str) -> tuple[int, str, str]:
        item_id = path.rsplit("/", 1)[-1]
        return (200, items[item_id], "text/xml") if item_id in items else (404, _error(not_found_code), "text/xml")

    def _jobs_page(self, query: dict) -> str:
        if self.jobs_status != 200:
            return _error(f"{self.jobs_status}004")
        return self._page(query, self.jobs, "backgroundJobs")

    @staticmethod
    def _page(query: dict, items: list[str], element: str) -> str:
        """One page of items. Like Tableau's documented Query Jobs response, the
        pagination element carries no totalAvailable."""
        page, size = int(query.get("pageNumber", ["1"])[0]), int(query["pageSize"][0])
        return (
            f'<tsResponse {NS}><pagination pageNumber="{page}" pageSize="{size}"/>'
            f"<{element}>{''.join(items[(page - 1) * size : page * size])}</{element}></tsResponse>"
        )

    def calls_to(self, suffix: str) -> list[requests.PreparedRequest]:
        return [r for r in self.requests if urlparse(r.url).path.endswith(suffix)]


@pytest.fixture
def tableau(monkeypatch):
    fake = FakeTableau()
    monkeypatch.setattr(HTTPAdapter, "send", fake.send)
    return fake


def _client(
    number_of_status: int = 2,
    include_extract_refreshes: bool = True,
    api_version: str | None = None,
    verify_ssl: bool | str | None = True,
    ssl_manager: SSLManager | None = None,
) -> TableauPipelineClient:
    config = TableauPipelineConnection(
        hostPort=HOST,
        authType={"personalAccessTokenName": "pat", "personalAccessTokenSecret": "secret"},
        siteName="MarketingTeam",
        numberOfStatus=number_of_status,
        includeExtractRefreshes=include_extract_refreshes,
        apiVersion=api_version,
    )
    return TableauPipelineClient(
        tableau_server_auth=PersonalAccessTokenAuth("pat", "secret", site_id="MarketingTeam"),
        config=config,
        verify_ssl=verify_ssl,
        ssl_manager=ssl_manager,
    )


class TestFlows:
    def test_pages_through_every_flow(self, tableau):
        flows = list(_client(include_extract_refreshes=False).get_pipelines())

        assert [flow.id for flow in flows] == ["flow-1", "flow-2"]
        assert len(tableau.calls_to("/flows")) == 2
        sales = flows[0]
        assert (sales.name, sales.display_name, sales.kind.value) == ("flow-1", "Sales", "flow")
        assert sales.project_name == "Finance"
        assert sales.owner_id == "owner-1"
        assert sales.tags == ["finance", "pii"]
        assert sales.webpage_url == f"{HOST}/#/site/MarketingTeam/flows/flow-1"

    def test_a_complete_flow_listing_is_marked_complete(self, tableau):
        client = _client(include_extract_refreshes=False)

        list(client.get_pipelines())

        assert client.flow_listing_complete is True

    def test_a_flow_listing_that_fails_part_way_is_marked_partial(self, tableau):
        tableau.flow_pages[1] = "<not xml"
        client = _client(include_extract_refreshes=False)

        with pytest.raises(ParseError):
            list(client.get_pipelines())

        assert client.flow_listing_complete is False

    def test_configured_api_version_skips_the_version_lookup(self, tableau):
        next(iter(_client(api_version="3.19").get_pipelines()))

        assert "/api/3.19/sites/" in tableau.calls_to("/flows")[0].url
        assert tableau.calls_to("/serverInfo") == []

    def test_the_version_lookup_uses_the_ssl_settings(self, tableau):
        """TSC reads the server version while it is constructed; without the SSL
        options there, a self-signed server falls back to REST API 2.4."""
        _client(verify_ssl=False)

        server_info = tableau.requests.index(tableau.calls_to("/serverInfo")[0])
        assert tableau.transport_kwargs[server_info]["verify"] is False

    def test_client_certificates_are_sent(self, tableau):
        ssl_manager = SSLManager(cert=SecretStr("client-cert"), key=SecretStr("client-key"))
        try:
            _client(verify_ssl=True, ssl_manager=ssl_manager)

            assert tableau.transport_kwargs[0]["cert"] == (ssl_manager.cert_file_path, ssl_manager.key_file_path)
        finally:
            ssl_manager.cleanup_temp_files()

    def test_an_unreadable_server_version_is_reported(self, tableau, caplog):
        tableau.server_info_status = 500

        with caplog.at_level(logging.WARNING):
            client = _client()

        assert client.tableau_server.version == "2.4"
        assert "Set API Version in the connection" in caplog.text

    def test_throttling_and_restarts_are_retried(self, tableau):
        retry = _client().tableau_server.session.get_adapter(HOST).max_retries

        assert retry.total == 3
        assert set(retry.status_forcelist) == {429, 502, 503, 504}
        assert retry.allowed_methods is None

    def test_connection_probe_reads_one_flow(self, tableau):
        flows = _client().test_get_flows()

        assert [flow.id for flow in flows] == ["flow-1"]
        assert parse_qs(urlparse(tableau.calls_to("/flows")[0].url).query)["pageSize"] == ["1"]

    def test_pipelines_are_named_after_the_flow_id(self, tableau):
        pipelines = list(_client().get_pipelines())

        assert [(p.name, p.display_name) for p in pipelines] == [("flow-1", "Sales"), ("flow-2", "Ops")]


class TestFlowRuns:
    def test_requests_the_newest_runs_of_one_flow(self, tableau):
        tableau.runs_response = (
            200,
            _runs(_run_xml("run-new", "2025-03-02T10:00:00Z"), _run_xml("run-old", "2025-03-01T10:00:00Z")),
        )

        runs = _client(number_of_status=2).get_flow_runs("flow-1")

        query = parse_qs(urlparse(tableau.calls_to("/flows/runs")[0].url).query)
        assert query["filter"] == ["flowId:eq:flow-1"]
        assert query["sort"] == ["startedAt:desc"]
        assert query["pageSize"] == ["2"]
        assert [run.id for run in runs] == ["run-new", "run-old"]
        assert runs[0].status == "Success"
        assert runs[0].error is None
        assert runs[0].started_at.isoformat() == "2025-03-02T10:00:00+00:00"
        assert runs[0].completed_at.isoformat() == "2025-03-02T10:00:05+00:00"

    def test_orders_newest_first_and_caps_even_if_the_server_does_not(self, tableau):
        tableau.runs_response = (
            200,
            _runs(
                _run_xml("run-1", "2025-03-01T10:00:00Z"),
                _run_xml("run-3", "2025-03-03T10:00:00Z"),
                _run_xml("run-2", "2025-03-02T10:00:00Z"),
            ),
        )

        runs = _client(number_of_status=2).get_flow_runs("flow-1")

        assert [run.id for run in runs] == ["run-3", "run-2"]

    def test_unsorted_retry_reads_every_page_and_keeps_the_newest(self, tableau, monkeypatch):
        """Without the sort the newest runs can be on any page, so every page is
        read and only the newest numberOfStatus are kept."""
        monkeypatch.setattr(client_module, "PAGE_SIZE", 2)
        tableau.runs_response = (400, _error("400006"))
        tableau.unsorted_runs = [
            _run_xml("run-1", "2025-03-01T10:00:00Z"),
            _run_xml("run-4", "2025-03-04T10:00:00Z"),
            _run_xml("run-2", "2025-03-02T10:00:00Z"),
            _run_xml("run-3", "2025-03-03T10:00:00Z"),
            _run_xml("run-0", "2025-02-28T10:00:00Z"),
        ]

        runs = _client(number_of_status=2).get_flow_runs("flow-1")

        retries = [parse_qs(urlparse(r.url).query) for r in tableau.calls_to("/flows/runs")[1:]]
        assert [(q["pageNumber"][0], "sort" in q) for q in retries] == [("1", False), ("2", False), ("3", False)]
        assert retries[0]["filter"] == ["flowId:eq:flow-1"]
        assert [run.id for run in runs] == ["run-4", "run-3"]

    def test_unsorted_retry_stops_when_the_server_ignores_paging(self, tableau, monkeypatch):
        """Get Flow Runs documents no paging: a server that ignores pageNumber
        answers every page with every run, which must not be read forever."""
        monkeypatch.setattr(client_module, "PAGE_SIZE", 2)
        every_run = _runs(
            _run_xml("run-1", "2025-03-01T10:00:00Z"),
            _run_xml("run-3", "2025-03-03T10:00:00Z"),
            _run_xml("run-2", "2025-03-02T10:00:00Z"),
        )
        rest_answer = tableau._rest_answer

        def ignore_paging(path, query):
            if path.endswith("/flows/runs"):
                return (400, _error("400006"), "text/xml") if "sort" in query else (200, every_run, "text/xml")
            return rest_answer(path, query)

        tableau._rest_answer = ignore_paging

        runs = _client(number_of_status=2).get_flow_runs("flow-1")

        assert [run.id for run in runs] == ["run-3", "run-2"]
        assert len(tableau.calls_to("/flows/runs")) == 3

    def test_a_failed_run_carries_the_notes_of_its_job(self, tableau):
        tableau.runs_response = (200, _runs(_run_xml("run-1", "2025-03-01T10:00:00Z", status="Failed")))
        tableau.job_details["job-run-1"] = _job_detail_xml("job-run-1", "datasource", "x", notes="Output step failed")

        runs = _client().get_flow_runs("flow-1")

        assert runs[0].error == "Output step failed"

    def test_failure_notes_are_optional(self, tableau):
        tableau.runs_response = (200, _runs(_run_xml("run-1", "2025-03-01T10:00:00Z", status="Failed")))

        assert _client().get_flow_runs("flow-1")[0].error is None

    def test_other_errors_propagate(self, tableau):
        tableau.runs_response = (403, _error("403004"))

        with pytest.raises(ServerResponseError):
            _client().get_flow_runs("flow-1")
        assert len(tableau.calls_to("/flows/runs")) == 1

    def test_connection_probe_returns_the_runs_it_read(self, tableau):
        tableau.runs_response = (200, _runs(_run_xml("run-1", "2025-03-01T10:00:00Z")))

        runs = _client().test_get_flow_runs()

        assert len(runs) == 1
        assert parse_qs(urlparse(tableau.calls_to("/flows/runs")[0].url).query)["pageSize"] == ["1"]


def _user(user_id: str, name: str, email: str | None) -> str:
    email_attr = f' email="{email}"' if email else ""
    return f'<tsResponse {NS}><user id="{user_id}" name="{name}" siteRole="Viewer"{email_attr}/></tsResponse>'


class TestUserEmail:
    def test_hits_and_misses_are_cached(self, tableau):
        tableau.users["owner-1"] = _user("owner-1", "alice", "alice@example.com")
        tableau.users["owner-2"] = _user("owner-2", "bob", None)
        client = _client()

        assert client.get_user_email("owner-1") == "alice@example.com"
        assert client.get_user_email("owner-1") == "alice@example.com"
        assert client.get_user_email("owner-2") is None
        assert client.get_user_email("owner-2") is None
        assert len([r for r in tableau.requests if "/users/" in r.url]) == 2

    def test_an_unknown_user_has_no_email(self, tableau):
        assert _client().get_user_email("ghost") is None

    def test_email_shaped_username_is_used_when_email_is_empty(self, tableau):
        tableau.users["owner-1"] = _user("owner-1", "carol@example.com", None)

        assert _client().get_user_email("owner-1") == "carol@example.com"


LINEAGE = {
    "id": "gql-flow-1",
    "luid": "flow-1",
    "name": "Sales",
    "upstreamTables": [
        {
            "id": "gql-orders",
            "luid": "orders-luid",
            "name": "orders",
            "fullName": "[public].[orders]",
            "schema": "public",
            "database": {"name": "sales_db", "connectionType": "postgres"},
            "referencedByQueries": [],
        }
    ],
    "upstreamDatasources": [{"id": "gql-ds-in", "luid": "ds-in", "name": "Targets", "projectName": "Finance"}],
    "outputSteps": [{"id": "step-1", "name": "Output"}],
    "downstreamTables": [
        {
            "id": "gql-sales",
            "luid": "sales-luid",
            "name": "sales_clean",
            "fullName": "[analytics].[sales_clean]",
            "schema": "analytics",
            "database": {"name": "warehouse", "connectionType": "snowflake"},
        }
    ],
    "downstreamDatasources": [{"id": "gql-ds-out", "luid": "ds-out", "name": "Sales Clean", "projectName": "Finance"}],
    "nextDownstreamFlows": [{"id": "gql-flow-2", "luid": "flow-2", "name": "Ops"}],
}


def _connection(nodes: list, after: str | None) -> dict:
    """One page of a flow's input or output fields; Tableau ends a side with endCursor null."""
    return {"nodes": nodes, "pageInfo": {"hasNextPage": after is not None, "endCursor": after}}


ORDERS_FIELD = {"__typename": "FlowColumnInputField", "column": {"table": LINEAGE["upstreamTables"][0]}}
TARGETS_FIELD = {"__typename": "FlowFieldInputField", "field": {"datasource": LINEAGE["upstreamDatasources"][0]}}
SALES_FIELD = {"__typename": "FlowColumnOutputField", "column": {"table": LINEAGE["downstreamTables"][0]}}
FIRST_OF_TWO_PAGES = {
    "data": {
        "flows": [
            {
                "outputSteps": [],
                "nextDownstreamFlows": [],
                "inputFieldsConnection": _connection([ORDERS_FIELD], "in-1"),
                "outputFieldsConnection": _connection([SALES_FIELD], None),
            }
        ]
    }
}


class TestFlowLineage:
    def test_inputs_and_outputs_are_the_flows_own_not_everything_upstream(self, tableau):
        """Tableau's Flow.upstream* and downstream* fields reach through other
        assets, directly or indirectly; a flow's own inputs and outputs are the
        tables and data sources of its input and output fields."""
        tableau.graphql_response = {
            "data": {
                "flows": [
                    {
                        **LINEAGE,
                        "inputFields": [
                            {
                                "__typename": "FlowFieldInputField",
                                "field": {"datasource": LINEAGE["upstreamDatasources"][0]},
                            },
                            {"__typename": "FlowFieldInputField", "field": None},
                        ],
                        "outputFields": [
                            {"__typename": "FlowColumnOutputField", "column": {"table": LINEAGE["downstreamTables"][0]}}
                        ],
                    }
                ]
            }
        }

        lineage = _client().get_flow_lineage("flow-1")

        sent = json.loads(tableau.calls_to("/api/metadata/graphql")[0].body)["query"]
        assert "inputFields" in sent
        assert "upstreamTables" not in sent
        assert lineage is not None
        assert [t.id for t in lineage.upstream_tables] == []
        assert [d.id for d in lineage.upstream_datasources] == ["gql-ds-in"]
        assert [t.id for t in lineage.downstream_tables] == ["gql-sales"]
        assert lineage.downstream_datasources == []

    def test_a_wide_flow_is_read_a_page_at_a_time(self, tableau):
        """Fields are paged so a wide flow stays under the node limit. Tableau ends
        a side with endCursor null; that side is then asked for 0 fields."""
        tableau.graphql_pages = [
            FIRST_OF_TWO_PAGES,
            {
                "data": {
                    "flows": [
                        {
                            "outputSteps": [],
                            "nextDownstreamFlows": [],
                            "inputFieldsConnection": _connection([TARGETS_FIELD], None),
                            "outputFieldsConnection": _connection([], None),
                        }
                    ]
                }
            },
        ]

        lineage = _client().get_flow_lineage("flow-1")

        first, second = (json.loads(call.body)["query"] for call in tableau.calls_to("/api/metadata/graphql"))
        assert "inputFieldsConnection(first: 100, after: null)" in first
        assert 'inputFieldsConnection(first: 100, after: "in-1")' in second
        assert "outputFieldsConnection(first: 0, after: null)" in second
        assert lineage is not None
        assert [t.id for t in lineage.upstream_tables] == ["gql-orders"]
        assert [d.id for d in lineage.upstream_datasources] == ["gql-ds-in"]
        assert [t.id for t in lineage.downstream_tables] == ["gql-sales"]

    def test_a_custom_sql_input_is_the_tables_its_query_reads(self, tableau):
        custom_sql = {
            "__typename": "CustomSQLTable",
            "id": "gql-sql",
            "name": "Custom SQL",
            "query": "SELECT * FROM public.orders",
            "tables": LINEAGE["upstreamTables"],
        }
        tableau.graphql_response = {
            "data": {
                "flows": [
                    {
                        "outputSteps": [],
                        "nextDownstreamFlows": [],
                        "inputFields": [{"__typename": "FlowColumnInputField", "column": {"table": custom_sql}}],
                        "outputFields": [],
                    }
                ]
            }
        }

        lineage = _client().get_flow_lineage("flow-1")

        assert lineage is not None
        assert [t.id for t in lineage.upstream_tables] == ["gql-orders"]

    def test_custom_sql_tableau_could_not_read_keeps_its_query(self, tableau):
        custom_sql = {
            "__typename": "CustomSQLTable",
            "id": "gql-sql",
            "name": "Custom SQL",
            "query": "SELECT 1",
            "tables": [],
        }
        tableau.graphql_response = {
            "data": {
                "flows": [
                    {
                        "outputSteps": [],
                        "nextDownstreamFlows": [],
                        "inputFields": [{"__typename": "FlowColumnInputField", "column": {"table": custom_sql}}],
                        "outputFields": [],
                    }
                ]
            }
        }

        lineage = _client().get_flow_lineage("flow-1")

        assert lineage is not None
        [unnamed] = lineage.upstream_tables
        assert unnamed.name is None
        assert [q.query for q in unnamed.referenced_by_queries] == ["SELECT 1"]
        assert len(tableau.calls_to("/api/metadata/graphql")) == 1

    def test_parses_inputs_and_outputs_of_the_flow(self, tableau):
        tableau.graphql_response = {"data": {"flows": [LINEAGE]}}

        lineage = _client().get_flow_lineage("flow-1")

        sent = json.loads(tableau.calls_to("/api/metadata/graphql")[0].body)["query"]
        assert 'flows(filter: {luid: "flow-1"})' in sent
        assert lineage.upstream_tables[0].database.connection_type == "postgres"
        assert lineage.upstream_datasources[0].id == "gql-ds-in"
        assert lineage.downstream_tables[0].schema_ == "analytics"
        assert lineage.downstream_datasources[0].project_name == "Finance"
        assert lineage.next_downstream_flows[0].luid == "flow-2"
        assert lineage.output_steps[0].name == "Output"

    def test_keeps_partial_data_and_logs_the_errors(self, tableau, caplog):
        tableau.graphql_response = {
            "data": {"flows": [LINEAGE]},
            "errors": [{"message": "Permission denied for field 'owner'"}],
        }

        with caplog.at_level(logging.WARNING):
            lineage = _client().get_flow_lineage("flow-1")

        assert lineage is not None
        assert "Permission denied" in caplog.text

    def test_a_flow_cut_off_by_the_node_limit_is_an_error(self, tableau):
        """The flow query lists every input and output field, so on a wide flow a
        truncated answer is missing inputs; its stored tasks must be kept."""
        tableau.graphql_response = {
            "data": {"flows": [LINEAGE]},
            "errors": [{"message": "Showing partial results. The request exceeded the 20000 node limit"}],
        }

        with pytest.raises(TableauMetadataApiError, match="node limit"):
            _client().get_flow_lineage("flow-1")

    def test_a_flow_cut_off_by_the_time_limit_is_an_error(self, tableau):
        """Tableau names the warning in extensions.code; its message never says node limit."""
        tableau.graphql_response = {
            "data": {"flows": [LINEAGE]},
            "errors": [
                {
                    "message": "Can't show all data because the timeout limit '30' has been exceeded.",
                    "extensions": {"code": "TIME_LIMIT_EXCEEDED"},
                }
            ],
        }

        with pytest.raises(TableauMetadataApiError, match="TIME_LIMIT_EXCEEDED"):
            _client().get_flow_lineage("flow-1")

    def test_a_later_page_without_the_flow_is_an_error_not_the_end_of_its_fields(self, tableau):
        """The first page alone is missing the flow's other inputs, so its stored
        tasks must be kept rather than replaced by the first page's."""
        tableau.graphql_pages = [
            FIRST_OF_TWO_PAGES,
            {
                "data": None,
                "errors": [
                    {"message": "The query contains an invalid cursor. Make sure to use cursors of the same type."}
                ],
            },
        ]

        with pytest.raises(TableauMetadataApiError, match="flow flow-1"):
            _client().get_flow_lineage("flow-1")

    def test_a_query_answered_with_errors_and_no_data_is_an_error(self, tableau):
        """Tableau answers a timed-out or rejected query with errors and no data.
        That says nothing about the flow, so its stored tasks must be kept."""
        tableau.graphql_response = {
            "data": None,
            "errors": [{"message": "Execution canceled because timeout of 30000 millis was reached"}],
        }

        with pytest.raises(TableauMetadataApiError, match="30000 millis"):
            _client().get_flow_lineage("flow-1")

    @pytest.mark.parametrize("data", [{"flows": []}, {"flows": None}])
    def test_errors_next_to_an_empty_answer_are_an_error(self, tableau, data):
        """While Tableau rebuilds its store it answers with errors and an empty list."""
        tableau.graphql_response = {"data": data, "errors": [{"message": "BACKFILL_RUNNING"}]}

        with pytest.raises(TableauMetadataApiError, match="BACKFILL_RUNNING"):
            _client().get_flow_lineage("flow-1")

    def test_an_unparseable_flow_record_is_an_error(self, tableau):
        tableau.graphql_response = {"data": {"flows": [{**LINEAGE, "upstreamTables": None}]}}

        with pytest.raises(TableauFlowRecordError, match="flow-1"):
            _client().get_flow_lineage("flow-1")

    def test_an_unreachable_metadata_api_is_an_error_not_an_empty_answer(self, tableau):
        """The source keeps a flow's existing tasks on this error, but not when
        the flow simply has no lineage records."""
        tableau.graphql_status = 404

        with pytest.raises(TableauMetadataApiError, match="flow flow-1"):
            _client().get_flow_lineage("flow-1")

    def test_custom_sql_is_fetched_only_for_unnamed_tables(self, tableau):
        tableau.graphql_response = {
            "data": {
                "flows": [
                    {
                        "upstreamTables": [
                            {"id": "gql-named", "name": "orders"},
                            {"id": "gql-hidden", "name": None},
                        ]
                    }
                ]
            }
        }
        tableau.table_queries_response = {
            "data": {"databaseTables": [{"id": "gql-hidden", "referencedByQueries": [{"query": "SELECT 1 FROM t"}]}]}
        }

        lineage = _client().get_flow_lineage("flow-1")

        follow_up = json.loads(tableau.calls_to("/api/metadata/graphql")[1].body)["query"]
        assert 'idWithin: ["gql-hidden"]' in follow_up
        named, hidden = lineage.upstream_tables
        assert named.referenced_by_queries == []
        assert [q.query for q in hidden.referenced_by_queries] == ["SELECT 1 FROM t"]

    def test_a_failed_custom_sql_query_keeps_the_rest_of_the_lineage(self, tableau, caplog):
        """Only the unnamed tables depend on the custom SQL query; its failure
        must not throw away the flow's other inputs, outputs and next flows."""
        tableau.graphql_response = {
            "data": {
                "flows": [
                    {
                        "upstreamTables": [{"id": "gql-named", "name": "orders"}, {"id": "gql-hidden", "name": None}],
                        "downstreamTables": [{"id": "gql-out", "name": "sales_clean"}],
                        "nextDownstreamFlows": [{"luid": "flow-2", "name": "Ops"}],
                    }
                ]
            }
        }
        tableau.table_queries_status = 500

        with caplog.at_level(logging.WARNING):
            lineage = _client().get_flow_lineage("flow-1")

        assert [table.id for table in lineage.upstream_tables] == ["gql-named", "gql-hidden"]
        assert lineage.upstream_tables[1].referenced_by_queries == []
        assert [table.name for table in lineage.downstream_tables] == ["sales_clean"]
        assert [flow.luid for flow in lineage.next_downstream_flows] == ["flow-2"]
        assert "unnamed tables get no custom SQL lineage" in caplog.text

    def test_output_fields_say_which_inputs_feed_which_outputs(self, tableau):
        tableau.field_lineage_response = {
            "data": {
                "flows": [
                    {
                        "outputSteps": [
                            {
                                "outputFields": [
                                    {
                                        "upstreamTables": [{"id": "gql-orders"}],
                                        "upstreamDatasources": [],
                                        "downstreamTables": [{"id": "gql-sales"}],
                                        "downstreamDatasources": [],
                                    }
                                ]
                            },
                            {
                                "outputFields": [
                                    {
                                        "upstreamTables": [],
                                        "upstreamDatasources": [{"id": "gql-ds-in"}],
                                        "downstreamTables": [],
                                        "downstreamDatasources": [{"id": "gql-ds-out"}],
                                    }
                                ]
                            },
                        ]
                    }
                ]
            }
        }

        fields = _client().get_flow_output_fields("flow-1")

        sent = json.loads(tableau.calls_to("/api/metadata/graphql")[0].body)["query"]
        assert 'flows(filter: {luid: "flow-1"})' in sent
        assert [(field.input_ids, field.output_ids) for field in fields] == [
            ({"gql-orders"}, {"gql-sales"}),
            ({"gql-ds-in"}, {"gql-ds-out"}),
        ]

    def test_unparseable_field_lineage_is_none(self, tableau, caplog):
        tableau.field_lineage_response = {
            "data": {"flows": [{"outputSteps": [{"outputFields": [{"upstreamTables": "gql-orders"}]}]}]}
        }

        with caplog.at_level(logging.WARNING):
            assert _client().get_flow_output_fields("flow-1") == []
        assert "Unable to parse the field lineage of Tableau flow flow-1" in caplog.text

    def test_an_unreachable_field_lineage_query_is_an_error(self, tableau):
        tableau.field_lineage_status = 500

        with pytest.raises(TableauMetadataApiError, match="field lineage of flow flow-1"):
            _client().get_flow_output_fields("flow-1")

    def test_named_tables_need_no_custom_sql_query(self, tableau):
        tableau.graphql_response = {"data": {"flows": [{"upstreamTables": [{"id": "gql-named", "name": "orders"}]}]}}

        _client().get_flow_lineage("flow-1")

        assert len(tableau.calls_to("/api/metadata/graphql")) == 1

    def test_unknown_flow_yields_no_lineage(self, tableau):
        tableau.graphql_response = {"data": {"flows": []}}

        assert _client().get_flow_lineage("flow-1") is None

    def test_probe_fails_on_graphql_errors(self, tableau):
        tableau.graphql_response = {"errors": [{"message": "Metadata API is disabled"}]}

        with pytest.raises(GraphQLError):
            _client().test_metadata_api()

    def test_probe_passes_on_a_valid_answer(self, tableau):
        tableau.graphql_response = {"data": {"flowsConnection": {"nodes": []}}}

        assert _client().test_metadata_api() is None
        [probe] = tableau.calls_to("/api/metadata/graphql")
        assert "flowsConnection(first: 1)" in str(probe.body)


class TestLifecycle:
    def test_a_session_ended_by_another_sign_in_is_renewed(self, tableau):
        """Tableau keeps one session per personal access token, so a sign-in with
        the same token elsewhere ends this one and the next call answers 401."""
        client = _client(include_extract_refreshes=False)
        tableau.end_session_on = "/flows"

        flows = list(client.get_pipelines())

        assert [flow.id for flow in flows] == ["flow-1", "flow-2"]
        assert len(tableau.calls_to("/auth/signin")) == 2
        assert tableau.calls_to("/flows")[-1].headers["X-Tableau-Auth"] == "token-2"

    def test_a_connected_app_signs_in_again_with_a_fresh_token(self, tableau):
        """The first JWT expires five minutes after it is signed, so re-sending it cannot renew a session."""
        config = TableauPipelineConnection(
            hostPort=HOST, authType=CONNECTED_APP, siteName="MarketingTeam", includeExtractRefreshes=False
        )
        client = TableauPipelineClient(tableau_server_auth=build_server_config(config), config=config, verify_ssl=True)
        tableau.end_session_on = "/flows"

        list(client.get_pipelines())

        first, second = (fromstring(r.body).find("credentials").get("jwt") for r in tableau.calls_to("/auth/signin"))
        assert first and second and first != second

    def test_a_refused_sign_in_is_not_repeated(self, tableau):
        client = _client(include_extract_refreshes=False)
        tableau.end_session_on = "/flows"
        tableau.refuse_on = "/auth/signin"

        with pytest.raises(FailedSignInError):
            list(client.get_pipelines())

        assert len(tableau.calls_to("/auth/signin")) == 2

    def test_a_call_refused_after_signing_in_again_is_not_retried_again(self, tableau):
        client = _client(include_extract_refreshes=False)
        tableau.refuse_on = "/flows"

        with pytest.raises(FailedSignInError):
            list(client.get_pipelines())

        assert len(tableau.calls_to("/auth/signin")) == 2

    def test_sign_out_releases_the_session(self, tableau):
        client = _client()

        client.sign_out()

        assert len(tableau.calls_to("/auth/signout")) == 1


class TestExtractRefreshes:
    def _two_targets(self, tableau):
        tableau.tasks = [
            _task_xml("task-full", "datasource", "ds-1"),
            _task_xml("task-incremental", "datasource", "ds-1"),
            _task_xml("task-wb", "workbook", "wb-1"),
        ]
        tableau.content = {
            "ds-1": _content_xml("datasource", "ds-1", "Sales"),
            "wb-1": _content_xml("workbook", "wb-1", "Exec"),
        }

    def test_each_refreshed_datasource_or_workbook_is_one_pipeline(self, tableau):
        self._two_targets(tableau)
        tableau.tasks.append(_task_xml("task-orphan", "datasource", "ds-deleted"))

        pipelines = list(_client().get_pipelines())

        extracts = [p for p in pipelines if p.kind.value == "extractRefresh"]
        assert [(p.name, p.target_type, p.display_name) for p in extracts] == [
            ("ds-1", "datasource", "Sales extract refresh"),
            ("wb-1", "workbook", "Exec extract refresh"),
        ]
        assert extracts[0].owner_id == "owner-9"
        assert extracts[0].webpage_url == f"{HOST}/#/site/MarketingTeam/datasources/ds-1"
        assert "published data source **Sales**" in extracts[0].description

    def test_turned_off_lists_only_flows(self, tableau):
        self._two_targets(tableau)

        pipelines = list(_client(include_extract_refreshes=False).get_pipelines())

        assert [p.name for p in pipelines] == ["flow-1", "flow-2"]
        assert tableau.calls_to("/tasks/extractRefreshes") == []

    def test_jobs_are_matched_to_their_target_newest_first(self, tableau):
        self._two_targets(tableau)
        tableau.jobs = [
            _background_job_xml("j5", "2025-03-05T06:00:00Z", status="Pending", started=False),
            _background_job_xml("j4", "2025-03-04T06:00:00Z"),
            _background_job_xml("j3", "2025-03-03T06:00:00Z", status="Failed"),
            _background_job_xml("j2", "2025-03-02T06:00:00Z", status="Failed"),
            _background_job_xml("j1", "2025-03-01T06:00:00Z"),
        ]
        tableau.job_details = {
            "j4": _job_detail_xml("j4", "datasource", "ds-1"),
            "j3": _job_detail_xml("j3", "workbook", "wb-1", notes="Unable to connect to the server"),
            "j2": _job_detail_xml("j2", "datasource", "ds-1", notes="Login failed"),
            "j1": _job_detail_xml("j1", "datasource", "ds-1"),
        }
        client = _client(number_of_status=2)
        list(client.get_pipelines())

        sales = client.get_extract_refresh_runs("ds-1")
        exec_runs = client.get_extract_refresh_runs("wb-1")

        query = parse_qs(urlparse(tableau.calls_to("/jobs")[0].url).query)
        assert query["filter"] == ["jobType:in:[refresh_extracts,increment_extracts]"]
        assert query["sort"] == ["createdAt:desc"]
        assert [(run.id, run.status, run.error) for run in sales] == [
            ("j4", "Success", None),
            ("j2", "Failed", "Login failed"),
        ]
        assert [(run.id, run.error) for run in exec_runs] == [("j3", "Unable to connect to the server")]
        assert sales[0].completed_at.isoformat() == "2025-03-04T06:00:09+00:00"
        assert len(tableau.calls_to("/jobs")) == 1
        assert [r for r in tableau.requests if r.url.endswith("/jobs/j5")] == []

    def test_stops_reading_jobs_once_every_target_is_full(self, tableau):
        self._two_targets(tableau)
        tableau.jobs = [
            _background_job_xml("j3", "2025-03-03T06:00:00Z"),
            _background_job_xml("j2", "2025-03-02T06:00:00Z"),
            _background_job_xml("j1", "2025-03-01T06:00:00Z"),
        ]
        tableau.job_details = {
            "j3": _job_detail_xml("j3", "datasource", "ds-1"),
            "j2": _job_detail_xml("j2", "workbook", "wb-1"),
            "j1": _job_detail_xml("j1", "datasource", "ds-1"),
        }
        client = _client(number_of_status=1)
        list(client.get_pipelines())

        assert [run.id for run in client.get_extract_refresh_runs("ds-1")] == ["j3"]
        assert [r for r in tableau.requests if r.url.endswith("/jobs/j1")] == []

    def test_job_lookups_are_capped(self, tableau, monkeypatch, caplog):
        monkeypatch.setattr(client_module, "MAX_EXTRACT_REFRESH_JOB_LOOKUPS", 2)
        self._two_targets(tableau)
        tableau.jobs = [_background_job_xml(f"j{i}", f"2025-03-0{i}T06:00:00Z") for i in range(5, 0, -1)]
        tableau.job_details = {f"j{i}": _job_detail_xml(f"j{i}", "datasource", "ds-1") for i in range(1, 6)}
        client = _client(number_of_status=5)
        list(client.get_pipelines())

        with caplog.at_level(logging.WARNING):
            runs = client.get_extract_refresh_runs("ds-1")

        assert [run.id for run in runs] == ["j5", "j4"]
        assert "older refreshes are not ingested" in caplog.text

    def test_a_non_admin_gets_pipelines_without_status(self, tableau, caplog):
        self._two_targets(tableau)
        tableau.jobs_status = 403
        client = _client()
        list(client.get_pipelines())

        with caplog.at_level(logging.WARNING):
            assert client.get_extract_refresh_runs("ds-1") == []
        assert "needs a site administrator" in caplog.text

    def test_probe_names_the_site_admin_requirement(self, tableau):
        tableau.jobs_status = 403

        with pytest.raises(TableauSiteAdminRequiredError):
            _client().test_get_extract_refresh_jobs()

    def test_refreshed_datasource_ids(self, tableau):
        client = _client()
        tableau.graphql_response = {"data": {"publishedDatasources": [{"id": "gql-ds-1"}]}}
        assert client.get_extract_datasource_ids("datasource", "ds-1") == ["gql-ds-1"]

        tableau.graphql_response = {
            "data": {
                "workbooks": [
                    {
                        "embeddedDatasources": [
                            {"id": "gql-extract", "hasExtracts": True},
                            {"id": "gql-live", "hasExtracts": False},
                        ]
                    }
                ]
            }
        }
        assert client.get_extract_datasource_ids("workbook", "wb-1") == ["gql-extract"]
        sent = json.loads(tableau.calls_to("/api/metadata/graphql")[-1].body)["query"]
        assert 'workbooks(filter: {luid: "wb-1"})' in sent

    def test_pages_through_jobs_and_retries_unsorted_when_the_sort_is_rejected(self, tableau, monkeypatch):
        monkeypatch.setattr(client_module, "PAGE_SIZE", 2)
        self._two_targets(tableau)
        tableau.jobs_reject_sort = True
        tableau.jobs = [_background_job_xml(f"j{i}", f"2025-03-0{i}T06:00:00Z") for i in (1, 2, 3)]
        tableau.job_details = {f"j{i}": _job_detail_xml(f"j{i}", "datasource", "ds-1") for i in (1, 2, 3)}
        client = _client(number_of_status=5)
        list(client.get_pipelines())

        runs = client.get_extract_refresh_runs("ds-1")

        pages = [parse_qs(urlparse(r.url).query) for r in tableau.calls_to("/jobs")]
        assert [(q.get("pageNumber", ["1"])[0], "sort" in q) for q in pages] == [
            ("1", True),
            ("1", False),
            ("2", False),
        ]
        assert [run.id for run in runs] == ["j3", "j2", "j1"]

    def test_a_job_that_cannot_be_read_is_skipped(self, tableau):
        self._two_targets(tableau)
        tableau.jobs = [
            _background_job_xml("j2", "2025-03-02T06:00:00Z"),
            _background_job_xml("j-pruned", "2025-03-01T12:00:00Z"),
            _background_job_xml("j1", "2025-03-01T06:00:00Z"),
        ]
        tableau.job_details = {
            "j2": _job_detail_xml("j2", "datasource", "ds-1"),
            "j1": _job_detail_xml("j1", "datasource", "ds-1"),
        }
        client = _client()
        list(client.get_pipelines())

        assert [run.id for run in client.get_extract_refresh_runs("ds-1")] == ["j2", "j1"]

    def test_other_job_errors_leave_the_pipelines_without_status(self, tableau, caplog):
        self._two_targets(tableau)
        tableau.jobs_status = 500
        client = _client()
        list(client.get_pipelines())

        with caplog.at_level(logging.WARNING):
            assert client.get_extract_refresh_runs("wb-1") == []
        assert "Unable to read Tableau extract refresh jobs" in caplog.text

    def test_no_refresh_tasks_means_no_job_reads(self, tableau):
        client = _client()
        list(client.get_pipelines())

        assert client.get_extract_refresh_runs("ds-1") == []
        assert tableau.calls_to("/jobs") == []

    def test_a_failing_task_listing_still_ingests_the_flows(self, tableau, caplog):
        tableau.tasks = None

        with caplog.at_level(logging.WARNING):
            pipelines = list(_client().get_pipelines())

        assert [p.name for p in pipelines] == ["flow-1", "flow-2"]
        assert "Unable to list Tableau extract refresh tasks" in caplog.text

    def test_unsorted_jobs_keep_the_newest_runs_of_each_target(self, tableau):
        """A server that rejects the sort may list jobs oldest first; the scan
        must not stop at the first numberOfStatus jobs it sees."""
        self._two_targets(tableau)
        tableau.jobs_reject_sort = True
        tableau.jobs = [_background_job_xml(f"j{i}", f"2025-03-0{i}T06:00:00Z") for i in (1, 2, 3)]
        tableau.job_details = {f"j{i}": _job_detail_xml(f"j{i}", "datasource", "ds-1") for i in (1, 2, 3)}
        client = _client(number_of_status=1)
        list(client.get_pipelines())

        assert [run.id for run in client.get_extract_refresh_runs("ds-1")] == ["j3"]

    def test_filtered_out_targets_are_not_scanned_for(self, tableau):
        self._two_targets(tableau)
        tableau.jobs = [
            _background_job_xml("j3", "2025-03-03T06:00:00Z"),
            _background_job_xml("j2", "2025-03-02T06:00:00Z"),
            _background_job_xml("j1", "2025-03-01T06:00:00Z"),
        ]
        tableau.job_details = {
            "j3": _job_detail_xml("j3", "datasource", "ds-1"),
            "j2": _job_detail_xml("j2", "workbook", "wb-1"),
            "j1": _job_detail_xml("j1", "workbook", "wb-1"),
        }
        client = _client(number_of_status=1)
        list(client.get_pipelines(keep=lambda details: details.target_type == "datasource"))

        assert [run.id for run in client.get_extract_refresh_runs("ds-1")] == ["j3"]
        assert client.get_extract_refresh_runs("wb-1") == []
        assert [r for r in tableau.requests if "/jobs/j" in r.url and not r.url.endswith("/jobs/j3")] == []

    def test_jobs_that_do_not_name_their_target_are_reported(self, tableau, caplog):
        self._two_targets(tableau)
        tableau.jobs = [_background_job_xml("j1", "2025-03-01T06:00:00Z")]
        tableau.job_details = {
            "j1": (
                f'<tsResponse {NS}><job id="j1" type="RefreshExtract" finishCode="0">'
                "<extractRefreshJob><notes>refreshed</notes></extractRefreshJob></job></tsResponse>"
            )
        }
        client = _client()
        list(client.get_pipelines())

        with caplog.at_level(logging.WARNING):
            assert client.get_extract_refresh_runs("ds-1") == []
        assert "did not say which data source or workbook" in caplog.text

    def test_some_jobs_that_do_not_name_their_target_are_reported(self, tableau, caplog):
        """A job Tableau does not tie to a data source or workbook is skipped; say
        so even when other jobs are matched."""
        self._two_targets(tableau)
        tableau.jobs = [
            _background_job_xml("j1", "2025-03-01T06:00:00Z"),
            _background_job_xml("j2", "2025-03-01T05:00:00Z"),
        ]
        tableau.job_details = {
            "j1": _job_detail_xml("j1", "datasource", "ds-1"),
            "j2": (
                f'<tsResponse {NS}><job id="j2" type="RefreshExtract" finishCode="0">'
                "<extractRefreshJob><notes>refreshed</notes></extractRefreshJob></job></tsResponse>"
            ),
        }
        client = _client()
        list(client.get_pipelines())

        with caplog.at_level(logging.WARNING):
            assert [run.id for run in client.get_extract_refresh_runs("ds-1")] == ["j1"]
        assert "1 of 2 Tableau refresh jobs" in caplog.text

    def test_a_refresh_task_that_names_no_target_is_reported(self, tableau, caplog):
        self._two_targets(tableau)
        tableau.tasks.append(
            '<task><extractRefresh id="task-no-target" priority="50" consecutiveFailedCount="0" '
            'type="RefreshExtractTask"><schedule frequency="Daily" nextRunAt="2025-03-04T06:00:00Z">'
            '<frequencyDetails start="06:00:00"/></schedule></extractRefresh></task>'
        )

        with caplog.at_level(logging.WARNING):
            pipelines = list(_client().get_pipelines())

        assert [p.name for p in pipelines if p.kind.value == "extractRefresh"] == ["ds-1", "wb-1"]
        assert "Skipping Tableau extract refresh task task-no-target" in caplog.text

    def test_a_forbidden_job_lookup_ends_the_scan(self, tableau, caplog):
        self._two_targets(tableau)
        tableau.jobs = [_background_job_xml(f"j{i}", f"2025-03-0{i}T06:00:00Z") for i in (1, 2)]
        tableau.job_detail_status = 403
        client = _client()
        list(client.get_pipelines())

        with caplog.at_level(logging.WARNING):
            assert client.get_extract_refresh_runs("ds-1") == []
        assert "needs a site administrator" in caplog.text
        assert len([r for r in tableau.requests if "/jobs/" in r.url]) == 1


class TestExtractRefreshListing:
    def test_a_deleted_target_keeps_the_listing_complete(self, tableau):
        tableau.tasks = [_task_xml("t1", "datasource", "ds-gone")]
        client = _client()

        assert list(client.get_extract_refresh_pipelines()) == []
        assert client.extract_refresh_listing_complete is True

    def test_an_unreadable_target_marks_the_listing_partial(self, tableau, monkeypatch):
        tableau.tasks = [_task_xml("t1", "datasource", "ds-1")]
        client = _client()
        monkeypatch.setattr(
            client.tableau_server.datasources, "get_by_id", lambda _id: (_ for _ in ()).throw(RuntimeError("timeout"))
        )

        assert list(client.get_extract_refresh_pipelines()) == []
        assert client.extract_refresh_listing_complete is False

    def test_a_failed_task_listing_marks_the_listing_partial(self, tableau):
        tableau.tasks = None
        client = _client()

        list(client.get_extract_refresh_pipelines())

        assert client.extract_refresh_listing_complete is False

    def test_probe_reads_tasks_and_the_filtered_jobs_listing(self, tableau):
        _client().test_get_extract_refresh_jobs()

        assert len(tableau.calls_to("/tasks/extractRefreshes")) == 1
        query = parse_qs(urlparse(tableau.calls_to("/jobs")[0].url).query)
        assert query["filter"] == ["jobType:in:[refresh_extracts,increment_extracts]"]
        assert query["pageSize"] == ["1"]


class _Throttled(BaseHTTPRequestHandler):
    """Answers like Tableau Cloud once a site's hourly quota is used up."""

    retry_after = "687"

    def do_GET(self):
        self.send_response(429)
        self.send_header("Retry-After", self.retry_after)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def log_message(self, *args):
        pass


class _DropsOneConnection(BaseHTTPRequestHandler):
    """Closes the first connection unanswered, as a proxy resetting it would."""

    dropped = False

    def do_GET(self):
        if not type(self).dropped:
            type(self).dropped = True
            self.close_connection = True
            return
        self.send_response(200)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def log_message(self, *args):
        pass


@contextmanager
def _serving(handler: type[BaseHTTPRequestHandler]) -> Iterator[str]:
    server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        yield f"http://127.0.0.1:{server.server_port}/flows"
    finally:
        server.shutdown()


class TestNetworkLimits:
    def test_a_stalled_server_fails_instead_of_hanging(self, monkeypatch):
        """A host that accepts the connection and never answers must end the run."""
        monkeypatch.setattr(client_module, "HTTP_TIMEOUT", (1, 1))
        with socket.socket() as stalled:
            stalled.bind(("127.0.0.1", 0))
            stalled.listen()
            config = TableauPipelineConnection(
                hostPort=f"http://127.0.0.1:{stalled.getsockname()[1]}",
                authType={"personalAccessTokenName": "pat", "personalAccessTokenSecret": "secret"},
                siteName="MarketingTeam",
            )
            outcome: list[BaseException] = []

            def connect():
                try:
                    TableauPipelineClient(
                        tableau_server_auth=PersonalAccessTokenAuth("pat", "secret", site_id="MarketingTeam"),
                        config=config,
                        verify_ssl=None,
                    )
                except requests.exceptions.ReadTimeout as exc:
                    outcome.append(exc)

            attempt = threading.Thread(target=connect, daemon=True)
            attempt.start()
            attempt.join(timeout=15)

            assert not attempt.is_alive(), "the client is still waiting on a server that never answers"
            assert outcome, "connecting to a server that never answers must fail"

    def test_a_read_timeout_is_not_retried(self, monkeypatch):
        """The host took the request and went silent; another attempt would only
        add another full read timeout."""
        monkeypatch.setattr("urllib3.util.retry.time.sleep", lambda _: None)
        accepted: list[socket.socket] = []
        with socket.socket() as silent:
            silent.bind(("127.0.0.1", 0))
            silent.listen()

            def hold():
                while True:
                    try:
                        accepted.append(silent.accept()[0])
                    except OSError:
                        return

            threading.Thread(target=hold, daemon=True).start()
            with pytest.raises(requests.exceptions.ReadTimeout):
                client_module._retrying_session().get(
                    f"http://127.0.0.1:{silent.getsockname()[1]}/flows", timeout=(1, 0.2)
                )

        assert len(accepted) == 1

    def test_a_dropped_connection_is_retried(self, monkeypatch):
        """Only a read timeout is final; a connection reset part way recovers."""
        monkeypatch.setattr("urllib3.util.retry.time.sleep", lambda _: None)
        monkeypatch.setattr(_DropsOneConnection, "dropped", False)

        with _serving(_DropsOneConnection) as url:
            response = client_module._retrying_session().get(url)

        assert response.status_code == 200

    @pytest.mark.parametrize("retry_after", ["31", "687"])
    def test_a_long_retry_after_fails_at_once_and_says_why(self, monkeypatch, caplog, retry_after):
        """An exhausted hourly quota answers 429 with a Retry-After that runs to the
        top of the hour; waiting it out would stall the run without a word."""
        slept: list[float] = []
        monkeypatch.setattr("urllib3.util.retry.time.sleep", slept.append)
        monkeypatch.setattr(_Throttled, "retry_after", retry_after)

        with _serving(_Throttled) as url, caplog.at_level(logging.WARNING):
            response = client_module._retrying_session().get(url)

        assert response.status_code == 429
        assert slept == []
        assert f"Retry-After {retry_after}s" in caplog.text

    def test_a_short_retry_after_is_waited_out_and_says_so(self, monkeypatch, caplog):
        slept: list[float] = []
        monkeypatch.setattr("urllib3.util.retry.time.sleep", slept.append)
        monkeypatch.setattr(_Throttled, "retry_after", "30")

        with _serving(_Throttled) as url, caplog.at_level(logging.WARNING):
            response = client_module._retrying_session().get(url)

        assert response.status_code == 429
        assert slept == [30, 30, 30]
        assert caplog.text.count("Retry-After 30s") == 3
