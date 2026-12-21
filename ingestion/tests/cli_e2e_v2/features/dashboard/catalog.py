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
"""Complete dashboard-service inventory and exact chart/data-model membership.

`Expected*` values are authored by the connector suite, never read back from the connector or from
OM. `None` on an optional field leaves it unchecked; links (`charts`, `datamodels`) are always
compared exactly. The catalog is read from one OM service, which the test always owns, so the same
checker serves a source the test seeds and a pre-provisioned source it only reads: either way the
workflow's filters decide what reaches the service, and the checker rejects anything else.
"""

from __future__ import annotations

from collections import Counter
from dataclasses import dataclass, field
from typing import TYPE_CHECKING, Any

from metadata.generated.schema.entity.data.chart import Chart, ChartType
from metadata.generated.schema.entity.data.dashboard import Dashboard
from metadata.generated.schema.entity.data.dashboardDataModel import DashboardDataModel
from metadata.generated.schema.entity.services.dashboardService import DashboardService
from metadata.ingestion.ometa.utils import model_str
from metadata.utils.fqn import quote_name

from ...runtime.expect import Query
from .._om_compat import unwrap_root_list

if TYPE_CHECKING:
    from collections.abc import Callable, Iterable

    from metadata.ingestion.ometa.ometa_api import OpenMetadata

_PAGE_SIZE = 100


@dataclass(frozen=True)
class ExpectedChart:
    name: str
    display_name: str | None = None
    chart_type: ChartType | None = None
    description: str | None = None
    source_url: str | None = None


@dataclass(frozen=True)
class ExpectedDataModel:
    name: str
    display_name: str | None = None


@dataclass(frozen=True)
class ExpectedDashboard:
    """A dashboard and the exact set of chart and data-model names linked under it."""

    name: str
    charts: frozenset[str] = field(default_factory=frozenset)
    datamodels: frozenset[str] = field(default_factory=frozenset)
    display_name: str | None = None
    description: str | None = None
    project: str | None = None
    source_url: str | None = None
    tags: frozenset[str] | None = None
    """Exact tag FQNs on the dashboard; an empty set requires none, `None` leaves tags unchecked."""


@dataclass(frozen=True)
class ExpectedDashboardCatalog:
    """Everything one dashboard service holds after ingestion: nothing more, nothing less."""

    service_name: str
    dashboards: tuple[ExpectedDashboard, ...]
    charts: tuple[ExpectedChart, ...] = ()
    datamodels: tuple[ExpectedDataModel, ...] = ()

    def __post_init__(self) -> None:
        if not self.service_name:
            raise ValueError("service_name must not be empty")
        for kind, items in (("dashboard", self.dashboards), ("chart", self.charts), ("data model", self.datamodels)):
            if not isinstance(items, tuple):
                raise TypeError(f"expected {kind}s must be a tuple")
            names = Counter(item.name for item in items)
            if any(not name for name in names):
                raise ValueError(f"expected {kind} names must not be empty")
            duplicates = sorted(name for name, count in names.items() if count > 1)
            if duplicates:
                raise ValueError(f"duplicate expected {kind} names: {duplicates}")
        charts = {chart.name for chart in self.charts}
        datamodels = {model.name for model in self.datamodels}
        for dashboard in self.dashboards:
            if not isinstance(dashboard.charts, frozenset) or not isinstance(dashboard.datamodels, frozenset):
                raise TypeError(f"dashboard {dashboard.name}: links must be frozensets")
            if dashboard.tags is not None and not isinstance(dashboard.tags, frozenset):
                raise TypeError(f"dashboard {dashboard.name}: tags must be a frozenset or None")
            if dashboard.charts - charts:
                raise ValueError(
                    f"dashboard {dashboard.name} links undeclared charts {sorted(dashboard.charts - charts)}"
                )
            if dashboard.datamodels - datamodels:
                raise ValueError(
                    f"dashboard {dashboard.name} links undeclared data models {sorted(dashboard.datamodels - datamodels)}"
                )

    def dashboard_fqn(self, name: str) -> str:
        return f"{quote_name(self.service_name)}.{quote_name(name)}"

    def chart_fqn(self, name: str) -> str:
        return f"{quote_name(self.service_name)}.{quote_name(name)}"

    def datamodel_fqn(self, name: str) -> str:
        return f"{quote_name(self.service_name)}.model.{quote_name(name)}"


