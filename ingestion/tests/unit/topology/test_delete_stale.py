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
Validate that stale-entity detection is delegated to the server and only falls back to the
legacy client-side paginate-and-diff against older servers.
"""

import contextlib
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import MagicMock

import pytest
from pydantic import BaseModel
from requests.exceptions import HTTPError

from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.type.bulkOperationResult import BulkOperationResult
from metadata.ingestion.api.delete import SourceListing, delete_entity_by_name, delete_entity_from_source
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.ometa.client import REST, APIError, ClientConfig, RestTransportError
from metadata.ingestion.ometa.ometa_api import OpenMetadata


class MockEntity:
    """Stand-in entity type; only used as a key for get_suffix / list_all_entities."""


class _Fqn(BaseModel):
    root: str


class _MockEntity(BaseModel):
    """A minimal pydantic Entity for the legacy diff path (DeleteEntity.entity is a BaseModel)."""

    fullyQualifiedName: _Fqn  # noqa: N815


def _entity(fqn: str) -> _MockEntity:
    return _MockEntity(fullyQualifiedName=_Fqn(root=fqn))


class TestDeleteStaleEntitiesMixin:
    """Unit tests for OpenMetadata.delete_stale_entities."""

    def test_builds_request_and_returns_result(self):
        metadata = MagicMock()
        metadata.get_suffix.return_value = "/tables"
        metadata.client.delete.return_value = {
            "status": "success",
            "numberOfRowsProcessed": 1,
            "numberOfRowsPassed": 1,
            "numberOfRowsFailed": 0,
        }

        result = OpenMetadata.delete_stale_entities(
            metadata,
            entity=MockEntity,
            scope_params={"databaseSchema": "svc.db.sch"},
            live_fqns={"svc.db.sch.t1", "svc.db.sch.t2"},
            recursive=True,
        )

        assert isinstance(result, BulkOperationResult)
        metadata.client.delete.assert_called_once()
        url, kwargs = (
            metadata.client.delete.call_args.args[0],
            metadata.client.delete.call_args.kwargs,
        )
        assert url == "/tables/deleteStale"
        body = kwargs["json"]
        assert body["scopeFqn"] == "svc.db.sch"
        assert body["scopeEntityType"] == "databaseSchema"
        assert body["recursive"] is True
        assert sorted(body["seenFqns"]) == ["svc.db.sch.t1", "svc.db.sch.t2"]

    def test_returns_none_when_endpoint_missing(self):
        """A 404 from the server means the endpoint is unavailable - fall back, don't raise."""
        metadata = MagicMock()
        metadata.get_suffix.return_value = "/tables"
        http_error = MagicMock()
        http_error.response.status_code = 404
        metadata.client.delete.side_effect = APIError({"message": "not found"}, http_error)

        result = OpenMetadata.delete_stale_entities(
            metadata,
            entity=MockEntity,
            scope_params={"database": "svc.db"},
            live_fqns=[],
            recursive=True,
        )

        assert result is None

    def test_raises_on_non_404_errors(self):
        metadata = MagicMock()
        metadata.get_suffix.return_value = "/tables"
        http_error = MagicMock()
        http_error.response.status_code = 500
        metadata.client.delete.side_effect = APIError({"message": "boom"}, http_error)

        with pytest.raises(APIError):
            OpenMetadata.delete_stale_entities(
                metadata,
                entity=MockEntity,
                scope_params={"database": "svc.db"},
                live_fqns=[],
            )

    def test_missing_scope_returns_empty_result(self):
        """A missing scope is a server-side no-op: it returns 200 + an empty BulkOperationResult
        (zero rows), which the client passes through so the caller does not fall back to legacy."""
        metadata = MagicMock()
        metadata.get_suffix.return_value = "/tables"
        metadata.client.delete.return_value = {
            "status": "success",
            "numberOfRowsProcessed": 0,
            "numberOfRowsPassed": 0,
            "numberOfRowsFailed": 0,
        }

        result = OpenMetadata.delete_stale_entities(
            metadata,
            entity=MockEntity,
            scope_params={"databaseSchema": "svc.db.sch"},
            live_fqns=[],
        )

        assert isinstance(result, BulkOperationResult)
        assert result.numberOfRowsProcessed.root == 0

    def test_requires_scope(self):
        metadata = MagicMock()
        with pytest.raises(ValueError):
            OpenMetadata.delete_stale_entities(
                metadata,
                entity=MockEntity,
                scope_params=None,
                live_fqns=[],
            )


