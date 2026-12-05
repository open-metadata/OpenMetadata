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
"""Redash dashboards take their text box as description; charts are visualization widgets only."""

from unittest.mock import MagicMock

import pytest

from metadata.generated.schema.entity.data.chart import ChartType
from metadata.ingestion.source.dashboard.redash.metadata import RedashSource

CONFIG = {
    "type": "redash",
    "serviceName": "redash_service",
    "serviceConnection": {
        "config": {"type": "Redash", "hostPort": "http://localhost:5000", "apiKey": "testing", "username": "testing"}
    },
    "sourceConfig": {"config": {"type": "DashboardMetadata", "includeTags": False}},
}


@pytest.fixture
def source(monkeypatch):
    monkeypatch.setattr("metadata.ingestion.source.dashboard.dashboard_service.create_connection", lambda _: None)
    monkeypatch.setattr("metadata.ingestion.source.dashboard.dashboard_service.get_connection", lambda _: MagicMock())
    monkeypatch.setattr("metadata.ingestion.source.dashboard.dashboard_service.run_test_connection", lambda **_: None)
    redash = RedashSource.create(CONFIG, MagicMock())
    redash.context.get().upsert("dashboard_service", "redash_service")
    redash.context.get().upsert("charts", [])
    return redash


def _text(widget_id: int, text: str) -> dict:
    return {"id": widget_id, "text": text, "visualization": None}


def _visualization(widget_id: int, kind: str, *, series: str | None = None, description: str = "") -> dict:
    return {
        "id": widget_id,
        "text": "",
        "visualization": {
            "type": kind,
            "name": f"viz {widget_id}",
            "description": description,
            "options": {} if series is None else {"globalSeriesType": series},
            "query": {"name": f"Query {widget_id}", "query": "SELECT 1"},
        },
    }


@pytest.mark.parametrize(
    "widgets, description",
    [
        pytest.param([_text(1, "Notes"), _visualization(2, "TABLE")], "Notes", id="text-box-before-a-chart"),
        pytest.param([_visualization(2, "TABLE"), _text(1, "Notes")], "Notes", id="text-box-last"),
        pytest.param(
            [_text(1, "First"), _visualization(2, "TABLE"), _text(3, "Last")], "Last", id="last-of-two-text-boxes"
        ),
        pytest.param([_visualization(2, "TABLE")], None, id="no-text-box"),
        pytest.param([_text(1, "")], None, id="empty-text-box"),
    ],
)
def test_dashboard_description_is_its_text_box(source, widgets, description):
    result = next(source.yield_dashboard({"id": 7, "name": "Sales", "widgets": widgets}))
    assert result.left is None
    assert (result.right.description.root if result.right.description else None) == description


def test_text_boxes_are_not_charts(source):
    widgets = [_text(1, "Notes"), _visualization(2, "TABLE", description="Rows"), _visualization(3, "COUNTER")]
    results = list(source.yield_dashboard_chart({"id": 7, "widgets": widgets}))
    assert [result.left for result in results] == [None, None]
    charts = [result.right for result in results]
    assert [chart.name.root for chart in charts] == ["2", "3"]
    assert [chart.displayName for chart in charts] == ["Query 2", "Query 3"]
    assert [chart.description.root if chart.description else None for chart in charts] == ["Rows", None]


@pytest.mark.parametrize(
    "widget, chart_type",
    [
        pytest.param(_visualization(1, "CHART", series="column"), ChartType.Bar, id="column"),
        pytest.param(_visualization(1, "CHART", series="line"), ChartType.Line, id="line"),
        pytest.param(_visualization(1, "CHART", series="pie"), ChartType.Pie, id="pie"),
        pytest.param(_visualization(1, "CHART", series="area"), ChartType.Area, id="area"),
        pytest.param(_visualization(1, "CHART"), ChartType.Other, id="chart-without-series"),
        pytest.param(_visualization(1, "TABLE"), ChartType.Table, id="table"),
        pytest.param(_visualization(1, "COUNTER"), ChartType.Other, id="unmapped"),
    ],
)
def test_chart_type_follows_the_series_of_a_chart_visualization(source, widget, chart_type):
    (result,) = source.yield_dashboard_chart({"id": 7, "widgets": [widget]})
    assert result.left is None
    assert result.right.chartType == chart_type
