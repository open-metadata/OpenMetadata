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
"""Real Hive source → CLI → persisted OpenMetadata metadata and lineage scenarios."""

import pytest
from sqlalchemy import text

from metadata.generated.schema.entity.data.table import Table
from metadata.ingestion.ometa.utils import model_str

from ..features.database.catalog.differ import catalog_matches
from ..features.database.entities import (
    column_has_no_tag,
    column_has_tag,
    entity_exists,
    has_description,
    table_has_schema_definition,
    table_is_deleted,
)
from ..features.database.lineage import lineage_has_columns, lineage_has_edge, lineage_query
from ..features.database.pipelines import AutoClassificationPipeline, LineagePipeline, MetadataPipeline
from ..runtime import expect
from .baseline import NATIVE_COLUMN_NAMES, NATIVE_TABLE, NATIVE_TABLE_UPDATED_DESCRIPTION, NATIVE_VIEW
from .expected import hive_expected
from .source import fresh_hive_source


def _expected(hive, **overrides):
    return hive_expected(hive.service_name, schema=hive.source.schema, **overrides)


@pytest.mark.e2e_contract("catalog.metadata")
def test_catalog(cli, hive):
    """v1 counted three tables; here the whole owned catalog is exact."""
    cli.run(hive.invocation(MetadataPipeline(includeDDL=True)))
    expect.poll(hive.catalog_query()).satisfies(catalog_matches(_expected(hive)))


@pytest.mark.e2e_contract("lineage.view")
def test_view_lineage_covers_all_native_columns(cli, hive):
    """v1 counted 3 column edges from the view; here every projected column is named."""
    cli.run(hive.invocation(MetadataPipeline(includeDDL=True)))
    source = hive.table_fqn(NATIVE_TABLE)
    view = hive.table_fqn(NATIVE_VIEW)
    expect.poll(hive.table_query(NATIVE_TABLE)).satisfies(entity_exists)
    # Prove the stored definition landed first, so a missing-DDL regression stays
    # distinguishable from a parser regression.
    expect.poll(hive.table_query(NATIVE_VIEW)).satisfies(table_has_schema_definition("SELECT"))
    cli.run(hive.invocation(LineagePipeline(processQueryLineage=False, processStoredProcedureLineage=False)))

    def check(graph):
        lineage_has_edge(source, view)(graph)
        lineage_has_columns(
            tuple(hive.column_fqn(NATIVE_TABLE, name) for name in NATIVE_COLUMN_NAMES),
            tuple(hive.column_fqn(NATIVE_VIEW, name) for name in NATIVE_COLUMN_NAMES),
        )(graph)

    expect.poll(lineage_query(hive.om, view)).satisfies(check)


@pytest.mark.e2e_contract("classification.tags")
def test_auto_classification_tags_pii_columns(cli, hive):
    cli.run(hive.invocation(MetadataPipeline()))
    expect.poll(hive.table_query("customers")).satisfies(entity_exists)
    cli.run(
        hive.invocation(AutoClassificationPipeline(storeSampleData=True, enableAutoClassification=True, confidence=60))
    )

    def check(table):
        column_has_tag("email", "PII.Sensitive")(table)
        column_has_tag("date_of_birth", "PII.NonSensitive")(table)
        # The negative half matters: without it, a classifier that tags everything passes.
        for name in ("id", "status"):
            for tag in ("PII.Sensitive", "PII.NonSensitive"):
                column_has_no_tag(name, tag)(table)

    expect.poll(hive.table_query("customers")).satisfies(check)


@pytest.mark.e2e_contract("deletion.tables")
def test_removed_table_and_view_are_marked_deleted(cli, hive):
    invocation = hive.invocation(MetadataPipeline(markDeletedTables=True))
    cli.run(invocation)
    removed = hive.table_query(NATIVE_TABLE)
    removed_view = hive.table_query(NATIVE_VIEW)
    retained = hive.table_query("customers")
    before = expect.poll(removed).satisfies(table_is_deleted(deleted=False))
    before_view = expect.poll(removed_view).satisfies(table_is_deleted(deleted=False))
    sibling = expect.poll(retained).satisfies(table_is_deleted(deleted=False))
    hive.source.drop_table(NATIVE_TABLE)
    cli.run(invocation)
    after = expect.poll(removed).satisfies(table_is_deleted(deleted=True))
    after_view = expect.poll(removed_view).satisfies(table_is_deleted(deleted=True))
    survivor = expect.poll(retained).satisfies(table_is_deleted(deleted=False))
    assert after.id == before.id
    assert after_view.id == before_view.id
    assert survivor.id == sibling.id