class TestDeleteEntityFromSource:
    """Unit tests for delete_entity_from_source - server-first with a legacy fallback."""

    def test_delegates_to_server_and_yields_nothing(self):
        """When the server handles stale deletion, nothing is pushed through the sink."""
        metadata = MagicMock()
        metadata.delete_stale_entities.return_value = BulkOperationResult(
            numberOfRowsProcessed=2, numberOfRowsPassed=2, numberOfRowsFailed=0
        )

        results = list(
            delete_entity_from_source(
                metadata=metadata,
                entity_type=MockEntity,
                entity_source_state={"svc.db.sch.t1"},
                recursive=True,
                params={"databaseSchema": "svc.db.sch"},
            )
        )

        barriers = [r for r in results if isinstance(r.right, Barrier)]
        deletes = [r for r in results if not isinstance(r.right, Barrier)]
        assert len(barriers) == 1
        assert deletes == []
        metadata.delete_stale_entities.assert_called_once_with(
            entity=MockEntity,
            scope_params={"databaseSchema": "svc.db.sch"},
            live_fqns={"svc.db.sch.t1"},
            recursive=True,
            allow_empty_seen=False,
        )
        # The connector must not paginate the API itself when the server handled it.
        metadata.list_all_entities.assert_not_called()

    def test_falls_back_to_legacy_when_endpoint_missing(self):
        """An old server (delete_stale_entities returns None) falls back to client-side diff."""
        metadata = MagicMock()
        metadata.delete_stale_entities.return_value = None
        metadata.list_all_entities.return_value = [
            _entity("svc.db.sch.t1"),
            _entity("svc.db.sch.t2"),
            _entity("svc.db.sch.t3"),
        ]

        results = list(
            delete_entity_from_source(
                metadata=metadata,
                entity_type=MockEntity,
                entity_source_state={"svc.db.sch.t1"},
                recursive=True,
                params={"databaseSchema": "svc.db.sch"},
            )
        )

        metadata.list_all_entities.assert_called_once()
        deleted_fqns = {r.right.entity.fullyQualifiedName.root for r in results if not isinstance(r.right, Barrier)}
        assert deleted_fqns == {"svc.db.sch.t2", "svc.db.sch.t3"}


def _scope_sent_to_server(params):
    """Run a stale deletion and return the scope dict that reached delete_stale_entities."""
    metadata = MagicMock()
    metadata.delete_stale_entities.return_value = BulkOperationResult(
        numberOfRowsProcessed=1, numberOfRowsPassed=1, numberOfRowsFailed=0
    )
    list(
        delete_entity_from_source(
            metadata=metadata,
            entity_type=MockEntity,
            entity_source_state={"svc.d1"},
            recursive=True,
            params=params,
        )
    )
    return metadata.delete_stale_entities.call_args.kwargs["scope_params"]


