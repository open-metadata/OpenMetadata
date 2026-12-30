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

"""Optional importer for a customer-provided SAP Gateway activity service."""

import argparse
import re
from collections.abc import Iterator
from dataclasses import dataclass, field
from datetime import date
from pathlib import Path
from urllib.parse import parse_qsl, urljoin, urlsplit

from metadata.config.common import load_config_file
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.connections.database.sapS4HanaApplicationConnection import (
    SapS4HanaApplicationConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.generated.schema.type.entityLineage import LineageDetails
from metadata.generated.schema.type.usageRequest import UsageRequest
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.database.saps4hanaapplication.client import SapClient, Service
from metadata.utils import fqn
from metadata.utils.logger import ingestion_logger

Asset = tuple[str, str]
FIELDS = "Day,RequestId,Service,EntitySet,SourceService,SourceEntitySet,SourceColumn,TargetColumn"


@dataclass
class Activity:
    day: str
    reads: dict[Asset, set[str]] = field(default_factory=dict)
    edges: dict[tuple[Asset, Asset], dict[str, set[str]]] = field(default_factory=dict)


def _rows(client: SapClient, feed: str, day: str) -> Iterator[dict]:
    if not re.fullmatch(r"[ZY][A-Z0-9_]{1,63}", feed):
        raise ValueError("Expected a custom SAP service name")
    path = f"/sap/opu/odata/sap/{feed}/ActivitySet"
    base = {"$format": "json", "$filter": f"Day eq '{day}'", "$select": FIELDS}
    params = base
    seen = set()
    for _ in range(1000):
        page = client._get(path, params).json()["d"]
        yield from page["results"]
        link = page.get("__next")
        if not link:
            return
        url = urlsplit(urljoin(client.host + path, link))
        # Only carry the paging cursor forward. The origin, projection and day are fixed.
        cursor = [(k, v) for k, v in parse_qsl(url.query) if k in ("$skiptoken", "$skip")]
        if url._replace(query="").geturl() != client.host + path or len(cursor) != 1 or cursor[0] in seen:
            raise ValueError("Invalid activity pagination link")
        seen.add(cursor[0])
        params = base | dict(cursor)
    raise ValueError("Activity pagination limit exceeded")


def collect(client: SapClient, feed: str, day: str) -> Activity:
    if not client.config.services:
        raise ValueError("Explicit SAP services are required for activity import")
    services = {s for s in client.services() if isinstance(s, Service)}
    allowed = {s.name for s in services}
    if len(allowed) != len(services):
        raise ValueError("Ambiguous SAP service names")
    report = Activity(date.fromisoformat(day).isoformat())
    for index, row in enumerate(_rows(client, feed, report.day)):
        if index >= 50000:
            raise ValueError("Activity limit exceeded, narrow the feed")
        if row["Day"] != report.day or any(
            v is not None and not isinstance(v, str) for v in (row.get(k) for k in FIELDS.split(","))
        ):
            raise ValueError("Unexpected activity date or field type")
        target = (row["Service"], row["EntitySet"])
        if target[0] not in allowed or not target[1]:
            raise ValueError("Invalid activity target")
        request = row.get("RequestId")
        if request:
            report.reads.setdefault(target, set()).add(request)
        if not any(row.get(k) for k in ("SourceService", "SourceEntitySet", "SourceColumn", "TargetColumn")):
            if not request:
                raise ValueError("Missing request ID or dependency")
            continue
        source = (row.get("SourceService") or "", row.get("SourceEntitySet") or "")
        if source[0] not in allowed or not source[1] or source == target:
            raise ValueError("Invalid dependency source")
        columns = report.edges.setdefault((source, target), {})
        upstream, downstream = row.get("SourceColumn"), row.get("TargetColumn")
        if bool(upstream) != bool(downstream):
            raise ValueError("Incomplete column mapping")
        if upstream and downstream:
            columns.setdefault(downstream, set()).add(upstream)
    return report


def _column(table: Table, name: str) -> str:
    for column in table.columns:
        if model_str(column.name) == name and column.fullyQualifiedName:
            return model_str(column.fullyQualifiedName)
    raise ValueError(f"Unresolved column on {model_str(table.fullyQualifiedName)}")


def _resolve_tables(metadata: OpenMetadata, service: str, client_number: str, report: Activity) -> dict[Asset, Table]:
    assets = set(report.reads)
    for pair in report.edges:
        assets.update(pair)
    if len(assets) > 1000:
        raise ValueError("Activity contains more than 1,000 tables")
    tables = {}
    for schema, name in sorted(assets):
        key = fqn.build(
            metadata,
            entity_type=Table,
            service_name=service,
            database_name=f"Client_{client_number}",
            schema_name=schema,
            table_name=name,
            skip_es_search=True,
        )
        if not key:
            raise ValueError("Invalid activity table name")
        table = metadata.get_by_name(entity=Table, fqn=key)
        if not table or model_str(table.fullyQualifiedName) != key:
            raise ValueError(f"Unresolved activity table {key}")
        tables[schema, name] = table
    return tables


def publish(metadata: OpenMetadata, service: str, client_number: str, report: Activity, *, apply: bool = False) -> None:
    tables = _resolve_tables(metadata, service, client_number, report)
    edges = []
    for (source, target), mapping in report.edges.items():
        upstream, downstream = tables[source], tables[target]
        columns = [
            {"fromColumns": [_column(upstream, col) for col in sorted(inputs)], "toColumn": _column(downstream, output)}
            for output, inputs in sorted(mapping.items())
        ]
        details = LineageDetails.model_validate({"source": "ExternalTableLineage", "columnsLineage": columns})
        edges.append((model_str(upstream.fullyQualifiedName), model_str(downstream.fullyQualifiedName), details))

    usage = []
    for asset, requests in report.reads.items():
        table = tables[asset]
        # Reposting a table total also increments the database and schema rollups.
        response = metadata.client.get(f"/usage/table/{table.id.root}?date={report.day}&days=1")
        if not isinstance(response, dict) or not isinstance(response.get("usage"), list):
            raise TypeError("Invalid OpenMetadata usage response")
        existing = response["usage"]
        if not existing:
            usage.append((table, UsageRequest(date=report.day, count=len(requests))))
        elif (
            len(existing) != 1
            or existing[0]["date"] != report.day
            or existing[0]["dailyStats"]["count"] != len(requests)
        ):
            raise ValueError(f"Conflicting usage count for {model_str(table.fullyQualifiedName)}")
    if not apply:
        for upstream_name, downstream_name, details in edges:
            ingestion_logger().info(
                "Proposed lineage %s -> %s %s",
                upstream_name,
                downstream_name,
                details.model_dump_json(exclude_none=True),
            )
        for table, request in usage:
            ingestion_logger().info(
                "Proposed usage for %s on %s: %s", model_str(table.fullyQualifiedName), request.date, request.count
            )
    else:
        for upstream_name, downstream_name, details in edges:
            result = metadata.add_lineage_by_name(
                upstream_name, "table", downstream_name, "table", details, check_patch=True, return_lineage=False
            )
            if "error" in result:
                raise RuntimeError(result["error"])
        for table, request in usage:
            metadata.publish_table_usage(table, request)
    ingestion_logger().info(
        f"{'Applied' if apply else 'Dry run'}: {len(usage)} new usage totals, {len(edges)} lineage edges"
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workflow", type=Path)
    parser.add_argument("--feed", required=True)
    parser.add_argument("--day", required=True, type=date.fromisoformat)
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    workflow = OpenMetadataWorkflowConfig.model_validate(load_config_file(args.workflow))
    source = workflow.source
    if (
        not source.serviceName
        or not source.serviceConnection
        or not isinstance(source.serviceConnection.root.config, SapS4HanaApplicationConnection)
    ):
        raise ValueError("Expected an SAP S/4HANA Application workflow with an inline connection")
    config = source.serviceConnection.root.config
    report = collect(SapClient(config), args.feed, args.day.isoformat())
    metadata = OpenMetadata(workflow.workflowConfig.openMetadataServerConfig)
    try:
        publish(metadata, source.serviceName, config.clientNumber or "100", report, apply=args.apply)
    finally:
        metadata.close()


if __name__ == "__main__":
    main()