@pytest.mark.e2e_contract("ingest.repeat")
def test_repeat_ingest_preserves_ids_and_updates_description(cli, hive):
    cli.run(hive.invocation(MetadataPipeline(includeDDL=True)))
    before = expect.poll(hive.catalog_query()).satisfies(catalog_matches(_expected(hive)))
    original_ids = {model_str(table.fullyQualifiedName): table.id for table in before.tables}
    hive.source.execute(
        f"ALTER TABLE {hive.source.schema}.{NATIVE_TABLE} "
        f"SET TBLPROPERTIES ('comment' = '{NATIVE_TABLE_UPDATED_DESCRIPTION}')"
    )
    cli.run(hive.invocation(MetadataPipeline(includeDDL=True, overrideMetadata=True)))
    updated_expected = _expected(hive, native_table_description=NATIVE_TABLE_UPDATED_DESCRIPTION)

    def updated(snapshot):
        catalog_matches(updated_expected)(snapshot)
        assert {model_str(table.fullyQualifiedName): table.id for table in snapshot.tables} == original_ids
        has_description(NATIVE_TABLE_UPDATED_DESCRIPTION)(snapshot.find(Table, hive.table_fqn(NATIVE_TABLE)))

    expect.poll(hive.catalog_query()).satisfies(updated)


_ALL_TABLES = {"customers", "transactions", NATIVE_TABLE, NATIVE_VIEW}


@pytest.mark.parametrize(
    "filters, expected_tables",
    [
        pytest.param(
            # v1 included its `persons` table.
            {"tableFilterPattern": {"includes": [f"^{NATIVE_TABLE}$"]}},
            {NATIVE_TABLE},
            id="include-one",
            marks=pytest.mark.e2e_contract("filter.table.include-one"),
        ),
        pytest.param(
            {"tableFilterPattern": {"excludes": ["^transactions$"]}},
            _ALL_TABLES - {"transactions"},
            id="exclude-one",
            marks=pytest.mark.e2e_contract("filter.table.exclude-one"),
        ),
        pytest.param(
            {"tableFilterPattern": {"includes": [f"^{NATIVE_TABLE}$", "^customers$"], "excludes": ["^customers$"]}},
            {NATIVE_TABLE},
            id="mix",
            marks=pytest.mark.e2e_contract("filter.table.mix"),
        ),
        pytest.param(
            {"tableFilterPattern": {"includes": [".*persons.*"], "excludes": [f"^{NATIVE_VIEW}$"]}},
            {NATIVE_TABLE},
            id="regex-exclude-wins",
            marks=pytest.mark.e2e_contract("filter.table.regex-exclude-wins"),
        ),
        pytest.param(
            {
                "tableFilterPattern": {
                    "includes": [".*"],
                    "excludes": [f"^{name}$" for name in _ALL_TABLES - {"customers"}],
                }
            },
            {"customers"},
            id="exclude-wins",
            marks=pytest.mark.e2e_contract("filter.table.exclude-wins"),
        ),
    ],
)
def test_table_filter(filters, expected_tables, cli, hive):
    cli.run(hive.invocation(MetadataPipeline(includeDDL=True), filters=filters))
    expect.poll(hive.catalog_query()).satisfies(catalog_matches(_expected(hive, tables=expected_tables)))


@pytest.mark.parametrize(
    "filter_kind",
    [
        pytest.param("include-one", marks=pytest.mark.e2e_contract("filter.schema.include-one")),
        pytest.param("exclude-wins", marks=pytest.mark.e2e_contract("filter.schema.exclude-wins")),
    ],
)
def test_schema_filter(filter_kind, cli, hive, hive_engine):
    """Only the owned database is ingested, whether selected by include or by exclude priority."""
    with fresh_hive_source(hive_engine) as excluded:
        # Prove both databases are populated before trusting the exclusion.
        for source in (hive.source, excluded):
            with hive_engine.connect() as connection:
                assert connection.execute(text(f"SELECT COUNT(*) FROM {source.schema}.customers")).scalar() == 5
        pattern = {"includes": [hive.source.schema]}
        if filter_kind == "exclude-wins":
            pattern = {"includes": [hive.source.schema, excluded.schema], "excludes": [excluded.schema]}
        cli.run(
            hive.invocation(
                MetadataPipeline(includeDDL=True),
                sources=(hive.source, excluded),
                filters={"schemaFilterPattern": pattern},
            )
        )
        expect.poll(hive.catalog_query()).satisfies(catalog_matches(_expected(hive)))
