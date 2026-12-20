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
from metadata.ingestion.source.database.saps4hanaapplication.activity import collect, publish
from metadata.ingestion.source.database.saps4hanaapplication.client import RejectedService, SapClient, Service
from metadata.ingestion.source.database.saps4hanaapplication.metadata import SapS4HanaApplicationSource
from metadata.ingestion.source.database.saps4hanaapplication.parser import Reference, parse_metadata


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


def catalog(*entries):
    return 200, json.dumps({"d": {"results": list(entries)}}).encode()


def discovery_source(replies):
    metadata = Mock()
    path = (
        Path(__file__).resolve().parents[5]
        / "openmetadata-service/src/main/resources/json/data/testConnections/database/saps4hanaapplication.json"
    )
    metadata.get_by_name.return_value = ConnectionDefinition.model_validate_json(path.read_text())
    replies.append(catalog({"TechnicalServiceName": "API_ORDER"}))
    source = SapS4HanaApplicationSource.create(
        {
            "type": "SapS4HanaApplication",
            "serviceName": "S4",
            "serviceConnection": {
                "config": {
                    "type": "SapS4HanaApplication",
                    "hostPort": HOST,
                    "authType": {"username": "reader", "password": "test"},
                }
            },
            "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
        },
        metadata,
    )
    ctx = source.context.get()
    ctx.upsert("database_service", "S4")
    ctx.upsert("database", "Client_100")
    return source


@pytest.mark.parametrize(
    "reported",
    [
        "https://sapgw-internal.corp:44300/sap/opu/odata/sap/API_ORDER/",
        "http://sap.example.com/sap/opu/odata/sap/API_ORDER/",
        "https://sap.example.com/sap/opu/odata/sap/API_ORDER/?sap-client=100",
    ],
)
def test_gateway_url_from_another_host_is_read_from_the_configured_host(reported, http):
    replies, transport = http
    replies.extend([catalog({"TechnicalServiceName": "API_ORDER", "ServiceUrl": reported}), (200, XML)])
    client = SapClient(config())
    (service,) = client.services()
    assert service.name == "API_ORDER"
    (table,) = client.tables(service)
    assert table.name == "Items"
    assert transport.call_args_list[-1].args[0].url == URL + "?sap-client=100"


def test_gateway_entry_outside_odata_is_skipped_not_fatal(http):
    replies, _ = http
    replies.append(
        catalog(
            {"TechnicalServiceName": "WEBGUI", "ServiceUrl": HOST + "/sap/bc/gui/sap/its/webgui"},
            {"ServiceUrl": None},
            {"TechnicalServiceName": "API_ORDER", "ServiceUrl": HOST + "/sap/opu/odata/sap/API_ORDER/"},
        )
    )
    rejected_gui, rejected_blank, service = SapClient(config()).services()
    assert isinstance(rejected_gui, RejectedService) and "webgui" in rejected_gui.entry
    assert isinstance(rejected_blank, RejectedService)
    assert service == Service("API_ORDER", "/sap/opu/odata/sap/API_ORDER")


def test_explicit_service_on_another_host_still_fails(http):
    with pytest.raises(ValueError):
        list(SapClient(config(services=["https://sapgw-internal.corp/sap/opu/odata/sap/API_ORDER"])).services())


def test_discovery_skips_bad_and_colliding_services_and_ingests_the_rest(http):
    replies, _ = http
    source = discovery_source(replies)
    try:
        replies.append(
            catalog(
                {"TechnicalServiceName": "WEBGUI", "ServiceUrl": HOST + "/sap/bc/gui/sap/its/webgui"},
                {"TechnicalServiceName": "ZFOO", "ServiceUrl": HOST + "/sap/opu/odata/sap/ZFOO/"},
                {"TechnicalServiceName": "ZFOO", "ServiceUrl": HOST + "/sap/opu/odata/MYNS/ZFOO/"},
                {
                    "TechnicalServiceName": "API_ORDER",
                    "ServiceUrl": "https://internal:44300/sap/opu/odata/sap/API_ORDER/",
                },
            )
        )
        assert list(source.get_database_schema_names()) == ["API_ORDER"]
        assert list(source.services) == ["API_ORDER"]
        (warning,) = source.status.warnings
        assert "webgui" in next(iter(warning))
        (failure,) = source.status.failures
        assert failure.name == "ZFOO"
        assert "/sap/opu/odata/MYNS/ZFOO" in failure.error and "/sap/opu/odata/sap/ZFOO" in failure.error
        # The colliding names are absent from the inventory, so deletion never visits their schemas.
        assert "ZFOO" not in list(source.get_raw_database_schema_names())
    finally:
        source.close()