class TestServiceScopeIsSentAsFqn:
    """
    deleteStale resolves the scope against the stored FQN. Callers pass the service *name*, which
    for a name needing quotes (a dot, e.g. a version number) is not the FQN - so the scope never
    resolved and stale deletion silently deleted nothing.
    """

    def test_service_name_with_a_dot_is_sent_quoted(self):
        assert _scope_sent_to_server({"service": "Looker- 2.0 Test"}) == {"service": '"Looker- 2.0 Test"'}

    def test_service_name_without_a_dot_is_sent_unchanged(self):
        assert _scope_sent_to_server({"service": "Looker Prod"}) == {"service": "Looker Prod"}

    def test_already_quoted_service_name_is_not_double_quoted(self):
        assert _scope_sent_to_server({"service": '"Looker- 2.0 Test"'}) == {"service": '"Looker- 2.0 Test"'}

    def test_non_service_scopes_are_never_quoted(self):
        """These already arrive as FQNs; quoting a multi-part FQN would break a working scope."""
        assert _scope_sent_to_server({"databaseSchema": "svc.db.sch"}) == {"databaseSchema": "svc.db.sch"}
        assert _scope_sent_to_server({"database": "svc.db"}) == {"database": "svc.db"}

    def test_service_stays_the_first_key(self):
        """delete_stale_entities reads the scope from the first entry, so order must survive."""
        scope = _scope_sent_to_server({"service": "Drive. 2.0", "directory": "d1"})
        assert next(iter(scope.items())) == ("service", '"Drive. 2.0"')

    def test_caller_params_are_not_mutated(self):
        """The legacy fallback reuses the caller's dict and needs the raw name in it."""
        params = {"service": "Looker- 2.0 Test"}
        _scope_sent_to_server(params)
        assert params == {"service": "Looker- 2.0 Test"}

    def test_unquotable_service_name_is_passed_through(self):
        """A name quote_name rejects must not blow up the whole delete stage."""
        assert _scope_sent_to_server({"service": 'Looker "Prod"'}) == {"service": 'Looker "Prod"'}

    def test_legacy_fallback_lists_by_the_raw_service_name(self):
        """`?service=` matches a service by name, so the fallback must not get the quoted FQN."""
        metadata = MagicMock()
        metadata.delete_stale_entities.return_value = None
        metadata.list_all_entities.return_value = [_entity("svc.d1"), _entity("svc.d2")]

        results = list(
            delete_entity_from_source(
                metadata=metadata,
                entity_type=MockEntity,
                entity_source_state={"svc.d1"},
                recursive=True,
                params={"service": "Looker- 2.0 Test"},
            )
        )

        assert metadata.list_all_entities.call_args.kwargs["params"] == {"service": "Looker- 2.0 Test"}
        deleted_fqns = {r.right.entity.fullyQualifiedName.root for r in results if not isinstance(r.right, Barrier)}
        assert deleted_fqns == {"svc.d2"}

    def test_quoted_fqn_reaches_the_wire(self):
        """End to end through the real client: the request body carries the service FQN."""
        metadata = MagicMock()
        metadata.get_suffix.return_value = "/dashboards"
        metadata.client.delete.return_value = {
            "status": "success",
            "numberOfRowsProcessed": 3,
            "numberOfRowsPassed": 3,
            "numberOfRowsFailed": 0,
        }
        metadata.delete_stale_entities = lambda **kwargs: OpenMetadata.delete_stale_entities(metadata, **kwargs)

        list(
            delete_entity_from_source(
                metadata=metadata,
                entity_type=MockEntity,
                entity_source_state={'"Looker- 2.0 Test".1'},
                recursive=True,
                params={"service": "Looker- 2.0 Test"},
            )
        )

        body = metadata.client.delete.call_args.kwargs["json"]
        assert body["scopeFqn"] == '"Looker- 2.0 Test"'
        assert body["scopeEntityType"] == "service"


class TestSourceListing:
    """An empty run is trusted only when the connector proves its listing was complete."""

    @pytest.mark.parametrize(
        "listing, confirmed",
        [
            (SourceListing(is_complete=True), True),
            (SourceListing(listed=2, filtered=2, is_complete=True), True),
            (SourceListing(), False),
            (SourceListing(listed=2, filtered=2), False),
            (SourceListing(listed=2, filtered=2, is_complete=True, has_failed=True), False),
            (SourceListing(listed=2, filtered=1, is_complete=True), False),
        ],
        ids=[
            "complete-and-empty",
            "complete-and-everything-filtered",
            "never-confirmed",
            "everything-filtered-but-unconfirmed",
            "a-fetch-failed",
            "an-entity-survived-the-filters",
        ],
    )
    def test_confirms_nothing_to_ingest(self, listing, confirmed):
        assert listing.confirms_nothing_to_ingest is confirmed

    def test_counts_build_up_through_the_listing_api(self):
        listing = SourceListing()
        listing.count_listed()
        listing.count_listed()
        listing.count_filtered()
        listing.count_filtered()
        listing.mark_complete()

        assert listing.confirms_nothing_to_ingest is True


def _body_on_the_wire(entity_source_state, source_listing):
    """Run a stale deletion through the real client and return the request body it sent."""
    metadata = MagicMock()
    metadata.get_suffix.return_value = "/dashboard/datamodels"
    metadata.client.delete.return_value = {
        "status": "success",
        "numberOfRowsProcessed": 0,
        "numberOfRowsPassed": 0,
        "numberOfRowsFailed": 0,
    }
    metadata.delete_stale_entities = lambda **kwargs: OpenMetadata.delete_stale_entities(metadata, **kwargs)
    list(
        delete_entity_from_source(
            metadata=metadata,
            entity_type=MockEntity,
            entity_source_state=entity_source_state,
            params={"service": "powerbi"},
            source_listing=source_listing,
        )
    )
    return metadata.client.delete.call_args.kwargs["json"]


