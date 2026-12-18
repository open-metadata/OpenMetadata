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

import json
from pathlib import Path
from unittest.mock import Mock

import pytest
import requests
import yaml

from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.connections.database.sapS4HanaApplicationConnection import (
    SapS4HanaApplicationConnection,
)
from metadata.generated.schema.entity.services.connections.testConnectionDefinition import (
    TestConnectionDefinition as ConnectionDefinition,
)
from metadata.generated.schema.metadataIngestion.workflow import OpenMetadataWorkflowConfig
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.models.barrier import Barrier
from metadata.ingestion.source.database.saps4hanaapplication.client import SapClient
from metadata.ingestion.source.database.saps4hanaapplication.metadata import SapS4HanaApplicationSource
from metadata.ingestion.source.database.saps4hanaapplication.parser import parse_metadata


@pytest.fixture
def http(monkeypatch):
    replies = []

    def send(request, **kwargs):
        response = requests.Response()
        response.status_code, response._content = replies.pop(0)
        response.request = request
        response.url = request.url
        return response

    transport = Mock(side_effect=send)
    monkeypatch.setattr(requests.Session, "send", transport)
    return replies, transport


HOST = "https://sap.example.com"
CATALOG = HOST + "/sap/opu/odata/IWFND/CATALOGSERVICE;v=2/ServiceCollection"
URL = HOST + "/sap/opu/odata/sap/API_ORDER/$metadata"
XML = b"""<edmx:Edmx xmlns:edmx="http://schemas.microsoft.com/ado/2007/06/edmx">
<edmx:DataServices><Schema Namespace="Order" xmlns="http://schemas.microsoft.com/ado/2008/09/edm"
 xmlns:sap="http://www.sap.com/Protocols/SAPData">
<EntityType Name="ItemType"><Key><PropertyRef Name="ID"/><PropertyRef Name="Line"/></Key>
<Property Name="ID" Type="Edm.String" MaxLength="10" sap:label="Sales Order"/>
<Property Name="Line" Type="Edm.Int32"/>
<Property Name="Amount" Type="Edm.Decimal" Precision="15" Scale="2" Nullable="false"/>
</EntityType>
<EntityContainer Name="Container"><EntitySet Name="Items" EntityType="Order.ItemType"/></EntityContainer>
</Schema></edmx:DataServices></edmx:Edmx>"""


def config(**kwargs):
    return SapS4HanaApplicationConnection.model_validate(
        dict(hostPort=HOST, authType={"username": "reader", "password": "test"}, **kwargs)
    )


def test_explicit_metadata_only(http):
    replies, transport = http
    replies.append((200, XML))
    client = SapClient(config(services=["API_ORDER"]))
    (service,) = client.services()
    (table,) = client.tables(service)
    assert table.name == "Items"
    assert [c.name.root for c in table.columns] == ["ID", "Line", "Amount"]
    assert table.columns[0].dataLength == 10
    assert table.columns[0].description.root == "Sales Order"
    assert table.columns[2].dataType.value == "DECIMAL"
    assert (table.columns[2].precision, table.columns[2].scale) == (15, 2)
    assert table.columns[2].constraint.value == "NOT_NULL"
    assert table.keys == ["ID", "Line"]
    (request,) = transport.call_args_list
    assert request.args[0].url == URL + "?sap-client=100"
    assert request.args[0].headers["Authorization"].startswith("Basic ")


def test_gateway_versions_match_explicit_schema_names(http):
    replies, _ = http
    paths = ["/sap/opu/odata/sap/API_ORDER", "/sap/opu/odata/sap/API_ORDER;v=0002"]
    entries = [{"TechnicalServiceName": "API_ORDER", "ServiceUrl": HOST + path + "/"} for path in paths]
    replies.append((200, json.dumps({"d": {"results": entries}}).encode()))

    discovered = list(SapClient(config()).services())
    assert [service.name for service in discovered] == ["API_ORDER", "API_ORDER;v=0002"]
    assert discovered == list(SapClient(config(services=paths)).services())


def test_gateway_pagination(http):
    replies, _ = http
    replies.append(
        (
            200,
            json.dumps(
                {
                    "d": {
                        "results": [{"TechnicalServiceName": "API_ORDER", "ServiceUrl": URL.removesuffix("$metadata")}],
                        "__next": CATALOG + "?$skip=1",
                    }
                }
            ).encode(),
        )
    )
    replies.append((200, json.dumps({"d": {"results": [{"TechnicalServiceName": "API_CUSTOMER"}]}}).encode()))
    assert [s.name for s in SapClient(config()).services()] == ["API_ORDER", "API_CUSTOMER"]


