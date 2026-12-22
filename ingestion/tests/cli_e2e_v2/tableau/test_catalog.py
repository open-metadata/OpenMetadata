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
"""The checked template workbook: dashboard, charts, data models, columns, SQL and tags.

Data models, fields and SQL come from Tableau's Metadata API, which does not index a freshly
published copy within a job, so these read the pre-provisioned template. Each run is scoped to the
template project and the template workbook, and `tableau_template` has already failed the session
if the template drifted from `baseline.py`.
"""

import re

import pytest

from metadata.generated.schema.metadataIngestion.dashboardServiceMetadataPipeline import (
    DashboardServiceMetadataPipeline,
)

from ..features.dashboard.catalog import dashboard_catalog_matches
from ..runtime import expect
from . import baseline
from .checks import datamodels_match, tags_are
from .expected import expected_datamodels, tableau_expected, tag_fqns

_NO_MODELS_NO_TAGS = DashboardServiceMetadataPipeline(includeTags=False, includeDataModels=False)


@pytest.mark.e2e_contract("dashboard.metadata")
def test_catalog(cli, template, tableau_template):
    cli.run(template.invocation(_NO_MODELS_NO_TAGS))
    expected = tableau_expected(template.service_name, [(tableau_template.workbook, None)])
    expect.poll(template.catalog_query()).satisfies(dashboard_catalog_matches(expected))


@pytest.mark.e2e_contract("tags.exclude-flag")
def test_tags_off_leaves_every_entity_untagged(cli, template, tableau_template):
    cli.run(template.invocation(_NO_MODELS_NO_TAGS))
    workbook = tableau_template.workbook
    untagged = {template.fqn(luid): frozenset() for luid in (workbook.luid, *(view.luid for view in workbook.views))}
    expect.poll(template.tagged_query()).satisfies(tags_are(untagged))


@pytest.mark.e2e_contract("tags.source")
def test_source_tags_on_dashboard_and_every_chart(cli, template, tableau_template):
    cli.run(template.invocation(DashboardServiceMetadataPipeline(includeDataModels=False)))
    workbook = tableau_template.workbook
    expected = {template.fqn(workbook.luid): tag_fqns(workbook.tags)}
    expected |= {template.fqn(view.luid): tag_fqns(view.tags) for view in workbook.views}
    assert all(tags == tag_fqns(baseline.TAGS) for tags in expected.values())
    expect.poll(template.tagged_query()).satisfies(tags_are(expected))


@pytest.mark.e2e_contract("datamodel.metadata")
def test_datamodels_and_their_dashboard_links(cli, template, tableau_template):
    cli.run(template.invocation())
    catalog = tableau_template.catalog
    expected = tableau_expected(template.service_name, [(tableau_template.workbook, None)], catalog)
    expect.poll(template.catalog_query()).satisfies(dashboard_catalog_matches(expected))
    expect.poll(template.tagged_query()).satisfies(datamodels_match(expected_datamodels(catalog)))


@pytest.mark.e2e_contract("datamodel.columns")
def test_datamodel_columns_and_types(cli, template, tableau_template):
    cli.run(template.invocation())
    expected = expected_datamodels(tableau_template.catalog, columns=True)
    expect.poll(template.tagged_query()).satisfies(datamodels_match(expected))


@pytest.mark.e2e_contract("datamodel.sql")
def test_datamodel_custom_sql(cli, template, tableau_template):
    cli.run(template.invocation())
    expected = expected_datamodels(tableau_template.catalog, sql=True)
    expect.poll(template.tagged_query()).satisfies(datamodels_match(expected))


@pytest.mark.e2e_contract("filter.datamodel.exclude")
def test_excluded_datamodels_are_not_ingested_or_linked(cli, template, tableau_template):
    """The embedded and published datasources share one name, so one exclude drops both; with data
    models on, `test_datamodels_and_their_dashboard_links` is the control that they would be there."""
    excluded = {"excludes": [f"^{re.escape(baseline.DATASOURCE_NAME)}$"]}
    cli.run(template.invocation(DashboardServiceMetadataPipeline(dataModelFilterPattern=excluded)))
    expected = tableau_expected(template.service_name, [(tableau_template.workbook, None)])
    expect.poll(template.catalog_query()).satisfies(dashboard_catalog_matches(expected))
