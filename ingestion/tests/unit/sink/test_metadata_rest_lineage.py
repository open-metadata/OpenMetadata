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
"""
How the sink writes lineage: edges are buffered and sent in batches, and every edge is counted and
every refused one reported.

Either.right must stay non-None even for producers that build id-only edge references (dbt, pipeline
sources, external tables): ReturnStep.run only counts a record in scanned status when it is set.
"""

from unittest.mock import MagicMock

from requests.exceptions import HTTPError

from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.type.bulkOperationResult import BulkOperationResult
from metadata.generated.schema.type.bulkOperationResult import Response as BulkResponse
from metadata.generated.schema.type.entityLineage import ColumnLineage, EntitiesEdge, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.models.ometa_lineage import OMetaDeleteLineageBySource, OMetaLineageRequest
from metadata.ingestion.sink.metadata_rest import MetadataRestSink, MetadataRestSinkConfig

FROM_ID = "d311bdf2-c4a9-4be3-9937-3b26309759af"
TO_ID = "abea43f7-ccc2-4daf-9dfb-115549461244"
FROM_FQN = "svc.db.sch.source"


def make_sink(refused=()):
    metadata = MagicMock()
    metadata.add_lineage_in_bulk.return_value = BulkOperationResult(
        status="success",
        failedRequest=[BulkResponse(request=edge, message=message, status=400) for edge, message in refused],
    )
    return MetadataRestSink(config=MetadataRestSinkConfig(bulk_sink_batch_size=3), metadata=metadata)


def lineage_request(with_fqn):
    from_entity = (
        EntityReference(id=FROM_ID, type="table", fullyQualifiedName=FROM_FQN)
        if with_fqn
        else EntityReference(id=FROM_ID, type="table")
    )
    return AddLineageRequest(
        edge=EntitiesEdge(
            fromEntity=from_entity,
            toEntity=EntityReference(id=TO_ID, type="table"),
            lineageDetails=LineageDetails(source=LineageSource.QueryLineage),
        )
    )


def sent(sink):
    return [len(call.args[0]) for call in sink.metadata.add_lineage_in_bulk.call_args_list]


class TestWriteLineage:
    def test_an_edge_is_counted_by_its_source(self):
        assert make_sink().write_lineage(lineage_request(with_fqn=True)).right == FROM_FQN

    def test_an_id_only_reference_is_counted_by_type_and_id(self):
        assert make_sink().write_lineage(lineage_request(with_fqn=False)).right == f"table:{FROM_ID}"

    def test_edges_are_sent_in_batches_and_the_rest_on_close(self):
        sink = make_sink()
        for _ in range(4):
            sink.run(lineage_request(with_fqn=True))
        assert sent(sink) == [3]

        sink.close()

        assert sent(sink) == [3, 1]

    def test_wide_edges_are_sent_before_the_batch_is_full(self, monkeypatch):
        monkeypatch.setattr("metadata.ingestion.sink.metadata_rest.MAX_COLUMN_MAPPINGS_IN_A_BATCH", 2)
        sink = make_sink()
        wide = lineage_request(with_fqn=True)
        wide.edge.lineageDetails.columnsLineage = [
            ColumnLineage(fromColumns=["a.b.c.d.x"], toColumn="a.b.c.e.x"),
            ColumnLineage(fromColumns=["a.b.c.d.y"], toColumn="a.b.c.e.y"),
        ]

        sink.run(wide)

        assert sent(sink) == [1]

    def test_every_refused_edge_is_reported(self):
        refused = lineage_request(with_fqn=True).edge.model_dump(mode="json", exclude_none=True)
        sink = make_sink(refused=[(refused, "no such table"), ("two", "not allowed")])
        for _ in range(3):
            sink.run(lineage_request(with_fqn=True))

        assert [failure.error for failure in sink.status.failures] == [
            f"{FROM_FQN} -> table:{TO_ID}: no such table",
            "two: not allowed",
        ]

    def test_a_batch_that_cannot_be_sent_is_reported(self):
        sink = make_sink()
        sink.metadata.add_lineage_in_bulk.side_effect = HTTPError("server is down")
        for _ in range(3):
            sink.run(lineage_request(with_fqn=True))

        assert [failure.error for failure in sink.status.failures] == [
            "Failed to send a batch of 3 lineage edges: server is down"
        ]


class TestOverrideLineage:
    @staticmethod
    def _override(to_id):
        request = lineage_request(with_fqn=True)
        request.edge.toEntity = EntityReference(id=to_id, type="table")
        return OMetaLineageRequest(override_lineage=True, lineage_request=request)

    def test_a_delete_waits_for_buffered_edges_of_the_same_entity(self):
        sink = make_sink()
        sink.run(self._override(TO_ID))
        sink.run(self._override(TO_ID))

        assert sent(sink) == [1]

    def test_a_delete_of_another_entity_does_not_cut_the_batch(self):
        sink = make_sink()
        sink.run(self._override(TO_ID))
        sink.run(self._override(FROM_ID))

        assert sent(sink) == []


class TestDeleteLineageBySource:
    """An override with no edge left to write still has to clear the source's old edges (#37092)."""

    @staticmethod
    def _run(entity):
        sink = make_sink()
        sink.run(OMetaDeleteLineageBySource(entity=entity, source=LineageSource.DbtLineage))
        return sink

    def test_deletes_by_id(self):
        sink = self._run(EntityReference(id=TO_ID, type="table"))

        sink.metadata.delete_lineage_by_source.assert_called_once_with(
            entity_type="table", entity_id=TO_ID, source="DbtLineage"
        )

    def test_falls_back_to_the_fqn(self):
        sink = self._run(EntityReference.model_construct(id=None, type="table", fullyQualifiedName=FROM_FQN))

        sink.metadata.delete_lineage_by_source.assert_not_called()
        sink.metadata.delete_lineage_by_source_by_name.assert_called_once_with(
            entity_type="table", entity_fqn=FROM_FQN, source="DbtLineage"
        )

    def test_a_reference_with_neither_deletes_nothing(self, caplog):
        sink = self._run(EntityReference.model_construct(id=None, type="table", fullyQualifiedName=None))

        sink.metadata.delete_lineage_by_source.assert_not_called()
        sink.metadata.delete_lineage_by_source_by_name.assert_not_called()
        assert "neither id nor fullyQualifiedName" in caplog.text

    def test_is_neither_counted_nor_failed(self):
        """Nothing is ingested, so the run summary must not count it as a record."""
        sink = self._run(EntityReference(id=TO_ID, type="table"))

        assert (sink.status.records, sink.status.failures) == ([], [])


def test_delete_lineage_by_source_clears_the_view_lineage_of_the_entity():
    """A view that reads no table any more has no edge to carry the override delete (#37091)."""
    sink = make_sink()

    sink.run(
        OMetaDeleteLineageBySource(entity=EntityReference(id=TO_ID, type="table"), source=LineageSource.ViewLineage)
    )

    sink.metadata.delete_lineage_by_source.assert_called_once_with(
        entity_type="table", entity_id=TO_ID, source="ViewLineage"
    )
    # Nothing is ingested, so the run summary counts nothing
    assert (sink.status.records, sink.status.failures) == ([], [])
