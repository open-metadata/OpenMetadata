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
Merging column lineage onto an existing edge keeps each column line's ``function``.

The merge used to key column lines on (fromColumns, toColumn) only, so a ``function`` was
dropped whenever the edge already existed and never reached the server on a re-run.
"""

import json
from unittest.mock import MagicMock

import pytest

from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.type.basic import FullyQualifiedEntityName, Uuid
from metadata.generated.schema.type.entityLineage import (
    ColumnLineage,
    DependencyType,
    EntitiesEdge,
    IndirectColumn,
    LineageDetails,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.ometa.mixins.lineage_mixin import OMetaLineageMixin

SRC = "svc.model.pub.col"
DST = "svc.model.emb.col"
OTHER_SRC = "svc.model.pub.other"
OTHER_DST = "svc.model.emb.other"


def line(from_column, to_column, function=None):
    return ColumnLineage(fromColumns=[from_column], toColumn=to_column, function=function)


def functions(merged):
    return {(*column["fromColumns"], column["toColumn"]): column.get("function") for column in merged}


@pytest.mark.parametrize(
    "stored, incoming, expected",
    [
        pytest.param(None, "f(x)", "f(x)", id="backfill-onto-function-less-line"),
        pytest.param("old(x)", "new(x)", "new(x)", id="incoming-function-wins"),
        pytest.param("old(x)", None, "old(x)", id="keep-stored-function-when-incoming-empty"),
        pytest.param(None, None, None, id="no-function-either-side"),
    ],
)
def test_merge_keeps_function(stored, incoming, expected):
    original = [line(SRC, DST, stored).model_dump()]

    merged = OMetaLineageMixin._merge_column_lineage(None, original, [line(SRC, DST, incoming)])

    assert functions(merged) == {(SRC, DST): expected}


def test_merge_unions_lines_and_keeps_each_function():
    original = [line(SRC, DST, "f(x)").model_dump()]

    merged = OMetaLineageMixin._merge_column_lineage(None, original, [line(OTHER_SRC, OTHER_DST, "g(y)")])

    assert functions(merged) == {(SRC, DST): "f(x)", (OTHER_SRC, OTHER_DST): "g(y)"}


def test_merge_returns_stored_lines_untouched_when_nothing_changes():
    original = [line(SRC, DST, "f(x)").model_dump()]

    merged = OMetaLineageMixin._merge_column_lineage(None, original, [line(SRC, DST)])

    assert merged is not None
    assert merged == original


AMOUNT = "svc.db.orders.amount"
TAX = "svc.db.orders.tax"
FLAG = "svc.db.orders.flag"
TOTAL = "svc.db.summary.total"


def test_merge_replaces_unlabelled_line_split_by_function():
    """An edge stored before a source labelled its inputs shows the labels after the next run."""
    original = [ColumnLineage(fromColumns=[AMOUNT, TAX, FLAG], toColumn=TOTAL).model_dump()]
    incoming = [
        ColumnLineage(fromColumns=[AMOUNT, TAX], toColumn=TOTAL, function="DIRECT/AGGREGATION"),
        ColumnLineage(fromColumns=[FLAG], toColumn=TOTAL, function="INDIRECT/FILTER"),
    ]

    merged = OMetaLineageMixin._merge_column_lineage(None, original, incoming)

    assert merged == [
        {"fromColumns": [AMOUNT, TAX], "toColumn": TOTAL, "function": "DIRECT/AGGREGATION"},
        {"fromColumns": [FLAG], "toColumn": TOTAL, "function": "INDIRECT/FILTER"},
    ]


@pytest.mark.parametrize(
    "incoming",
    [
        pytest.param(
            [ColumnLineage(fromColumns=[AMOUNT, TAX], toColumn=TOTAL, function="DIRECT/AGGREGATION")],
            id="a-stored-pair-not-covered",
        ),
        pytest.param(
            [
                ColumnLineage(fromColumns=[AMOUNT, TAX], toColumn=TOTAL, function="DIRECT/AGGREGATION"),
                ColumnLineage(fromColumns=[FLAG], toColumn=TOTAL),
            ],
            id="a-covering-line-has-no-function",
        ),
        pytest.param(
            [ColumnLineage(fromColumns=[AMOUNT, TAX, FLAG], toColumn=OTHER_DST, function="DIRECT")],
            id="covered-only-on-another-column",
        ),
    ],
)
def test_merge_keeps_unlabelled_line_unless_every_pair_is_labelled(incoming):
    stored = {"fromColumns": [AMOUNT, TAX, FLAG], "toColumn": TOTAL}
    original = [ColumnLineage(**stored).model_dump()]

    merged = OMetaLineageMixin._merge_column_lineage(None, original, incoming)

    assert merged[0] == stored


def test_merge_keeps_stored_labelled_line_covered_by_new_lines():
    original = [ColumnLineage(fromColumns=[AMOUNT, FLAG], toColumn=TOTAL, function="SUM").model_dump()]
    incoming = [
        ColumnLineage(fromColumns=[AMOUNT], toColumn=TOTAL, function="DIRECT/AGGREGATION"),
        ColumnLineage(fromColumns=[FLAG], toColumn=TOTAL, function="INDIRECT/FILTER"),
    ]

    merged = OMetaLineageMixin._merge_column_lineage(None, original, incoming)

    assert functions(merged)[(AMOUNT, FLAG, TOTAL)] == "SUM"


def test_merge_preserves_structured_transformation_fields():
    original = [
        ColumnLineage(
            fromColumns=[AMOUNT],
            toColumn=TOTAL,
            function="DIRECT/AGGREGATION",
            transformationType="DIRECT",
            transformationSubtype="AGGREGATION",
        ).model_dump()
    ]
    incoming = [ColumnLineage(fromColumns=[AMOUNT], toColumn=TOTAL)]

    merged = OMetaLineageMixin._merge_column_lineage(None, original, incoming)

    assert merged == original


def test_merge_dependency_type_prefers_direct_conservatively():
    indirect_col = ColumnLineage(
        fromColumns=[FLAG],
        toColumn=TOTAL,
        function="INDIRECT/FILTER",
        transformationType="INDIRECT",
        transformationSubtype="FILTER",
    )
    direct_col = ColumnLineage(fromColumns=[AMOUNT], toColumn=TOTAL)

    assert (
        OMetaLineageMixin._merge_dependency_type(DependencyType.DIRECT, DependencyType.INDIRECT)
        == DependencyType.DIRECT
    )
    assert (
        OMetaLineageMixin._merge_dependency_type(DependencyType.INDIRECT, DependencyType.DIRECT)
        == DependencyType.DIRECT
    )
    assert (
        OMetaLineageMixin._merge_dependency_type(DependencyType.INDIRECT, DependencyType.INDIRECT)
        == DependencyType.INDIRECT
    )
    # First explicit INDIRECT classification of a legacy untyped row (without direct columns)
    assert OMetaLineageMixin._merge_dependency_type(None, DependencyType.INDIRECT) == DependencyType.INDIRECT
    assert (
        OMetaLineageMixin._merge_dependency_type(None, DependencyType.INDIRECT, [indirect_col])
        == DependencyType.INDIRECT
    )
    assert (
        OMetaLineageMixin._merge_dependency_type(None, DependencyType.INDIRECT, [direct_col]) == DependencyType.DIRECT
    )
    assert OMetaLineageMixin._merge_dependency_type(DependencyType.INDIRECT, None, []) == DependencyType.INDIRECT
    assert (
        OMetaLineageMixin._merge_dependency_type(DependencyType.INDIRECT, None, [indirect_col])
        == DependencyType.INDIRECT
    )
    assert (
        OMetaLineageMixin._merge_dependency_type(DependencyType.INDIRECT, None, [direct_col]) == DependencyType.DIRECT
    )
    assert OMetaLineageMixin._merge_dependency_type(None, None) is None


@pytest.mark.parametrize("direct_first", [True, False], ids=["direct-then-indirect", "indirect-then-direct"])
def test_merge_column_lineage_preserves_direct_and_indirect_for_same_pair(direct_first):
    direct_entry = ColumnLineage(
        fromColumns=[AMOUNT],
        toColumn=TOTAL,
        function="DIRECT/AGGREGATION",
        transformationType="DIRECT",
        transformationSubtype="AGGREGATION",
    )
    indirect_entry = ColumnLineage(
        fromColumns=[AMOUNT],
        toColumn=TOTAL,
        function="INDIRECT/FILTER",
        transformationType="INDIRECT",
        transformationSubtype="FILTER",
    )

    ordered = [direct_entry, indirect_entry] if direct_first else [indirect_entry, direct_entry]

    # Single write carrying both direct and indirect entries for the same column pair
    merged_single = OMetaLineageMixin._merge_column_lineage(None, [], ordered)
    assert {entry["transformationType"] for entry in merged_single} == {"DIRECT", "INDIRECT"}
    assert (
        OMetaLineageMixin._merge_dependency_type(DependencyType.INDIRECT, DependencyType.INDIRECT, merged_single)
        == DependencyType.DIRECT
    )

    # Sequential writes: first producer writes one classification, second producer patches the other
    first_stored = [ordered[0].model_dump()]
    merged_seq = OMetaLineageMixin._merge_column_lineage(None, first_stored, [ordered[1]])
    assert {entry["transformationType"] for entry in merged_seq} == {"DIRECT", "INDIRECT"}
    assert (
        OMetaLineageMixin._merge_dependency_type(DependencyType.INDIRECT, DependencyType.INDIRECT, merged_seq)
        == DependencyType.DIRECT
    )


def test_merge_column_lineage_folds_legacy_function_only_line_into_typed_incoming():
    """Upgrading a legacy function-only column line folds it into the typed entry instead of duplicating."""
    legacy_stored = [ColumnLineage(fromColumns=[FLAG], toColumn=TOTAL, function="INDIRECT/FILTER").model_dump()]
    typed_incoming = [
        ColumnLineage(
            fromColumns=[FLAG],
            toColumn=TOTAL,
            function="INDIRECT/FILTER",
            transformationType="INDIRECT",
            transformationSubtype="FILTER",
        )
    ]

    merged = OMetaLineageMixin._merge_column_lineage(None, legacy_stored, typed_incoming)

    assert merged == [
        {
            "fromColumns": [FLAG],
            "toColumn": TOTAL,
            "function": "INDIRECT/FILTER",
            "transformationType": "INDIRECT",
            "transformationSubtype": "FILTER",
        }
    ]
    assert OMetaLineageMixin._merge_dependency_type(None, DependencyType.INDIRECT, merged) == DependencyType.INDIRECT


def test_add_lineage_patch_classifies_legacy_untyped_row_as_indirect():
    class StubLineageClient(OMetaLineageMixin):
        def __init__(self, client):
            self.client = client

        def get_suffix(self, _):
            return "/lineage"

    client = MagicMock()
    client.get.return_value = {"edge": {"columnsLineage": [], "dependencyType": None}}
    mixin = StubLineageClient(client)

    from_ref = EntityReference(
        id=Uuid("11111111-1111-1111-1111-111111111111"),
        type="table",
        fullyQualifiedName="svc.db.orders",
    )
    to_ref = EntityReference(
        id=Uuid("22222222-2222-2222-2222-222222222222"),
        type="table",
        fullyQualifiedName="svc.db.summary",
    )
    request = AddLineageRequest(
        edge=EntitiesEdge(
            fromEntity=from_ref,
            toEntity=to_ref,
            lineageDetails=LineageDetails(dependencyType=DependencyType.INDIRECT),
        )
    )

    mixin.add_lineage(request, check_patch=True, return_lineage=False)

    assert client.patch.call_count == 1
    patch_ops = json.loads(client.patch.call_args.kwargs["data"])
    assert {"op": "add", "path": "/dependencyType", "value": "INDIRECT"} in patch_ops or {
        "op": "replace",
        "path": "/dependencyType",
        "value": "INDIRECT",
    } in patch_ops

    # Same legacy refresh via add_lineage_by_name
    client.patch.reset_mock()
    mixin.add_lineage_by_name(
        from_entity_fqn="svc.db.orders",
        from_entity_type="table",
        to_entity_fqn="svc.db.summary",
        to_entity_type="table",
        lineage_details=LineageDetails(dependencyType=DependencyType.INDIRECT),
        check_patch=True,
        return_lineage=False,
    )
    assert client.patch.call_count == 1
    name_patch_ops = json.loads(client.patch.call_args.kwargs["data"])
    assert {"op": "add", "path": "/dependencyType", "value": "INDIRECT"} in name_patch_ops or {
        "op": "replace",
        "path": "/dependencyType",
        "value": "INDIRECT",
    } in name_patch_ops


def test_merge_indirect_columns_unions_without_duplicates():
    filter_col = IndirectColumn(
        fromColumn=FullyQualifiedEntityName(FLAG),
        transformationType="INDIRECT",
        transformationSubtype="FILTER",
    )
    join_col = IndirectColumn(
        fromColumn=FullyQualifiedEntityName(AMOUNT),
        transformationType="INDIRECT",
        transformationSubtype="JOIN",
    )

    merged = OMetaLineageMixin._merge_indirect_columns(
        [filter_col.model_dump()],
        [filter_col, join_col],
    )

    assert merged == [
        {"fromColumn": FLAG, "transformationType": "INDIRECT", "transformationSubtype": "FILTER"},
        {"fromColumn": AMOUNT, "transformationType": "INDIRECT", "transformationSubtype": "JOIN"},
    ]
    assert OMetaLineageMixin._merge_indirect_columns([filter_col.model_dump()], None) == [filter_col.model_dump()]
    assert OMetaLineageMixin._merge_indirect_columns([filter_col.model_dump()], []) == []
