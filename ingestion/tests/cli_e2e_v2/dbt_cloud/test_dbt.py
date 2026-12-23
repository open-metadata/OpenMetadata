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
"""Owned schema -> owned dbt Cloud job -> metadata CLI -> dbt CLI reading dbt Cloud -> persisted state.

The expectations are the dbt_redshift suite's: the dbt Cloud jobs build the same project,
so what OpenMetadata stores must be the same.
"""

import pytest

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.ingestion.ometa.utils import model_str

from ..dbt_redshift.baseline import RAW_ORDERS, RAW_ORDERS_COMMENT
from ..dbt_redshift.expected import (
    COLUMN_DESCRIPTIONS,
    DESCRIPTIONS,
    KEY_TAG,
    MART_TAG,
    ORDERS_COMMENTS,
    column_tags,
    data_model,
    expected_test_cases,
    owner,
    table_description,
    table_tags,
    upstream,
)
from ..features.database.lineage import lineage_has_columns, lineage_query
from ..features.dbt.checks import (
    data_model_matches,
    dbt_test_cases_match,
    dbt_test_cases_query,
    descriptions_are,
    owners_are,
    tags_are,
    upstream_tables_are,
)
from ..runtime import expect
from ..runtime.expect import Query


def _ingest(cli, dbt_cloud, job_ids, **dbt_options):
    """Ingest the owned schema, wait until search can resolve it, then read the jobs' latest runs."""
    cli.run(dbt_cloud.metadata_invocation())
    dbt_cloud.wait_until_indexed()
    # A model or upstream that does not resolve is only a warning, which cli.run already fails.
    cli.run(dbt_cloud.dbt_invocation(job_ids, **dbt_options))


def _data_models_match(dbt_cloud):
    for name in dbt_cloud.relation_names:
        expect.poll(dbt_cloud.redshift.table_query(name)).satisfies(data_model_matches(data_model(dbt_cloud, name)))


def _test_cases_match(dbt_cloud):
    for name in dbt_cloud.relation_names:
        fqn = dbt_cloud.redshift.table_fqn(name)
        expect.poll(dbt_test_cases_query(dbt_cloud.redshift.om, fqn)).satisfies(
            dbt_test_cases_match(expected_test_cases(dbt_cloud, name))
        )


@pytest.mark.e2e_contract("dbt.data-model")
def test_data_models(cli, dbt_cloud):
    """Every model and source carries its exact dbt data model: SQL, upstream, columns, owners and tags."""
    _ingest(cli, dbt_cloud, (dbt_cloud.build(),))
    _data_models_match(dbt_cloud)


@pytest.mark.e2e_contract("dbt.descriptions")
def test_descriptions_fill_only_empty_ones(cli, dbt_cloud):
    """dbt describes what Redshift left undescribed, and keeps a source comment while dbtUpdateDescriptions is off."""
    _ingest(cli, dbt_cloud, (dbt_cloud.build(),))
    for name in dbt_cloud.relation_names:
        expect.poll(dbt_cloud.redshift.table_query(name)).satisfies(
            descriptions_are(table_description(name), COLUMN_DESCRIPTIONS[name])
        )


@pytest.mark.e2e_contract("dbt.descriptions.override")
def test_update_descriptions_overrides_model_comments(cli, dbt_cloud):
    """dbtUpdateDescriptions replaces a model's comments with dbt's, but never with an undeclared one, nor a source's."""
    job_id = dbt_cloud.build()
    # After the run: dbt recreates the tables, which drops any comment set before it.
    source = dbt_cloud.redshift.source
    orders = f'{source.qualified}."orders"'
    source.run(f"COMMENT ON TABLE {orders} IS '{ORDERS_COMMENTS['table']}'")
    for column in ("status", "customer_id"):
        source.run(f"COMMENT ON COLUMN {orders}.\"{column}\" IS '{ORDERS_COMMENTS[column]}'")
    _ingest(cli, dbt_cloud, (job_id,), dbtUpdateDescriptions=True)
    # orders.customer_id has no dbt description, so its Redshift comment must survive.
    expect.poll(dbt_cloud.redshift.table_query("orders")).satisfies(
        descriptions_are(
            DESCRIPTIONS["orders"], {**COLUMN_DESCRIPTIONS["orders"], "customer_id": ORDERS_COMMENTS["customer_id"]}
        )
    )
    expect.poll(dbt_cloud.redshift.table_query(RAW_ORDERS)).satisfies(
        descriptions_are(RAW_ORDERS_COMMENT, COLUMN_DESCRIPTIONS[RAW_ORDERS])
    )