class TestConfirmedEmptyListing:
    """
    The server deletes nothing for an empty seen-set unless the request marks the empty run
    authoritative, which the client does only when the connector confirmed its listing.
    """

    def test_confirmed_empty_listing_marks_the_empty_run_authoritative(self):
        body = _body_on_the_wire(set(), SourceListing(listed=3, filtered=3, is_complete=True))

        assert body["seenFqns"] == []
        assert body["allowEmptySeenFqns"] is True

    def test_unconfirmed_listing_leaves_the_empty_run_ambiguous(self):
        body = _body_on_the_wire(set(), SourceListing(listed=3, filtered=3))

        assert "allowEmptySeenFqns" not in body

    def test_no_listing_leaves_the_empty_run_ambiguous(self):
        body = _body_on_the_wire(set(), None)

        assert "allowEmptySeenFqns" not in body

    def test_flag_is_sent_only_with_an_empty_seen_set(self):
        """Servers that predate the field reject it, so it goes out only where it changes the outcome."""
        metadata = MagicMock()
        metadata.get_suffix.return_value = "/dashboard/datamodels"
        metadata.client.delete.return_value = {
            "status": "success",
            "numberOfRowsProcessed": 1,
            "numberOfRowsPassed": 1,
            "numberOfRowsFailed": 0,
        }

        OpenMetadata.delete_stale_entities(
            metadata,
            entity=MockEntity,
            scope_params={"service": "powerbi"},
            live_fqns={"powerbi.model.ds-1"},
            allow_empty_seen=True,
        )

        assert "allowEmptySeenFqns" not in metadata.client.delete.call_args.kwargs["json"]


_READ_TIMEOUT_SECONDS = 1


@contextlib.contextmanager
def _om_server(respond):
    """A localhost stand-in for the server that records each DELETE path and answers it with ``respond``."""
    paths = []

    class Handler(BaseHTTPRequestHandler):
        def do_DELETE(self):
            self.rfile.read(int(self.headers.get("Content-Length", 0)))
            paths.append(self.path)
            respond(self)

        def log_message(self, *_args):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    worker = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
    worker.start()
    try:
        yield f"http://127.0.0.1:{server.server_port}", paths
    finally:
        server.shutdown()
        server.server_close()
        worker.join(timeout=5)


def _keep_deleting_past_the_read_timeout(_handler):
    time.sleep(_READ_TIMEOUT_SECONDS + 2)


def _drop_the_connection_while_deleting(handler):
    """Like a proxy that cuts a long call: the connection closes unanswered, after the server got the request."""
    handler.close_connection = True


def _answer_like_a_gateway_that_stopped_waiting(handler):
    body = b"<html><body><h1>504 Gateway Time-out</h1></body></html>"
    handler.send_response(504)
    handler.send_header("Content-Type", "text/html")
    handler.send_header("Content-Length", str(len(body)))
    handler.end_headers()
    handler.wfile.write(body)


def _answer_like_a_gateway_whose_error_has_no_top_level_code(handler):
    body = b'{"fault":{"faultstring":"Gateway Timeout","detail":{"errorcode":"GatewayTimeout"}}}'
    handler.send_response(504)
    handler.send_header("Content-Type", "application/json")
    handler.send_header("Content-Length", str(len(body)))
    handler.end_headers()
    handler.wfile.write(body)


def _metadata_over_http(base_url):
    """OMeta whose deleteStale call goes through the real REST client and its transport retries."""
    metadata = MagicMock()
    metadata.get_suffix.return_value = "/tables"
    metadata.client = REST(ClientConfig(base_url=base_url, timeout=(2, _READ_TIMEOUT_SECONDS), retry_wait=0))
    metadata.delete_stale_entities = lambda **kwargs: OpenMetadata.delete_stale_entities(metadata, **kwargs)
    return metadata