@pytest.mark.parametrize("link", ["https://untrusted.example/sap", "//untrusted.example/sap", HOST + "/business/rows"])
def test_reject_untrusted_next(link, http):
    replies, transport = http
    replies.append((200, json.dumps({"d": {"results": [], "__next": link}}).encode()))
    with pytest.raises(ValueError):
        list(SapClient(config()).services())
    assert transport.call_count == 1


def test_reject_invalid_metadata():
    with pytest.raises(ValueError):
        parse_metadata(b"<html>Login</html>")


def test_oauth_and_explicit_path(http):
    replies, transport = http
    replies.extend([(200, b'{"access_token":"token","expires_in":3600}'), (200, XML), (200, XML)])
    client = SapClient(
        SapS4HanaApplicationConnection(
            hostPort=HOST,
            services=["/sap/opu/odata/sap/API_ORDER/"],
            authType={"clientId": "id", "clientSecret": "secret", "tokenEndpoint": HOST + "/token"},
        )
    )
    client.check_access()
    client.check_access()
    token, first, second = [call.args[0] for call in transport.call_args_list]
    assert token.method == "POST"
    assert token.body == "grant_type=client_credentials"
    assert first.url == second.url == URL + "?sap-client=100"
    assert first.headers["Authorization"] == "Bearer token"


@pytest.mark.parametrize("lookup_failed", [False, True])
def test_source_workflow(http, association_document, lookup_failed):
    replies, transport = http
    replies.extend([(200, XML), (200, association_document), (200, association_document), (200, XML), (403, b"")])
    metadata = Mock()
    path = (
        Path(__file__).resolve().parents[5]
        / "openmetadata-service/src/main/resources/json/data/testConnections/database/saps4hanaapplication.json"
    )
    metadata.get_by_name.return_value = ConnectionDefinition.model_validate_json(path.read_text())
    source = SapS4HanaApplicationSource.create(
        {
            "type": "SapS4HanaApplication",
            "serviceName": "S4",
            "serviceConnection": {
                "config": config(services=["API_ORDER"]).model_dump(mode="json")
                | {"authType": {"username": "reader", "password": "test"}}
            },
            "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
        },
        metadata,
    )
    try:
        ctx = source.context.get()
        ctx.upsert("database_service", "S4")
        (database,) = source.get_database_names()
        assert database == "Client_100"
        (db_request,) = source.yield_database(database)
        assert db_request.right.service.root == "S4"
        ctx.upsert("database", database)
        (schema,) = source.get_database_schema_names()
        (schema_request,) = source.yield_database_schema(schema)
        assert schema_request.right.database.root == "S4.Client_100"
        ctx.upsert("database_schema", schema)
        table, orders = source.get_tables_name_and_type()
        assert orders.name == "Orders"
        metadata.get_by_name.return_value = None
        if lookup_failed:
            metadata.get_by_name.side_effect = requests.Timeout("Parent lookup timed out")
        (record,) = source.yield_table(table)
        assert "S4.Client_100.API_ORDER.Items" in source.database_source_state
        if lookup_failed:
            (failure,) = source.status.failures
            assert "Parent lookup timed out" in failure.error
            source.source_config.markDeletedTables = True
            assert not list(source.mark_tables_as_deleted())
        assert record.right.databaseSchema.root == "S4.Client_100.API_ORDER"
        assert record.right.tableConstraints[0].columns == ["ID", "Line"]
        assert len(record.right.tableConstraints) == 1
        deferred = iter(source.yield_table_constraints())
        assert isinstance(next(deferred).right, Barrier)
        stored = Table.model_construct(
            name=record.right.name, columns=table.columns, tableConstraints=record.right.tableConstraints
        )
        parent = Table.model_construct(columns=orders.columns)
        metadata.get_by_name.side_effect = lambda entity, fqn, **kwargs: parent if fqn.endswith(".Orders") else stored
        (patch,) = deferred
        assert len(patch.right.original_entity.tableConstraints) == 1
        constraints = patch.right.new_entity.tableConstraints
        assert constraints[0].columns == ["ID", "Line"]
        assert constraints[1].referredColumns[0].root == "S4.Client_100.API_ORDER.Orders.ID"
        (existing,) = source.yield_table(table)
        assert existing.right.tableConstraints == constraints
        source.source_config.tableFilterPattern = FilterPattern(excludes=["Orders"])
        (item,) = source.get_tables_name_and_type()
        assert not item.references
        source.source_config.tableFilterPattern = FilterPattern(excludes=["Items"])
        assert not list(source.get_tables_name_and_type())
        assert len(source.status.failures) == int(lookup_failed)
        assert not list(source.get_tables_name_and_type())
        assert len(source.status.failures) == int(lookup_failed) + 1
        assert not list(source.mark_tables_as_deleted())
        assert all(call.args[0].url.startswith(URL + "?") for call in transport.call_args_list)
    finally:
        source.close()