V4 = b"""<edmx:Edmx Version="4.0" xmlns:edmx="http://docs.oasis-open.org/odata/ns/edmx">
<edmx:DataServices><Schema Namespace="com.sap.gateway.srvd_a2x.orders.v0001" Alias="SAP"
 xmlns="http://docs.oasis-open.org/odata/ns/edm">
<EntityType Name="HeaderType"><Key><PropertyRef Name="OrderID"/></Key>
<Property Name="OrderID" Type="Edm.String" MaxLength="10" Nullable="false"/>
<NavigationProperty Name="_Item" Type="Collection(SAP.ItemType)" Partner="_Header"/>
</EntityType>
<EntityType Name="ItemType"><Key><PropertyRef Name="OrderID"/><PropertyRef Name="ItemID"/></Key>
<Property Name="OrderID" Type="Edm.String" MaxLength="10" Nullable="false"/>
<Property Name="ItemID" Type="Edm.String" MaxLength="6" Nullable="false"/>
<NavigationProperty Name="_Header" Type="SAP.HeaderType" Partner="_Item">
<ReferentialConstraint Property="OrderID" ReferencedProperty="OrderID"/></NavigationProperty>
<NavigationProperty Name="_Missing" Type="SAP.HeaderType">
<ReferentialConstraint Property="NoSuchColumn" ReferencedProperty="OrderID"/></NavigationProperty>
<NavigationProperty Name="_Unbound" Type="SAP.HeaderType">
<ReferentialConstraint Property="OrderID" ReferencedProperty="OrderID"/></NavigationProperty>
</EntityType>
<EntityContainer Name="Container">
<EntitySet Name="Header" EntityType="SAP.HeaderType"><NavigationPropertyBinding Path="_Item" Target="Item"/></EntitySet>
<EntitySet Name="Item" EntityType="SAP.ItemType">
<NavigationPropertyBinding Path="_Header" Target="Header"/>
<NavigationPropertyBinding Path="_Missing" Target="Header"/>
</EntitySet>
</EntityContainer></Schema></edmx:DataServices></edmx:Edmx>"""


def test_v4_navigation_constraints_become_foreign_keys():
    header, item = parse_metadata(V4)
    assert item.keys == ["OrderID", "ItemID"]
    assert not header.references
    # Only the bound constraint whose columns exist on both sides is kept.
    assert item.references == [Reference(["OrderID"], "Header", ["OrderID"])]


def test_v2_association_naming_a_missing_column_is_dropped(association_document):
    document = association_document.replace(
        b'<Dependent Role="Item"><PropertyRef Name="ID"/>', b'<Dependent Role="Item"><PropertyRef Name="Missing"/>'
    )
    items, _ = parse_metadata(document)
    assert not items.references


def test_deferred_foreign_keys_are_patched_once(http, association_document):
    replies, _ = http
    source = discovery_source(replies)
    try:
        replies.extend([catalog({"TechnicalServiceName": "API_ORDER"}), (200, association_document)])
        (schema,) = source.get_database_schema_names()
        source.context.get().upsert("database_schema", schema)
        items, _ = source.get_tables_name_and_type()
        source.metadata.get_by_name.return_value = None
        list(source.yield_table(items))
        assert len(list(source.yield_table_constraints())) == 2  # barrier + one missing-table error
        assert not list(source.yield_table_constraints())
    finally:
        source.close()


def test_server_stored_empty_service_list_means_discovery(http):
    # The server stores an omitted list as an empty one; this is the connection it returned in a local E2E run.
    from metadata.generated.schema.entity.services.databaseService import DatabaseService

    stored = DatabaseService.model_validate(
        {
            "id": "00000000-0000-0000-0000-000000000001",
            "name": "SAP_S4_discovery",
            "serviceType": "SapS4HanaApplication",
            "connection": {
                "config": {
                    "type": "SapS4HanaApplication",
                    "hostPort": HOST + "/",
                    "authType": {"authType": "basic", "username": "reader", "password": "secret"},
                    "clientNumber": "100",
                    "supportsMetadataExtraction": True,
                    "services": [],
                }
            },
        }
    )
    connection = stored.connection.config
    assert isinstance(connection, SapS4HanaApplicationConnection)
    replies, transport = http
    replies.append(catalog({"TechnicalServiceName": "API_ORDER"}))
    assert [s.name for s in SapClient(connection).services()] == ["API_ORDER"]
    assert transport.call_args.args[0].url.startswith(CATALOG + "?")


def test_discovery_fails_when_all_service_names_collide(http):
    replies, _ = http
    source = discovery_source(replies)
    try:
        replies.append(
            catalog(
                {"ServiceUrl": HOST + "/sap/opu/odata/sap/ZFOO/"},
                {"ServiceUrl": HOST + "/sap/opu/odata/MYNS/ZFOO/"},
            )
        )
        with pytest.raises(ValueError, match="No SAP services discovered"):
            list(source.get_database_schema_names())
        assert not list(source.get_raw_database_schema_names())
        (failure,) = source.status.failures
        assert failure.name == "ZFOO"
    finally:
        source.close()