class TestStaleDeleteIsSentOnce:
    """
    The server keeps deleting after the client stops waiting, so a deleteStale sent again runs a
    second pass over the same rows alongside the first.
    """

    def test_timed_out_stale_delete_is_sent_once_and_names_its_scope(self):
        with _om_server(_keep_deleting_past_the_read_timeout) as (base_url, paths):
            results = list(
                delete_entity_from_source(
                    metadata=_metadata_over_http(base_url),
                    entity_type=Table,
                    entity_source_state={"svc.db.sch.t1"},
                    params={"databaseSchema": "svc.db.sch"},
                )
            )

        failure = next(result.left for result in results if result.left is not None)
        assert paths == ["/v1/tables/deleteStale"]
        assert failure.error.startswith(
            "Error deleting stale Table in databaseSchema [svc.db.sch]: Transport failure on DELETE"
        )

    def test_stale_delete_is_sent_once_when_a_gateway_times_out(self):
        with _om_server(_answer_like_a_gateway_that_stopped_waiting) as (base_url, paths), pytest.raises(HTTPError):
            OpenMetadata.delete_stale_entities(
                _metadata_over_http(base_url),
                entity=Table,
                scope_params={"databaseSchema": "svc.db.sch"},
                live_fqns={"svc.db.sch.t1"},
            )

        assert paths == ["/v1/tables/deleteStale"]

    def test_stale_delete_is_sent_once_when_its_connection_drops(self):
        with _om_server(_drop_the_connection_while_deleting) as (base_url, paths), pytest.raises(RestTransportError):
            OpenMetadata.delete_stale_entities(
                _metadata_over_http(base_url),
                entity=Table,
                scope_params={"databaseSchema": "svc.db.sch"},
                live_fqns={"svc.db.sch.t1"},
            )

        assert paths == ["/v1/tables/deleteStale"]

    def test_unreadable_gateway_error_fails_instead_of_deleting_client_side(self):
        """Only a 404 means an older server; anything else must not start the legacy client-side pass."""
        with _om_server(_answer_like_a_gateway_whose_error_has_no_top_level_code) as (base_url, paths):
            metadata = _metadata_over_http(base_url)
            metadata.list_all_entities.return_value = [_entity("svc.db.sch.t1"), _entity("svc.db.sch.t2")]
            results = list(
                delete_entity_from_source(
                    metadata=metadata,
                    entity_type=Table,
                    entity_source_state={"svc.db.sch.t1"},
                    params={"databaseSchema": "svc.db.sch"},
                )
            )

        deletes = [result.right for result in results if isinstance(result.right, DeleteEntity)]
        failures = [result.left for result in results if result.left is not None]
        assert deletes == []
        assert len(failures) == 1
        assert failures[0].error.startswith("Error deleting stale Table in databaseSchema [svc.db.sch]: ")
        assert paths == ["/v1/tables/deleteStale"]


def test_failed_delete_by_name_names_the_entity_type():
    metadata = MagicMock()
    metadata.get_by_name.side_effect = RuntimeError("lookup failed")

    results = list(delete_entity_by_name(metadata, entity_type=Table, entity_names=["svc.db.sch.t1"]))

    assert results[0].left.error == "Error deleting Table: lookup failed"


def _stale_deletion(entity_source_state, source_listing):
    """Run a stale deletion through the real client; return what it yielded and the bodies it sent."""
    metadata = MagicMock()
    metadata.get_suffix.return_value = "/dashboards"
    metadata.client.delete.return_value = {
        "status": "success",
        "numberOfRowsProcessed": 1,
        "numberOfRowsPassed": 1,
        "numberOfRowsFailed": 0,
    }
    metadata.delete_stale_entities = lambda **kwargs: OpenMetadata.delete_stale_entities(metadata, **kwargs)
    yielded = list(
        delete_entity_from_source(
            metadata=metadata,
            entity_type=MockEntity,
            entity_source_state=entity_source_state,
            params={"service": "powerbi"},
            source_listing=source_listing,
        )
    )
    return yielded, [sent.kwargs["json"] for sent in metadata.client.delete.call_args_list]


class TestFailedListing:
    """
    A fetch that failed leaves live entities out of the seen-set, empty or not, and the server
    soft-deletes whatever a non-empty seen-set leaves out: a failed listing deletes nothing.
    """

    @pytest.mark.parametrize(
        "entity_source_state",
        [set(), {"powerbi.report-1"}],
        ids=["empty-seen-set", "partial-seen-set"],
    )
    def test_a_failed_listing_sends_no_stale_deletion(self, entity_source_state):
        yielded, sent = _stale_deletion(entity_source_state, SourceListing(listed=2, has_failed=True))

        assert [either.left.error for either in yielded] == [
            "Not marking any MockEntity in service [powerbi] as deleted: the source could not list all of them in this run"
        ]
        assert sent == []

    def test_the_same_seen_set_is_sent_when_no_fetch_failed(self):
        yielded, sent = _stale_deletion({"powerbi.report-1"}, SourceListing(listed=2))

        assert [type(either.right) for either in yielded] == [Barrier]
        assert [body["seenFqns"] for body in sent] == [["powerbi.report-1"]]

    def test_a_failed_listing_never_reaches_the_legacy_fallback(self):
        """Against a server without deleteStale the legacy diff would delete every unseen entity."""
        metadata = MagicMock()
        metadata.delete_stale_entities.return_value = None
        metadata.list_all_entities.return_value = [_entity("powerbi.report-1"), _entity("powerbi.report-2")]

        yielded = list(
            delete_entity_from_source(
                metadata=metadata,
                entity_type=MockEntity,
                entity_source_state={"powerbi.report-1"},
                params={"service": "powerbi"},
                source_listing=SourceListing(has_failed=True),
            )
        )

        assert [either.left.name for either in yielded] == ["Delete Entity"]
        assert metadata.list_all_entities.call_count == 0
