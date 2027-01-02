# StarRocks

In this section, we provide guides and references to use the StarRocks connector.

## Requirements

You can find further information on the StarRocks connector in the [docs](https://docs.open-metadata.org/connectors/database/starrocks).

## Connection Details

$$section
### Scheme $(id="scheme")

SQLAlchemy driver scheme options.
$$

$$section
### Username $(id="username")

Username to connect to StarRocks. This user should have privileges to read all the metadata in StarRocks.
$$

$$section
### Password $(id="password")

Password to connect to StarRocks.
$$

$$section
### Host Port $(id="hostPort")

This parameter specifies the fe host and fe query port of the StarRocks instance. This should be specified as a string in the format `hostname:port`. For example, you might set the hostPort parameter to `localhost:9030`.


$$

$$section
### Catalog $(id="catalog")

The connector runs `SET CATALOG` on every connection checkout (StarRocks 3.0+). Leave blank to select `default_catalog` for internal tables. To ingest one external catalog, enter its name (for example, `iceberg_prod`). The user needs access to that catalog and its tables. Database Schema restricts discovery within the selected catalog.
$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata, the Database Service hierarchy works as follows:

```
Database Service > Database > Schema > Table
```

StarRocks databases appear as schemas. The OpenMetadata database defaults to `default` for internal tables or the external catalog name for external tables. This field overrides that name. Keep the catalog name for three-part SQL references.
$$

$$section
### Database Schema $(id="databaseSchema")
This is an optional parameter. When set, the value will be used to restrict the metadata reading to a single database (corresponding to the value passed in this field). When left blank, OpenMetadata will scan all the databases.
$$

$$section
### SSL CA $(id="caCertificate")
The CA certificate used for SSL validation (`ssl_ca`)
$$

$$section
### SSL Certificate $(id="sslCertificate")
The SSL certificate used for client authentication (`ssl_cert`)
$$

$$section
### SSL Key $(id="sslKey")
The private key associated with the SSL certificate (`ssl_key`)
$$

$$section
### Connection Options $(id="connectionOptions")
Additional connection options to build the URL that can be sent to the service during the connection.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Additional connection arguments such as security or protocol configs that can be sent to the service during connection.
$$