@dataclass(frozen=True)
class DashboardSnapshot:
    service: DashboardService | None
    dashboards: tuple[Dashboard, ...] = ()
    charts: tuple[Chart, ...] = ()
    datamodels: tuple[DashboardDataModel, ...] = ()

    def entities(self, entity: type) -> tuple:
        return {Dashboard: self.dashboards, Chart: self.charts, DashboardDataModel: self.datamodels}[entity]

    def find(self, entity: type, fqn: str):
        return next((item for item in self.entities(entity) if model_str(item.fullyQualifiedName) == fqn), None)

    def identities(self) -> dict[str, tuple[Any, Any]]:
        """`<type>:<FQN>` -> (id, version) of every entity: a re-run over unchanged content must keep
        both, so it neither recreated nor re-patched anything. The type is part of the key because a
        dashboard and a chart can share an FQN (Metabase names both by independent numeric ids)."""
        return {
            f"{type(item).__name__}:{model_str(item.fullyQualifiedName)}": (
                item.id,
                item.version.root if item.version else None,
            )
            for item in (*self.dashboards, *self.charts, *self.datamodels)
        }


def read_dashboard_catalog(om: OpenMetadata, service_name: str) -> DashboardSnapshot:
    """Every non-deleted dashboard, chart and data model of the service, over every page.

    The reads are separate paginated calls, so a snapshot taken while ingestion still writes may be
    inconsistent; polling retries until one snapshot satisfies the whole check.
    """
    service_fqn = quote_name(service_name)
    service = om.get_by_name(entity=DashboardService, fqn=service_fqn)
    if service is None:
        return DashboardSnapshot(None)
    params = {"service": service_fqn}
    return DashboardSnapshot(
        service,
        tuple(
            om.list_all_entities(
                entity=Dashboard, params=params, fields=["charts", "dataModels", "tags"], limit=_PAGE_SIZE
            )
        ),
        tuple(om.list_all_entities(entity=Chart, params=params, limit=_PAGE_SIZE)),
        tuple(om.list_all_entities(entity=DashboardDataModel, params=params, limit=_PAGE_SIZE)),
    )


def dashboard_catalog_query(om: OpenMetadata, service_name: str) -> Query[DashboardSnapshot]:
    return Query(f"dashboard catalog for {service_name}", lambda: read_dashboard_catalog(om, service_name))


def dashboard_catalog_matches(expected: ExpectedDashboardCatalog) -> Callable[[DashboardSnapshot], None]:
    """Complete inventories, declared fields and exact links, all in one snapshot."""
    if not isinstance(expected, ExpectedDashboardCatalog):
        raise TypeError("expected must be an ExpectedDashboardCatalog")

    def check(snapshot: DashboardSnapshot) -> None:
        if snapshot.service is None:
            raise AssertionError(f"dashboard service {expected.service_name} missing")
        diffs: list[str] = []
        charts = _inventory(
            "chart", {expected.chart_fqn(item.name): item for item in expected.charts}, snapshot.charts, diffs
        )
        datamodels = _inventory(
            "dataModel",
            {expected.datamodel_fqn(item.name): item for item in expected.datamodels},
            snapshot.datamodels,
            diffs,
        )
        dashboards = _inventory(
            "dashboard",
            {expected.dashboard_fqn(item.name): item for item in expected.dashboards},
            snapshot.dashboards,
            diffs,
        )
        for fqn, (declared, chart) in charts.items():
            _fields(
                f"chart[{fqn}]",
                diffs,
                displayName=(declared.display_name, chart.displayName),
                chartType=(declared.chart_type, chart.chartType),
                description=(declared.description, _text(chart.description)),
                sourceUrl=(declared.source_url, _text(chart.sourceUrl)),
            )
        for fqn, (declared, model) in datamodels.items():
            _fields(f"dataModel[{fqn}]", diffs, displayName=(declared.display_name, model.displayName))
        for fqn, (declared, dashboard) in dashboards.items():
            path = f"dashboard[{fqn}]"
            _fields(
                path,
                diffs,
                displayName=(declared.display_name, dashboard.displayName),
                description=(declared.description, _text(dashboard.description)),
                project=(declared.project, dashboard.project),
                sourceUrl=(declared.source_url, _text(dashboard.sourceUrl)),
                tags=(declared.tags, _tag_fqns(dashboard.tags)),
            )
            _links(
                f"{path}.charts",
                "chart",
                dashboard.charts,
                {expected.chart_fqn(name) for name in declared.charts},
                snapshot.charts,
                diffs,
            )
            _links(
                f"{path}.dataModels",
                "dashboardDataModel",
                dashboard.dataModels,
                {expected.datamodel_fqn(name) for name in declared.datamodels},
                snapshot.datamodels,
                diffs,
            )
        if diffs:
            raise AssertionError(f"{len(diffs)} dashboard catalog diff(s):\n" + "\n".join(sorted(diffs)))

    return check


