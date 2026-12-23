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
"""Tableau-specific persisted checks: tags on every entity, and data-model types, columns and SQL.

The shared dashboard checker compares inventory and links. These read the same service with the
`tags` field loaded, which the shared reads leave out, and compare each entity exactly.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING

from metadata.generated.schema.entity.data.chart import Chart
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel, DataModelType
from metadata.ingestion.ometa.utils import model_str
from metadata.utils.fqn import quote_name

from ..runtime.expect import Query
from .baseline import normalized_sql

if TYPE_CHECKING:
    from collections.abc import Callable, Mapping

    from metadata.generated.schema.entity.data.table import DataType
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

_PAGE_SIZE = 100


@dataclass(frozen=True)
class TaggedSnapshot:
    dashboards: tuple[Dashboard, ...]
    charts: tuple[Chart, ...]
    datamodels: tuple[DashboardDataModel, ...]


def tagged_catalog_query(om: OpenMetadata, service_name: str) -> Query[TaggedSnapshot]:
    params = {"service": quote_name(service_name)}

    def read() -> TaggedSnapshot:
        return TaggedSnapshot(
            tuple(om.list_all_entities(entity=Dashboard, params=params, fields=["tags"], limit=_PAGE_SIZE)),
            tuple(om.list_all_entities(entity=Chart, params=params, fields=["tags"], limit=_PAGE_SIZE)),
            tuple(om.list_all_entities(entity=DashboardDataModel, params=params, fields=["tags"], limit=_PAGE_SIZE)),
        )

    return Query(f"tagged dashboard catalog for {service_name}", read)


def tags_are(expected: Mapping[str, frozenset[str]]) -> Callable[[TaggedSnapshot], None]:
    """Every dashboard, chart and data model carries exactly the tag FQNs declared for its FQN.

    An entity missing from `expected` is a failure, so a test must declare untagged entities too.
    """

    def check(snapshot: TaggedSnapshot) -> None:
        observed = {
            model_str(entity.fullyQualifiedName): frozenset(model_str(label.tagFQN) for label in entity.tags or [])
            for entity in (*snapshot.dashboards, *snapshot.charts, *snapshot.datamodels)
        }
        diffs = [
            f"{fqn}: expected {sorted(expected.get(fqn, ()))}, actual {sorted(observed.get(fqn, ()))}"
            for fqn in sorted(observed.keys() | expected.keys())
            if observed.get(fqn) != expected.get(fqn)
        ]
        assert not diffs, f"{len(diffs)} tag diff(s):\n" + "\n".join(diffs)

    return check


@dataclass(frozen=True)
class ExpectedColumn:
    data_type: DataType
    data_type_display: str
    children: int = 0


@dataclass(frozen=True)
class ExpectedTableauDataModel:
    data_model_type: DataModelType
    project: str
    columns: Mapping[str, ExpectedColumn] | None = None
    """Keyed by display name: OM names a column by its Tableau field ID. `None` leaves columns unchecked."""
    sql: str | None = None
    check_sql: bool = False
    """`sql=None` with `check_sql=True` requires the model to carry no SQL."""


def datamodels_match(expected: Mapping[str, ExpectedTableauDataModel]) -> Callable[[TaggedSnapshot], None]:
    """Exact data-model set by name, with type, project, columns (display name, type) and SQL."""

    def check(snapshot: TaggedSnapshot) -> None:
        observed = {model_str(model.name): model for model in snapshot.datamodels}
        diffs = []
        if set(observed) != set(expected):
            diffs.append(
                f"data models: missing {sorted(set(expected) - set(observed))}, unexpected {sorted(set(observed) - set(expected))}"
            )
        for name in sorted(set(observed) & set(expected)):
            model, declared = observed[name], expected[name]
            if model.dataModelType != declared.data_model_type:
                diffs.append(f"{name}.dataModelType: {model.dataModelType} != {declared.data_model_type}")
            if model.project != declared.project:
                diffs.append(f"{name}.project: {model.project!r} != {declared.project!r}")
            if declared.columns is not None:
                diffs += _column_diffs(name, model, declared.columns)
            if declared.check_sql or declared.sql is not None:
                actual_sql = None if model.sql is None else normalized_sql(model_str(model.sql))
                expected_sql = None if declared.sql is None else normalized_sql(declared.sql)
                if actual_sql != expected_sql:
                    diffs.append(f"{name}.sql: expected {expected_sql!r}, actual {actual_sql!r}")
        assert not diffs, f"{len(diffs)} data model diff(s):\n" + "\n".join(diffs)

    return check


def _column_diffs(name: str, model: DashboardDataModel, declared: Mapping[str, ExpectedColumn]) -> list[str]:
    columns = {
        column.displayName: ExpectedColumn(column.dataType, column.dataTypeDisplay, len(column.children or []))
        for column in model.columns or []
    }
    diffs = [] if len(columns) == len(model.columns or []) else [f"{name}.columns: duplicate display names"]
    diffs.extend(
        f"{name}.columns[{column}]: expected {declared.get(column)}, actual {columns.get(column)}"
        for column in sorted(columns.keys() | declared.keys(), key=str)
        if columns.get(column) != declared.get(column)
    )
    return diffs
