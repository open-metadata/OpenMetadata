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
Tests for temporary table lineage graph processing functionality.

These tests cover the graph-based lineage processing used when
`enableTempTableLineage` is enabled: get_lineage_by_graph joins lineage
through tables that are not in OpenMetadata, and the helpers that build
each stitched edge.
"""

from unittest.mock import MagicMock, patch
from uuid import uuid4

import networkx as nx

from metadata.generated.schema.type.basic import Uuid
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityLineage import TempLineageTable
from metadata.ingestion.lineage.sql_lineage import (
    _build_table_lineage,
    _build_temp_table_lineage,
    _get_lineage_for_path,
    _stitchable_targets,
    get_lineage_by_graph,
    get_lineage_by_procedure_graph,
)


class TestGetLineageByGraph:
    """Tests for get_lineage_by_graph function"""

    def test_none_graph_returns_nothing(self):
        """Test that None graph yields no results"""
        mock_metadata = MagicMock()

        results = list(get_lineage_by_graph(None, mock_metadata))

        assert results == []

    def test_empty_graph_returns_nothing(self):
        """Test that empty graph yields no results"""
        graph = nx.DiGraph()
        mock_metadata = MagicMock()

        results = list(get_lineage_by_graph(graph, mock_metadata))

        assert results == []

    def test_disconnected_components_processed_separately(self):
        """Test that disconnected components are processed separately"""
        graph = nx.DiGraph()
        # Component 1: A -> B
        graph.add_edge("A", "B")
        graph.add_node("A", fqns=["service.db.schema.A"])
        graph.add_node("B", fqns=["service.db.schema.B"])

        # Component 2: C -> D
        graph.add_edge("C", "D")
        graph.add_node("C", fqns=["service.db.schema.C"])
        graph.add_node("D", fqns=["service.db.schema.D"])

        mock_metadata = MagicMock()
        mock_metadata.es_search_from_fqn.return_value = []

        # Just verify no exceptions are raised
        results = list(get_lineage_by_graph(graph, mock_metadata))

        # With mocked ES returning nothing, we should get no lineage
        assert len(results) == 0


def _layered_untracked_dag(graph: nx.DiGraph, root: str, layers: int, width: int) -> None:
    """Tables never found in OpenMetadata, each reading three tables of the layer above."""
    previous = [root]
    for layer in range(layers):
        current = [f"untracked.l{layer}_{i}" for i in range(width)]
        for i, node in enumerate(current):
            graph.add_node(node, fqns=[])
            for parent in {previous[(i + k) % len(previous)] for k in range(3)}:
                graph.add_edge(parent, node)
        previous = current


def _resolving_metadata(graph: nx.DiGraph) -> MagicMock:
    """An OpenMetadata client whose search finds every FQN the graph carries."""
    entities = {}
    for _, fqns in graph.nodes(data="fqns"):
        for fqn in fqns or []:
            entity = MagicMock()
            entity.id = Uuid(uuid4())
            entity.fullyQualifiedName.root = fqn
            entity.columns = []
            entities[fqn] = entity
    metadata = MagicMock()
    metadata.es_search_from_fqn.side_effect = lambda entity_type, fqn_search_string, **_: (
        [entities[fqn_search_string]] if fqn_search_string in entities else None
    )
    return metadata


def _stitched(graph: nx.DiGraph) -> dict[tuple[str, str], list[tuple[str, str]]]:
    return {
        (r.right.from_entity_fqn, r.right.to_entity_fqn): [
            (h.fromEntity, h.toEntity) for h in r.right.lineage_details.tempLineageTables
        ]
        for r in get_lineage_by_graph(graph, _resolving_metadata(graph))
    }


def _graph(resolved, edges) -> nx.DiGraph:
    graph = nx.DiGraph()
    for node in {n for edge in edges for n in edge}:
        graph.add_node(node, fqns=[f"svc.db.s.{node}"] if node in resolved else [])
    graph.add_edges_from(edges)
    return graph


class TestGetLineageByGraphWalk:
    """get_lineage_by_graph walks from each table in OpenMetadata to the next ones."""

    def test_chain_of_temp_tables(self):
        graph = _graph({"source", "target"}, [("source", "temp1"), ("temp1", "temp2"), ("temp2", "target")])

        assert _stitched(graph) == {
            ("svc.db.s.source", "svc.db.s.target"): [
                ("svc.db.s.source", "temp1"),
                ("temp1", "temp2"),
                ("temp2", "svc.db.s.target"),
            ]
        }

    def test_temp_tables_converging_from_two_sources(self):
        graph = _graph(
            {"source1", "source2", "target"},
            [("source1", "temp1"), ("source2", "temp2"), ("temp1", "target"), ("temp2", "target")],
        )

        assert set(_stitched(graph)) == {
            ("svc.db.s.source1", "svc.db.s.target"),
            ("svc.db.s.source2", "svc.db.s.target"),
        }

    def test_temp_table_branching_to_two_targets(self):
        graph = _graph({"source", "target1", "target2"}, [("source", "temp"), ("temp", "target1"), ("temp", "target2")])

        assert set(_stitched(graph)) == {
            ("svc.db.s.source", "svc.db.s.target1"),
            ("svc.db.s.source", "svc.db.s.target2"),
        }

    def test_walk_stops_at_the_next_table_in_openmetadata(self):
        """A -> T1 -> B -> T2 -> C yields A -> B and B -> C, never A -> C."""
        graph = _graph({"A", "B", "C"}, [("A", "T1"), ("T1", "B"), ("B", "T2"), ("T2", "C")])

        assert set(_stitched(graph)) == {("svc.db.s.A", "svc.db.s.B"), ("svc.db.s.B", "svc.db.s.C")}

    def test_load_that_reads_its_own_target(self):
        """
        dbt incremental on a temp table with `where ts > (select max(ts) from {{ this }})`:
        SRC -> TMP, TARGET -> TMP, TMP -> TARGET. The cycle has no leaf, which left the
        old root-to-leaf walk with no paths.
        """
        graph = _graph({"SRC", "TARGET"}, [("SRC", "TMP"), ("TARGET", "TMP"), ("TMP", "TARGET")])

        assert _stitched(graph) == {
            ("svc.db.s.SRC", "svc.db.s.TARGET"): [("svc.db.s.SRC", "TMP"), ("TMP", "svc.db.s.TARGET")]
        }

    def test_load_that_reads_its_own_target_with_a_downstream_export(self):
        """The same cycle plus TARGET -> EXPORT (not in OpenMetadata) still yields SRC -> TARGET."""
        graph = _graph(
            {"SRC", "TARGET"},
            [("SRC", "TMP"), ("TARGET", "TMP"), ("TMP", "TARGET"), ("TARGET", "EXPORT")],
        )

        assert set(_stitched(graph)) == {("svc.db.s.SRC", "svc.db.s.TARGET")}

    def test_load_that_reads_its_own_target_under_another_name_emits_no_self_edge(self):
        """The cycle again, with the target read as `TARGET` and written as `db.s.TARGET`."""
        graph = nx.DiGraph()
        for node in ("SRC", "TARGET", "db.s.TARGET"):
            graph.add_node(node, fqns=[f"svc.db.s.{node.rsplit('.', 1)[-1]}"])
        graph.add_edges_from([("SRC", "TMP"), ("TARGET", "TMP"), ("TMP", "db.s.TARGET")])

        assert set(_stitched(graph)) == {("svc.db.s.SRC", "svc.db.s.TARGET")}

    def test_self_loop_on_a_temp_table(self):
        graph = _graph({"A", "B"}, [("A", "T"), ("T", "T"), ("T", "B")])

        assert set(_stitched(graph)) == {("svc.db.s.A", "svc.db.s.B")}

    def test_untracked_tables_emit_nothing(self):
        graph = _graph(set(), [("X", "Y"), ("Y", "Z")])

        assert _stitched(graph) == {}

    def test_default_schema_prefix_is_dropped_from_hops(self):
        graph = _graph({"source", "target"}, [("source", "<default>.temp"), ("<default>.temp", "target")])

        assert _stitched(graph)[("svc.db.s.source", "svc.db.s.target")] == [
            ("svc.db.s.source", "temp"),
            ("temp", "svc.db.s.target"),
        ]

    def test_unicode_and_special_characters_in_table_names(self):
        graph = _graph(
            {"表格_源", "table.with.dots"},
            [("表格_源", "tmp-with-dashes"), ("tmp-with-dashes", "table.with.dots")],
        )

        assert set(_stitched(graph)) == {("svc.db.s.表格_源", "svc.db.s.table.with.dots")}

    def test_large_untracked_branch_does_not_cost_the_stitched_edge(self):
        """
        A -> TMP -> B with TMP also feeding a large DAG of tables never found in
        OpenMetadata. The old walk enumerated every path into that DAG, the root
        timed out, and A -> B was lost.
        """
        graph = _graph({"A", "B"}, [("A", "TMP"), ("TMP", "B")])
        _layered_untracked_dag(graph, "TMP", layers=12, width=30)

        assert set(_stitched(graph)) == {("svc.db.s.A", "svc.db.s.B")}

    def test_many_resolved_tables_chained_through_temp_tables(self):
        """
        dbt-style project: 300 models, each reading up to three earlier models through
        its own temp table. Enumerating every root-to-leaf path through the models took
        minutes and timed roots out; the walk stops at each model.
        """
        edges = []
        expected = 0
        for i in range(1, 300):
            parents = {max(i - k, 0) for k in (1, 2, 3)}
            expected += len(parents)
            edges.extend((f"M{parent}", f"M{i}__TMP") for parent in parents)
            edges.append((f"M{i}__TMP", f"M{i}"))
        graph = _graph({f"M{i}" for i in range(300)}, edges)

        stitched = _stitched(graph)

        assert len(stitched) == expected
        assert stitched[("svc.db.s.M0", "svc.db.s.M1")] == [("svc.db.s.M0", "M1__TMP"), ("M1__TMP", "svc.db.s.M1")]

    def test_routes_from_differently_named_nodes_of_one_table_are_merged(self):
        """Two queries name the same table `A` and `db.s.A`; both temp routes to B are kept."""
        graph = nx.DiGraph()
        graph.add_node("A", fqns=["svc.db.s.A"])
        graph.add_node("db.s.A", fqns=["svc.db.s.A"])
        graph.add_node("B", fqns=["svc.db.s.B"])
        graph.add_edges_from([("A", "T1"), ("T1", "B"), ("db.s.A", "T2"), ("T2", "B")])

        assert _stitched(graph) == {
            ("svc.db.s.A", "svc.db.s.B"): [
                ("svc.db.s.A", "T1"),
                ("T1", "svc.db.s.B"),
                ("svc.db.s.A", "T2"),
                ("T2", "svc.db.s.B"),
            ]
        }

    def test_a_source_tables_edges_are_emitted_before_the_next_source_is_walked(self):
        """Routes are held per source table, not for the whole graph, so memory stays bounded."""
        graph = nx.DiGraph()
        for node in ("A", "T1", "B", "C", "T2"):
            graph.add_node(node, fqns=[f"svc.db.s.{node}"] if node in {"A", "B", "C"} else [])
        graph.add_edges_from([("A", "T1"), ("T1", "B"), ("C", "T2"), ("T2", "B")])
        walked = []
        real = _stitchable_targets

        def _spy(graph, source):
            walked.append(source)
            return real(graph, source)

        with patch("metadata.ingestion.lineage.sql_lineage._stitchable_targets", side_effect=_spy):
            lineage = get_lineage_by_graph(graph, _resolving_metadata(graph))
            first = next(lineage)
            assert (first.right.from_entity_fqn, first.right.to_entity_fqn) == ("svc.db.s.A", "svc.db.s.B")
            assert walked == ["A"]
            assert [(r.right.from_entity_fqn, r.right.to_entity_fqn) for r in lineage] == [("svc.db.s.C", "svc.db.s.B")]

    def test_one_failing_edge_does_not_stop_the_rest(self):
        graph = _graph({"A", "B", "C"}, [("A", "T1"), ("T1", "B"), ("C", "T2"), ("T2", "B")])
        real = _get_lineage_for_path

        def _fail_for_a(**kwargs):
            if kwargs["from_fqn"] == "svc.db.s.A":
                raise RuntimeError("boom")
            return real(**kwargs)

        with patch("metadata.ingestion.lineage.sql_lineage._get_lineage_for_path", side_effect=_fail_for_a):
            assert set(_stitched(graph)) == {("svc.db.s.C", "svc.db.s.B")}


class TestGetLineageByProcedureGraph:
    """Tests for get_lineage_by_procedure_graph function"""

    def test_none_procedure_graph_map(self):
        """Test that None procedure_graph_map yields no results"""
        mock_metadata = MagicMock()

        results = list(get_lineage_by_procedure_graph(None, mock_metadata))

        assert results == []

    def test_empty_procedure_graph_map(self):
        """Test that empty procedure_graph_map yields no results"""
        mock_metadata = MagicMock()

        results = list(get_lineage_by_procedure_graph({}, mock_metadata))

        assert results == []


class TestBuildTempTableLineage:
    """Tests for _build_temp_table_lineage function"""

    def test_simple_two_node_chain(self):
        """Direct source->target with no intermediates produces single hop with FQNs"""
        result = _build_temp_table_lineage(
            table_chain=["source", "target"],
            from_fqn="service.db.schema.source",
            to_fqn="service.db.schema.target",
        )

        assert result == [
            TempLineageTable(
                fromEntity="service.db.schema.source",
                toEntity="service.db.schema.target",
            )
        ]

    def test_single_intermediate(self):
        """source->temp->target produces two hops with FQNs at endpoints"""
        result = _build_temp_table_lineage(
            table_chain=["source", "temp1", "target"],
            from_fqn="service.db.schema.source",
            to_fqn="service.db.schema.target",
        )

        assert result == [
            TempLineageTable(fromEntity="service.db.schema.source", toEntity="temp1"),
            TempLineageTable(fromEntity="temp1", toEntity="service.db.schema.target"),
        ]

    def test_multiple_intermediates(self):
        """source->temp1->temp2->target produces three hops"""
        result = _build_temp_table_lineage(
            table_chain=["source", "temp1", "temp2", "target"],
            from_fqn="service.db.schema.source",
            to_fqn="service.db.schema.target",
        )

        assert result == [
            TempLineageTable(fromEntity="service.db.schema.source", toEntity="temp1"),
            TempLineageTable(fromEntity="temp1", toEntity="temp2"),
            TempLineageTable(fromEntity="temp2", toEntity="service.db.schema.target"),
        ]

    def test_many_intermediates(self):
        """Chain with many temp tables produces correct hops"""
        result = _build_temp_table_lineage(
            table_chain=["src", "t1", "t2", "t3", "t4", "dst"],
            from_fqn="svc.db.sch.src",
            to_fqn="svc.db.sch.dst",
        )

        assert len(result) == 5
        assert result[0] == TempLineageTable(fromEntity="svc.db.sch.src", toEntity="t1")
        assert result[1] == TempLineageTable(fromEntity="t1", toEntity="t2")
        assert result[2] == TempLineageTable(fromEntity="t2", toEntity="t3")
        assert result[3] == TempLineageTable(fromEntity="t3", toEntity="t4")
        assert result[4] == TempLineageTable(fromEntity="t4", toEntity="svc.db.sch.dst")

    def test_single_node_chain(self):
        """Single node chain (edge case) produces direct hop"""
        result = _build_temp_table_lineage(
            table_chain=["only_node"],
            from_fqn="service.db.schema.source",
            to_fqn="service.db.schema.target",
        )

        assert result == [
            TempLineageTable(
                fromEntity="service.db.schema.source",
                toEntity="service.db.schema.target",
            )
        ]

    def test_empty_chain(self):
        """Empty chain produces direct hop"""
        result = _build_temp_table_lineage(
            table_chain=[],
            from_fqn="service.db.schema.source",
            to_fqn="service.db.schema.target",
        )

        assert result == [
            TempLineageTable(
                fromEntity="service.db.schema.source",
                toEntity="service.db.schema.target",
            )
        ]

    def test_fqn_only_at_endpoints(self):
        """Intermediate hops use raw names, not FQNs"""
        result = _build_temp_table_lineage(
            table_chain=["real_table", "#temp_a", "#temp_b", "final_table"],
            from_fqn="svc.db.public.real_table",
            to_fqn="svc.db.public.final_table",
        )

        assert result[0].fromEntity == "svc.db.public.real_table"
        assert result[-1].toEntity == "svc.db.public.final_table"
        assert result[1] == TempLineageTable(fromEntity="#temp_a", toEntity="#temp_b")


class TestBuildTableLineageWithTempField:
    """Tests that _build_table_lineage correctly populates tempLineageTables"""

    def _make_mock_table(self, table_name):
        table = MagicMock()
        table.id = Uuid(uuid4())
        table.name.root = table_name
        table.fullyQualifiedName.root = f"service.db.schema.{table_name}"
        table.columns = []
        return table

    def test_temp_lineage_tables_set_when_provided(self):
        """tempLineageTables is populated on lineage details when provided"""
        from_entity = self._make_mock_table("source")
        to_entity = self._make_mock_table("target")
        hops = [
            TempLineageTable(fromEntity="service.db.schema.source", toEntity="temp1"),
            TempLineageTable(fromEntity="temp1", toEntity="service.db.schema.target"),
        ]

        result = _build_table_lineage(
            from_entity=from_entity,
            to_entity=to_entity,
            from_table_raw_name="source",
            to_table_raw_name="target",
            masked_query=None,
            column_lineage_map={},
            lineage_source=LineageSource.QueryLineage,
            temp_lineage_tables=hops,
        )

        assert result.right is not None
        details = result.right.lineage_details
        assert details.tempLineageTables == hops
        assert details.sqlQuery is None

    def test_temp_lineage_tables_not_set_when_none(self):
        """tempLineageTables is not set when not provided"""
        from_entity = self._make_mock_table("source")
        to_entity = self._make_mock_table("target")

        result = _build_table_lineage(
            from_entity=from_entity,
            to_entity=to_entity,
            from_table_raw_name="source",
            to_table_raw_name="target",
            masked_query="SELECT * FROM source",
            column_lineage_map={},
            lineage_source=LineageSource.QueryLineage,
        )

        assert result.right is not None
        details = result.right.lineage_details
        assert details.tempLineageTables is None
        assert details.sqlQuery is not None

    def test_temp_lineage_tables_not_set_when_empty_list(self):
        """Empty list is falsy, so tempLineageTables stays None"""
        from_entity = self._make_mock_table("source")
        to_entity = self._make_mock_table("target")

        result = _build_table_lineage(
            from_entity=from_entity,
            to_entity=to_entity,
            from_table_raw_name="source",
            to_table_raw_name="target",
            masked_query=None,
            column_lineage_map={},
            temp_lineage_tables=[],
        )

        assert result.right is not None
        assert result.right.lineage_details.tempLineageTables is None


class TestGetLineageForPathTempLineage:
    """Tests that _get_lineage_for_path populates tempLineageTables correctly"""

    def _make_mock_table(self, table_name, fqn):
        table = MagicMock()
        table.id = Uuid(uuid4())
        table.name.root = table_name
        table.fullyQualifiedName.root = fqn
        table.columns = []
        return table

    @patch("metadata.ingestion.lineage.sql_lineage.get_entity_from_es_result")
    def test_lineage_has_temp_table_hops(self, mock_get_entity):
        """Verify _get_lineage_for_path produces tempLineageTables with correct hops"""
        from_table = self._make_mock_table("source", "svc.db.sch.source")
        to_table = self._make_mock_table("target", "svc.db.sch.target")
        mock_get_entity.side_effect = [to_table, from_table]

        mock_metadata = MagicMock()

        result = _get_lineage_for_path(
            from_fqn="svc.db.sch.source",
            to_fqn="svc.db.sch.target",
            from_node="source",
            current_node="target",
            table_chain=["source", "temp1", "temp2", "target"],
            metadata=mock_metadata,
        )

        assert result is not None
        details = result.right.lineage_details
        assert details.tempLineageTables == [
            TempLineageTable(fromEntity="svc.db.sch.source", toEntity="temp1"),
            TempLineageTable(fromEntity="temp1", toEntity="temp2"),
            TempLineageTable(fromEntity="temp2", toEntity="svc.db.sch.target"),
        ]
        assert details.sqlQuery is None

    @patch("metadata.ingestion.lineage.sql_lineage.get_entity_from_es_result")
    def test_lineage_direct_no_intermediates(self, mock_get_entity):
        """Direct path with no temp tables produces single hop"""
        from_table = self._make_mock_table("source", "svc.db.sch.source")
        to_table = self._make_mock_table("target", "svc.db.sch.target")
        mock_get_entity.side_effect = [to_table, from_table]

        mock_metadata = MagicMock()

        result = _get_lineage_for_path(
            from_fqn="svc.db.sch.source",
            to_fqn="svc.db.sch.target",
            from_node="source",
            current_node="target",
            table_chain=["source", "target"],
            metadata=mock_metadata,
        )

        assert result is not None
        details = result.right.lineage_details
        assert details.tempLineageTables == [
            TempLineageTable(fromEntity="svc.db.sch.source", toEntity="svc.db.sch.target"),
        ]

    @patch("metadata.ingestion.lineage.sql_lineage.get_entity_from_es_result")
    def test_no_lineage_when_entities_not_found(self, mock_get_entity):
        """No lineage produced when ES returns no entities"""
        mock_get_entity.return_value = None

        mock_metadata = MagicMock()

        result = _get_lineage_for_path(
            from_fqn="svc.db.sch.source",
            to_fqn="svc.db.sch.target",
            from_node="source",
            current_node="target",
            table_chain=["source", "temp1", "target"],
            metadata=mock_metadata,
        )

        assert result is None


class TestMergedLineageByGraph:
    """Tests that get_lineage_by_graph merges temp lineage across converging paths"""

    def _make_mock_table(self, table_name, fqn):
        table = MagicMock()
        table.id = Uuid(uuid4())
        table.name.root = table_name
        table.fullyQualifiedName.root = fqn
        table.columns = []
        return table

    @patch("metadata.ingestion.lineage.sql_lineage.get_entity_from_es_result")
    def test_converging_paths_produce_single_merged_request(self, mock_get_entity):
        """
        source -> t1 -> target  and  source -> t2 -> target
        should produce ONE lineage request with all 4 hops merged.
        """
        source = self._make_mock_table("source", "svc.db.sch.source")
        target = self._make_mock_table("target", "svc.db.sch.target")

        def side_effect_fn(entity_list):
            if not entity_list:
                return None
            return entity_list[0]

        mock_get_entity.side_effect = side_effect_fn

        mock_metadata = MagicMock()

        def es_search(entity_type, fqn_search_string):
            if "source" in fqn_search_string:
                return [source]
            if "target" in fqn_search_string:
                return [target]
            return []

        mock_metadata.es_search_from_fqn.side_effect = es_search

        graph = nx.DiGraph()
        graph.add_node("source", fqns=["svc.db.sch.source"])
        graph.add_node("t1", fqns=[])
        graph.add_node("t2", fqns=[])
        graph.add_node("target", fqns=["svc.db.sch.target"])
        graph.add_edges_from([("source", "t1"), ("source", "t2"), ("t1", "target"), ("t2", "target")])

        results = list(get_lineage_by_graph(graph, mock_metadata))

        # Should produce exactly one request (not two)
        assert len(results) == 1
        details = results[0].right.lineage_details
        hops = details.tempLineageTables
        assert len(hops) == 4
        assert TempLineageTable(fromEntity="svc.db.sch.source", toEntity="t1") in hops
        assert TempLineageTable(fromEntity="t1", toEntity="svc.db.sch.target") in hops
        assert TempLineageTable(fromEntity="svc.db.sch.source", toEntity="t2") in hops
        assert TempLineageTable(fromEntity="t2", toEntity="svc.db.sch.target") in hops

    @patch("metadata.ingestion.lineage.sql_lineage.get_entity_from_es_result")
    def test_different_targets_produce_separate_requests(self, mock_get_entity):
        """
        source -> t1 -> target1  and  source -> t2 -> target2
        should produce TWO separate lineage requests.
        """
        source = self._make_mock_table("source", "svc.db.sch.source")
        target1 = self._make_mock_table("target1", "svc.db.sch.target1")
        target2 = self._make_mock_table("target2", "svc.db.sch.target2")

        def side_effect_fn(entity_list):
            if not entity_list:
                return None
            return entity_list[0]

        mock_get_entity.side_effect = side_effect_fn

        mock_metadata = MagicMock()

        def es_search(entity_type, fqn_search_string):
            if "source" in fqn_search_string:
                return [source]
            if "target1" in fqn_search_string:
                return [target1]
            if "target2" in fqn_search_string:
                return [target2]
            return []

        mock_metadata.es_search_from_fqn.side_effect = es_search

        graph = nx.DiGraph()
        graph.add_node("source", fqns=["svc.db.sch.source"])
        graph.add_node("t1", fqns=[])
        graph.add_node("t2", fqns=[])
        graph.add_node("target1", fqns=["svc.db.sch.target1"])
        graph.add_node("target2", fqns=["svc.db.sch.target2"])
        graph.add_edges_from([("source", "t1"), ("source", "t2"), ("t1", "target1"), ("t2", "target2")])

        results = list(get_lineage_by_graph(graph, mock_metadata))

        assert len(results) == 2
        fqn_pairs = set()
        for r in results:
            fqn_pairs.add((r.right.from_entity_fqn, r.right.to_entity_fqn))
        # Two distinct pairs
        assert len(fqn_pairs) == 2

    @patch("metadata.ingestion.lineage.sql_lineage.get_entity_from_es_result")
    def test_snowflake_scenario_source_t1_t2_target(self, mock_get_entity):
        """
        Reproduces the exact Snowflake scenario:
        source_tbl -> t1 -> target_tbl
        source_tbl -> t2 -> target_tbl
        Both t1 and t2 must appear in tempLineageTables.
        """
        source = self._make_mock_table("source_tbl", "snow.TEST_DB.SCH.SOURCE_TBL")
        target = self._make_mock_table("target_tbl", "snow.TEST_DB.SCH.TARGET_TBL")

        def side_effect_fn(entity_list):
            if not entity_list:
                return None
            return entity_list[0]

        mock_get_entity.side_effect = side_effect_fn

        mock_metadata = MagicMock()

        def es_search(entity_type, fqn_search_string):
            if "SOURCE_TBL" in fqn_search_string:
                return [source]
            if "TARGET_TBL" in fqn_search_string:
                return [target]
            return []

        mock_metadata.es_search_from_fqn.side_effect = es_search

        graph = nx.DiGraph()
        graph.add_node("source_tbl", fqns=["snow.TEST_DB.SCH.SOURCE_TBL"])
        graph.add_node("t1", fqns=[])
        graph.add_node("t2", fqns=[])
        graph.add_node("target_tbl", fqns=["snow.TEST_DB.SCH.TARGET_TBL"])
        graph.add_edges_from(
            [
                ("source_tbl", "t1"),
                ("source_tbl", "t2"),
                ("t1", "target_tbl"),
                ("t2", "target_tbl"),
            ]
        )

        results = list(get_lineage_by_graph(graph, mock_metadata))

        assert len(results) == 1
        hops = results[0].right.lineage_details.tempLineageTables
        # Both temp tables must be present
        to_entities = [h.toEntity for h in hops]
        from_entities = [h.fromEntity for h in hops]
        assert "t1" in to_entities
        assert "t2" in to_entities
        assert "t1" in from_entities
        assert "t2" in from_entities