@pytest.mark.e2e_contract("dbt.tags")
def test_tags(cli, dbt_cloud):
    """Model and column tags land in the configured classification, on exactly the tables that declare them."""
    _ingest(cli, dbt_cloud, (dbt_cloud.build(),))
    for name in dbt_cloud.relation_names:
        expect.poll(dbt_cloud.redshift.table_query(name)).satisfies(
            tags_are(table_tags(dbt_cloud, name), column_tags(dbt_cloud, name))
        )
    om = dbt_cloud.redshift.om
    classification = dbt_cloud.classification

    def tags_in_classification():
        tags = om.list_all_entities(entity=Tag, params={"parent": classification})
        return {model_str(tag.fullyQualifiedName) for tag in tags}

    def exact(actual):
        wanted = {f"{classification}.{MART_TAG}", f"{classification}.{KEY_TAG}"}
        assert actual == wanted, f"classification tags {actual} != {wanted}"

    expect.poll(Query(f"tags of {classification}", tags_in_classification)).satisfies(exact)


@pytest.mark.e2e_contract("dbt.owners")
def test_owners(cli, dbt_cloud):
    """A mart's meta.openmetadata.owner wins over the project-level one every other table carries."""
    _ingest(cli, dbt_cloud, (dbt_cloud.build(),))
    for name in dbt_cloud.relation_names:
        expect.poll(dbt_cloud.redshift.table_query(name)).satisfies(owners_are(frozenset({owner(dbt_cloud, name)})))


@pytest.mark.e2e_contract("dbt.tests")
def test_test_cases_and_results(cli, dbt_cloud):
    """Each dbt test is a test case on its column with the run's result; the failing one is Failed.

    The run's last step is docs generation, whose run_results list every test as compiled
    only; the results must come from the `dbt test` step's file.
    """
    _ingest(cli, dbt_cloud, (dbt_cloud.build(),))
    _test_cases_match(dbt_cloud)


@pytest.mark.e2e_contract("dbt.lineage")
def test_lineage(cli, dbt_cloud):
    """Every model's upstream comes from dbt, with column lineage parsed from its compiled SQL."""
    _ingest(cli, dbt_cloud, (dbt_cloud.build(),))
    redshift = dbt_cloud.redshift
    for name in dbt_cloud.relation_names:
        fqn = redshift.table_fqn(name)
        expect.poll(lineage_query(redshift.om, fqn)).satisfies(upstream_tables_are(fqn, upstream(dbt_cloud, name)))

    def columns(target, edges):
        """Every column edge into `target`, as (source table, source column, target column)."""
        return lineage_has_columns(
            tuple(redshift.column_fqn(source, a) for source, a, _ in edges),
            tuple(redshift.column_fqn(target, b) for _, _, b in edges),
        )

    renamed = (
        ("raw_customers", "id", "customer_id"),
        ("raw_customers", "first_name", "first_name"),
        ("raw_customers", "last_name", "last_name"),
    )
    expect.poll(lineage_query(redshift.om, redshift.table_fqn("stg_customers"))).satisfies(
        columns("stg_customers", renamed)
    )
    # The mart takes its names through `select *` over stg_customers and its aggregates from stg_orders.
    mart = (
        ("stg_customers", "customer_id", "customer_id"),
        ("stg_customers", "first_name", "first_name"),
        ("stg_customers", "last_name", "last_name"),
        ("stg_orders", "order_id", "number_of_orders"),
        ("stg_orders", "amount", "lifetime_value"),
    )
    expect.poll(lineage_query(redshift.om, redshift.table_fqn("customers"))).satisfies(columns("customers", mart))


@pytest.mark.e2e_contract("dbt.cloud.multi-job")
def test_jobs_of_one_environment_merge(cli, dbt_cloud):
    """Two jobs of one environment read as one project: models and catalog from one, tests from the other.

    The test job runs last, so its manifest is the newest; it compiles no model and has no
    catalog. Every model's SQL and columns must still come through from the build job, and
    every test result from the test job.
    """
    build_job = dbt_cloud.build(("dbt run",), generate_docs=True)
    test_job = dbt_cloud.build(("dbt test",), generate_docs=False)
    _ingest(cli, dbt_cloud, (build_job, test_job))
    _data_models_match(dbt_cloud)
    _test_cases_match(dbt_cloud)