def test_colliding_services_block_schema_deletion(http, monkeypatch):
    replies, _ = http
    deletions = []
    monkeypatch.setattr(
        "metadata.ingestion.source.database.database_service.delete_entity_from_source",
        lambda **kwargs: deletions.append(kwargs) or iter(()),
    )
    source = discovery_source(replies)
    try:
        source.source_config.markDeletedSchemas = True
        replies.append(
            catalog(
                {"TechnicalServiceName": "ZFOO", "ServiceUrl": HOST + "/sap/opu/odata/sap/ZFOO/"},
                {"TechnicalServiceName": "ZFOO", "ServiceUrl": HOST + "/sap/opu/odata/MYNS/ZFOO/"},
                {"TechnicalServiceName": "API_ORDER"},
            )
        )
        assert list(source.get_database_schema_names()) == ["API_ORDER"]
        assert not list(source.mark_schemas_as_deleted())
        assert not deletions
    finally:
        source.close()


def test_duplicate_navigation_constraints_yield_one_foreign_key():
    document = V4.replace(
        b'<NavigationProperty Name="_Missing"',
        b"""<NavigationProperty Name="_HeaderAgain" Type="SAP.HeaderType">
<ReferentialConstraint Property="OrderID" ReferencedProperty="OrderID"/></NavigationProperty>
<NavigationProperty Name="_Missing\"""",
    ).replace(
        b'<NavigationPropertyBinding Path="_Missing"',
        b'<NavigationPropertyBinding Path="_HeaderAgain" Target="Header"/>\n<NavigationPropertyBinding Path="_Missing"',
    )
    _, item = parse_metadata(document)
    assert item.references == [Reference(["OrderID"], "Header", ["OrderID"])]


def activity_row(**fields):
    return {"Day": "2026-12-17", "Service": "API_ORDER", "EntitySet": "Items", "RequestId": "r1", **fields}


def activity_page(rows, link=None):
    page = {"results": rows}
    if link:
        page["__next"] = link
    return 200, json.dumps({"d": page}).encode()


def test_activity_gateway_counts_and_lineage(http):

    replies, transport = http
    path = "/sap/opu/odata/sap/Z_ACTIVITY_SRV/ActivitySet"
    mapping = {
        "SourceService": "API_ORDER",
        "SourceEntitySet": "Orders",
        "SourceColumn": "ID",
        "TargetColumn": "OrderID",
    }
    replies.extend(
        [
            activity_page([activity_row(), activity_row(**mapping)], HOST + path + "?$skiptoken=2"),
            activity_page([activity_row(**mapping), activity_row(RequestId="r2")]),
        ]
    )
    report = collect(SapClient(config(services=["API_ORDER"])), "Z_ACTIVITY_SRV", "2026-12-17")
    assert report.reads == {("API_ORDER", "Items"): {"r1", "r2"}}
    assert report.edges == {(("API_ORDER", "Orders"), ("API_ORDER", "Items")): {"OrderID": {"ID"}}}
    assert all(call.args[0].url.startswith(HOST + path + "?") for call in transport.call_args_list)
    assert "%24skiptoken=2" in transport.call_args_list[1].args[0].url


@pytest.mark.parametrize("link", ["https://other.example/ActivitySet", "/sap/opu/odata/sap/Z_ACTIVITY_SRV/Orders"])
def test_activity_rejects_redirected_pages(http, link):

    replies, transport = http
    replies.append(activity_page([activity_row()], link))
    with pytest.raises(ValueError, match="pagination"):
        collect(SapClient(config(services=["API_ORDER"])), "Z_ACTIVITY_SRV", "2026-12-17")
    assert transport.call_count == 1