def catalog_unchanged(
    expected: ExpectedDashboardCatalog, before: DashboardSnapshot
) -> Callable[[DashboardSnapshot], None]:
    """`dashboard_catalog_matches`, and every entity keeps the id and version it had in `before`: a
    re-run over unchanged content must neither recreate nor re-patch anything."""
    matches = dashboard_catalog_matches(expected)
    identities = before.identities()

    def check(snapshot: DashboardSnapshot) -> None:
        matches(snapshot)
        after = snapshot.identities()
        changed = sorted(key for key in identities.keys() | after.keys() if identities.get(key) != after.get(key))
        assert not changed, f"re-run recreated or re-versioned unchanged entities: {changed}"

    return check


def _text(value: Any) -> str | None:
    return None if value is None else model_str(value)


def _tag_fqns(labels: Any) -> frozenset[str]:
    return frozenset(model_str(label.tagFQN) for label in labels or ())


def _inventory(kind: str, declared: dict[str, Any], observed: Iterable[Any], diffs: list[str]) -> dict[str, tuple]:
    """Report missing, unexpected and duplicate FQNs; pair each declared entity with its single observation."""
    by_fqn: dict[str, list[Any]] = {}
    for entity in observed:
        fqn = _text(entity.fullyQualifiedName)
        if not fqn:
            diffs.append(f"{kind}[{entity.name.root if entity.name else '?'}]: missing fullyQualifiedName")
            continue
        by_fqn.setdefault(fqn, []).append(entity)
    paired = {}
    for fqn in sorted(declared.keys() | by_fqn.keys()):
        found = by_fqn.get(fqn, [])
        if len(found) > 1:
            diffs.append(f"{kind}[{fqn}]: duplicate ({len(found)} observed)")
        elif fqn not in declared:
            diffs.append(f"{kind}[{fqn}]: unexpected")
        elif not found:
            diffs.append(f"{kind}[{fqn}]: missing")
        else:
            paired[fqn] = (declared[fqn], found[0])
    return paired


def _fields(path: str, diffs: list[str], **pairs: tuple[Any, Any]) -> None:
    for name, (expected, actual) in pairs.items():
        if expected is not None and expected != actual:
            diffs.append(f"{path}.{name}: expected {expected!r}, actual {actual!r}")


def _links(
    path: str,
    entity_type: str,
    references: Any,
    expected: set[str],
    targets: Iterable[Any],
    diffs: list[str],
) -> None:
    """Exact linked FQNs; each reference names the observed target's type and UUID."""
    if references is None:
        if expected:
            diffs.append(f"{path}: missing (None), expected {sorted(expected)}")
        return
    by_fqn = {_text(target.fullyQualifiedName): target for target in targets}
    linked = Counter()
    for reference in unwrap_root_list(references):
        fqn = _text(reference.fullyQualifiedName)
        linked[fqn] += 1
        if reference.type != entity_type:
            diffs.append(f"{path}[{fqn}]: reference type {reference.type!r}, expected {entity_type!r}")
        target = by_fqn.get(fqn)
        if target is None:
            diffs.append(f"{path}[{fqn}]: references no observed {entity_type}")
        elif reference.id != target.id:
            diffs.append(f"{path}[{fqn}]: reference id {reference.id} differs from the {entity_type}'s {target.id}")
    duplicates = sorted(str(fqn) for fqn, count in linked.items() if count > 1)
    if duplicates:
        diffs.append(f"{path}: duplicate links {duplicates}")
    actual = set(linked)
    if actual != expected:
        diffs.append(
            f"{path}: missing {sorted(expected - actual)}, unexpected {sorted(str(f) for f in actual - expected)}"
        )
