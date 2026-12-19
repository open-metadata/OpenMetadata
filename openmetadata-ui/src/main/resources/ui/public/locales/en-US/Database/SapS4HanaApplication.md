# SAP S/4HANA Application

Catalog logical business entities from SAP OData metadata. This connector reads service definitions over HTTPS and never requests business records or connects to the HANA database.

## Requirements

Grant read access to the approved services' `$metadata` documents. For automatic discovery, also grant access to the SAP Gateway catalog at `/sap/opu/odata/IWFND/CATALOGSERVICE;v=2/ServiceCollection`. Use an explicit list if catalog discovery is restricted.

Each SAP client appears as a database. Each service appears as a schema, each entity set as an external table and each property as a column. The connector reads primary keys, OData V2 association constraints and OData V4 navigation property constraints. These constraints describe relationships between records. They do not show how one entity derives data from another, so the connector does not publish lineage. Physical tables, profiling and sampling are outside its scope.

## Connection Details

$$section
### Host and Port $(id="hostPort")

Enter the HTTPS origin, for example `https://sap.example.com:8443`. The ingestion runner must trust the server certificate.
$$

$$section
### Authentication Type $(id="authType")

Use a read-only SAP username and password or OAuth 2.0 client credentials with an absolute HTTPS token endpoint.
$$

$$section
### Client Number $(id="clientNumber")

Enter the three-digit SAP client, for example `100`.
$$

$$section
### OData Services $(id="services")

Enter approved service names such as `API_BUSINESS_PARTNER` or paths such as `/sap/opu/odata/sap/API_SALES_ORDER_SRV/`. Leave the list empty to discover services through Gateway. Discovery reads the OData V2 catalog, so list OData V4 services explicitly. Discovered services are always read from the configured host, even when Gateway reports a different internal host name. Entries outside `/sap/opu/odata/` are skipped with a warning. Two services whose names would collide are skipped and reported as a failure. The connection test checks every explicit service or checks catalog access in discovery mode. Schema and table filters apply during ingestion.

Keep deletion detection disabled until you have verified that discovery covers the intended assets.
$$