@pytest.fixture
def association_document():
    return XML.replace(
        b"<EntityContainer",
        b"""<EntityType Name="Header">
        <Key><PropertyRef Name="ID"/></Key><Property Name="ID" Type="Edm.String"/>
        </EntityType>
        <Association Name="ItemsHeader"><ReferentialConstraint>
        <Principal Role="Header"><PropertyRef Name="ID"/></Principal>
        <Dependent Role="Item"><PropertyRef Name="ID"/></Dependent>
        </ReferentialConstraint></Association>
        <EntityContainer""",
    ).replace(
        b"</EntityContainer>",
        b"""<EntitySet Name="Orders" EntityType="Order.Header"/>
        <AssociationSet Name="ItemsHeader" Association="Order.ItemsHeader">
        <End Role="Header" EntitySet="Orders"/><End Role="Item" EntitySet="Items"/>
        </AssociationSet></EntityContainer>""",
    )


def test_explicit_association(association_document):
    items, orders = parse_metadata(association_document)
    assert not orders.references
    (reference,) = items.references
    assert reference.target == "Orders"
    assert reference.columns == reference.referred == ["ID"]


@pytest.mark.parametrize(
    "value",
    [
        "https://external.example/sap/opu/odata/sap/ITEMS",
        "//external.example/sap",
        "/sap/opu/odata/../private",
        "API_ORDER?$expand=Items",
    ],
)
def test_invalid_service(value, http):
    _, transport = http
    with pytest.raises(ValueError):
        SapClient(config(services=[value])).check_access()
    assert not transport.called


def test_no_redirect(http):
    replies, transport = http
    replies.append((302, b""))
    with pytest.raises(ValueError):
        SapClient(config(services=["API_ORDER"])).check_access()
    assert transport.call_args.kwargs["allow_redirects"] is False


def test_no_xml_entities():
    with pytest.raises(ValueError):
        parse_metadata(b'<!DOCTYPE edmx:Edmx [<!ENTITY label "test">]>' + XML)


def test_example_workflow():
    path = Path(__file__).resolve().parents[4] / "src/metadata/examples/workflows/saps4hanaapplication.yaml"
    raw = path.read_text().replace("${OPENMETADATA_HOST_PORT}", "https://metadata.example.com/api")
    workflow = OpenMetadataWorkflowConfig.model_validate(yaml.safe_load(raw))
    connection = workflow.source.serviceConnection.root.config
    assert isinstance(connection, SapS4HanaApplicationConnection)
    assert [service.name for service in SapClient(connection).services()] == [
        "API_BUSINESS_PARTNER",
        "API_SALES_ORDER_SRV",
    ]


def test_gateway_access(http):
    replies, _ = http
    replies.extend([(200, b'{"d":{"results":[{"TechnicalServiceName":"ORDERS"}]}}'), (200, b'{"d":{"results":[]}}')])
    client = SapClient(config())
    client.check_access()
    with pytest.raises(ValueError, match="No OData services"):
        client.check_access()


def test_insecure_url():
    with pytest.raises(ValueError):
        SapClient(config().model_copy(update={"hostPort": "http://sap.example.com"}))


def test_versioned_service_names():
    services = [f"/sap/opu/odata4/sap/group/srvd_a2x/sap/{name}/0001/" for name in ("orders", "partners")]
    assert [s.name for s in SapClient(config(services=services)).services()] == ["orders_0001", "partners_0001"]


def test_derived_types_keep_base_keys_and_columns():
    document = XML.replace(
        b"<EntityContainer",
        b"""
    <EntityType Name="Child" BaseType="Order.ItemType"/>
    <EntityType Name="Grandchild" BaseType="Order.Child"><Property Name="Note" Type="Edm.String"/></EntityType>
    <EntityContainer""",
    ).replace(
        b"</EntityContainer>",
        b"""
    <EntitySet Name="Children" EntityType="Order.Child"/>
    <EntitySet Name="Grandchildren" EntityType="Order.Grandchild"/>
    </EntityContainer>""",
    )
    base, child, grandchild = parse_metadata(document)
    assert child.columns == base.columns
    assert grandchild.keys == child.keys == ["ID", "Line"]
    assert [c.name.root for c in grandchild.columns] == ["ID", "Line", "Amount", "Note"]


@pytest.mark.parametrize("parent", [b"Order.Missing", b"Order.ItemType"])
def test_bad_base_type_fails_instead_of_dropping_metadata(parent):
    with pytest.raises(ValueError, match="OData"):
        parse_metadata(XML.replace(b'Name="ItemType"', b'Name="ItemType" BaseType="' + parent + b'"'))


def test_application_connection_uses_api_routing():
    from metadata.utils.constants import NON_SQA_DATABASE_CONNECTIONS

    assert config().type.value in NON_SQA_DATABASE_CONNECTIONS
