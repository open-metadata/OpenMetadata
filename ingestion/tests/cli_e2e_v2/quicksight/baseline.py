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
"""The QuickSight content one test owns, declared once and rendered into AWS requests.

Every test gets the same shape: two Glue tables, one Athena data source, one dataset per table and
two dashboards. A sheet is what the connector ingests as a chart, so sheets carry the chart filter
cases. Sheet IDs are unique across the service because a chart's OM name is its sheet ID.
"""

from __future__ import annotations

from dataclasses import dataclass

from metadata.generated.schema.entity.data.table import DataType


@dataclass(frozen=True)
class Column:
    name: str
    glue_type: str
    quicksight_type: str
    om_type: DataType


@dataclass(frozen=True)
class TableSeed:
    name: str
    columns: tuple[Column, ...]


@dataclass(frozen=True)
class DataSetSeed:
    key: str
    title: str
    table: str


@dataclass(frozen=True)
class SheetSeed:
    key: str
    title: str
    column: str


@dataclass(frozen=True)
class DashboardSeed:
    key: str
    title: str
    description: str
    dataset: str
    sheets: tuple[SheetSeed, ...]


TABLES = {
    "orders": TableSeed(
        "orders",
        (
            Column("id", "bigint", "INTEGER", DataType.INT),
            Column("region", "string", "STRING", DataType.STRING),
            Column("amount", "double", "DECIMAL", DataType.DECIMAL),
            Column("placed_at", "timestamp", "DATETIME", DataType.DATETIME),
        ),
    ),
    "customers": TableSeed(
        "customers",
        (
            Column("id", "bigint", "INTEGER", DataType.INT),
            Column("name", "string", "STRING", DataType.STRING),
            Column("segment", "string", "STRING", DataType.STRING),
        ),
    ),
}

DATASETS = {
    "orders": DataSetSeed("orders", "Orders", "orders"),
    "customers": DataSetSeed("customers", "Customers", "customers"),
}

DASHBOARDS = {
    "sales": DashboardSeed(
        "sales",
        "Sales Overview",
        "Revenue and regions",
        "orders",
        (SheetSeed("revenue", "Revenue", "region"), SheetSeed("regions", "Regions", "region")),
    ),
    "people": DashboardSeed(
        "people",
        "Customer Health",
        "Customers by segment",
        "customers",
        (SheetSeed("segments", "Segments", "segment"),),
    ),
}

# Created mid-test by the repeat-ingestion case, never by setup.
EXTRA_DASHBOARD = DashboardSeed(
    "extra",
    "Sales Follow-up",
    "Added after the first ingestion",
    "orders",
    (SheetSeed("followup", "Follow-up", "region"),),
)

FULL_LAYOUT: dict[str, tuple[str, ...]] = {
    key: tuple(sheet.key for sheet in seed.sheets) for key, seed in DASHBOARDS.items()
}


def dashboard_definition(seed: DashboardSeed, *, sheet_id, dataset_arn: str) -> dict:
    """A one-visual-per-sheet dashboard `Definition` over one dataset; every visual groups by a STRING column."""
    identifier = "data"
    return {
        "DataSetIdentifierDeclarations": [{"Identifier": identifier, "DataSetArn": dataset_arn}],
        "Sheets": [
            {
                "SheetId": sheet_id(sheet),
                "Name": sheet.title,
                "Visuals": [
                    {
                        "TableVisual": {
                            "VisualId": f"{sheet.key}-table",
                            "ChartConfiguration": {
                                "FieldWells": {
                                    "TableAggregatedFieldWells": {
                                        "GroupBy": [
                                            {
                                                "CategoricalDimensionField": {
                                                    "FieldId": f"{sheet.key}-{sheet.column}",
                                                    "Column": {
                                                        "DataSetIdentifier": identifier,
                                                        "ColumnName": sheet.column,
                                                    },
                                                }
                                            }
                                        ]
                                    }
                                }
                            },
                        }
                    }
                ],
            }
            for sheet in seed.sheets
        ],
    }