@pytest.mark.parametrize("apply,existing", [(False, 0), (True, 0), (True, 1), (True, 2)])
def test_activity_sdk_payloads(http, apply, existing):
    from metadata.generated.schema.entity.services.connections.metadata.openMetadataConnection import (
        OpenMetadataConnection,
    )
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    replies, _ = http
    config_api = OpenMetadataConnection.model_validate(
        {
            "hostPort": "https://metadata.example.com/api",
            "authProvider": "openmetadata",
            "securityConfig": {"jwtToken": "test"},
            "enableVersionValidation": False,
        }
    )
    metadata = OpenMetadata(config_api)
    replies.append(
        activity_page(
            [
                activity_row(
                    SourceService="API_ORDER", SourceEntitySet="Orders", SourceColumn="ID", TargetColumn="OrderID"
                )
            ]
        )
    )
    client = SapClient(config(services=["API_ORDER"]))
    report = collect(client, "Z_ACTIVITY_SRV", "2026-12-17")
    prefix = "S4.Client_100.API_ORDER."

    def get(path, **kwargs):
        if path.startswith("/usage/"):
            return {"usage": [{"date": report.day, "dailyStats": {"count": existing}}] if existing else []}
        if path.startswith("/lineage/"):
            return None
        name = path.split("?")[0].split(".")[-1]
        col = "ID" if name == "Orders" else "OrderID"
        return {
            "id": "11111111-1111-1111-1111-111111111111",
            "name": name,
            "fullyQualifiedName": prefix + name,
            "columns": [{"name": col, "dataType": "INT", "fullyQualifiedName": prefix + name + "." + col}],
        }

    metadata.client = Mock()
    metadata.client.get.side_effect = get
    if existing == 2:
        with pytest.raises(ValueError, match="Conflicting usage"):
            publish(metadata, "S4", "100", report, apply=apply)
        assert not metadata.client.put.called and not metadata.client.post.called
        return
    publish(metadata, "S4", "100", report, apply=apply)
    if not apply:
        assert not metadata.client.put.called and not metadata.client.post.called
        return
    request = metadata.client.put.call_args
    assert request.args[0].endswith("/table/name/" + prefix + "Orders/table/name/" + prefix + "Items")
    (mapping,) = json.loads(request.kwargs["data"])["columnsLineage"]
    assert mapping["fromColumns"] == [prefix + "Orders.ID"]
    assert mapping["toColumn"] == prefix + "Items.OrderID"
    if existing:
        assert not metadata.client.post.called
    else:
        assert json.loads(metadata.client.post.call_args.kwargs["data"]) == {"date": report.day, "count": 1}


@pytest.mark.parametrize(
    "fields",
    [
        {"Service": "PRIVATE"},
        {"Day": "2026-12-18"},
        {"SourceService": "PRIVATE", "SourceEntitySet": "Orders"},
        {"SourceService": "API_ORDER", "SourceEntitySet": "Orders", "TargetColumn": "ID"},
        {"SourceService": "API_ORDER", "SourceEntitySet": "Items"},
        {"RequestId": ""},
    ],
)
def test_activity_rejects_invalid_evidence(http, fields):
    replies, _ = http
    replies.append(activity_page([activity_row(**fields)]))
    with pytest.raises(ValueError):
        collect(SapClient(config(services=["API_ORDER"])), "Z_ACTIVITY_SRV", "2026-12-17")


def test_activity_requires_unambiguous_services(http):
    _, transport = http
    for services in (None, ["/sap/opu/odata/sap/API_ORDER", "/sap/opu/odata/other/API_ORDER"]):
        with pytest.raises(ValueError):
            collect(SapClient(config(services=services)), "Z_ACTIVITY_SRV", "2026-12-17")
    assert not transport.called


def test_activity_separates_usage_and_table_only_dependencies(http):
    replies, _ = http
    replies.append(
        activity_page(
            [activity_row(), activity_row(RequestId=None, SourceService="API_ORDER", SourceEntitySet="Orders")]
        )
    )
    report = collect(SapClient(config(services=["API_ORDER"])), "Z_ACTIVITY_SRV", "2026-12-17")
    assert report.reads == {("API_ORDER", "Items"): {"r1"}}
    assert report.edges == {(("API_ORDER", "Orders"), ("API_ORDER", "Items")): {}}


def test_activity_cli_dry_run(http, monkeypatch, tmp_path):
    import sys

    from metadata.ingestion.source.database.saps4hanaapplication.activity import main

    replies, transport = http
    template = Path(__file__).resolve().parents[4] / "src/metadata/examples/workflows/saps4hanaapplication.yaml"
    workflow = yaml.safe_load(template.read_text())
    workflow["workflowConfig"]["openMetadataServerConfig"].update(
        hostPort="https://metadata.example.com/api", enableVersionValidation=False
    )
    path = tmp_path / "sap.yaml"
    path.write_text(yaml.safe_dump(workflow))
    monkeypatch.setattr(sys, "argv", ["activity", str(path), "--feed", "Z_ACTIVITY_SRV", "--day", "2026-12-17"])
    name = "SAP_S4HANA.Client_100.API_SALES_ORDER_SRV.Items"
    table = {"id": "11111111-1111-1111-1111-111111111111", "name": "Items", "fullyQualifiedName": name, "columns": []}
    replies.extend(
        [
            activity_page([activity_row(Service="API_SALES_ORDER_SRV")]),
            (200, json.dumps(table).encode()),
            (200, b'{"usage":[]}'),
        ]
    )
    main()
    calls = [call.args[0] for call in transport.call_args_list]
    assert [req.method for req in calls] == ["GET", "GET", "GET"]
    assert "/Z_ACTIVITY_SRV/ActivitySet?" in calls[0].url
    assert name in calls[1].url
    assert "/usage/table/" in calls[2].url
