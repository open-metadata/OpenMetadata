# InterSystems IRIS

In this section, we provide guides and references to use the InterSystems IRIS connector.

## Requirements
To extract metadata, the login used in the connection needs `SELECT` on the schemas you want in OpenMetadata. A schema the login cannot read is not listed.

```SQL
CREATE USER <username> IDENTIFIED BY '<password>';

-- Metadata, profiler, data quality and sample data all read through SELECT
GRANT SELECT ON SCHEMA <schema> TO <username>;

-- Optional, independent of each other:
-- the element type and dimension of VECTOR columns
GRANT SELECT ON %Dictionary.CompiledProperty TO <username>;
-- the official dialect's full reflection (calculated columns, index details)
GRANT SELECT ON %Dictionary.PropertyDefinition TO <username>;
```

$$note
Without the first optional grant, VECTOR columns are cataloged as `VARCHAR` and each run logs one `IRIS-VECTOR-GRANT` hint. Without the second, the dialect reflects less and the optional Test Connection step `GetClassDictionary` fails. Nothing else is lost.

A table-level `REVOKE` does not override a schema-level `GRANT SELECT ON SCHEMA`: to hide one table, grant `SELECT` table by table instead.
$$

Executing the profiler workflow or data quality tests needs the same `SELECT` on the tables where they run.

## Connection Details

$$section
### Scheme $(id="scheme")
SQLAlchemy driver scheme. Only `iris`, the official InterSystems dialect, is supported. Keep the default.
$$

$$section
### Username $(id="username")
Username to connect to InterSystems IRIS. A login with `SELECT` on the target schemas is enough (see Requirements).
$$

$$section
### Auth Config $(id="authType")
Basic authentication is the only option: the username above and a password.
$$

$$section
### Password $(id="password")
Password of the IRIS login. It is stored as a secret.
$$

$$section
### Host Port $(id="hostPort")
Host and superserver port of the IRIS instance, as `hostname:port`, for example `localhost:1972`. Use the superserver port (1972 by default), not the web server port (52773).

If OpenMetadata runs in Docker and IRIS runs on your machine, use `host.docker.internal:1972`.
$$

$$section
### Namespace $(id="namespace")
The IRIS Namespace to connect to. The default is `USER`. One service connects to exactly one Namespace, and the Namespace becomes the Database name in OpenMetadata (`Service > Namespace > Schema > Table`). To ingest another Namespace, create another service.
$$

$$section
### SSL CA $(id="caCertificate")
The CA certificate that signed the IRIS server certificate, in PEM format. With it, the connector verifies the server's certificate chain **and** that the certificate is valid for the host in Host Port. Leave all three SSL fields empty to connect without TLS.

If the server requires TLS and these fields are empty, Test Connection fails with "Communication timed out", and a hint says so.
$$

$$section
### SSL Certificate $(id="sslCertificate")
The client certificate, in PEM format, for client authentication. It needs the SSL Key as well. With a certificate and key but no SSL CA, the connection is encrypted but the server is **not** authenticated.
$$

$$section
### SSL Key $(id="sslKey")
The private key of the client certificate, in PEM format. It needs the SSL Certificate as well.
$$

$$section
### Connection Options $(id="connectionOptions")
Additional options added to the connection URL. The official IRIS dialect ignores the URL query, so this field has no effect for IRIS. Use Connection Arguments.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Additional arguments passed to the InterSystems driver when it connects. The TLS fields above set `sslconfig` for you; do not set it here.
$$

$$section
### Default Database Filter Pattern $(id="databaseFilterPattern")
Regex to only include/exclude databases (here, the Namespace) that matches the pattern.
$$

$$section
### Default Schema Filter Pattern $(id="schemaFilterPattern")
Regex to only include/exclude schemas that matches the pattern. By default the system schemas are excluded: `^%`, `^INFORMATION_SCHEMA$` and `(?-i:^Ens(?:$|[A-Z_]))` (Ensemble's `Ens`, `Ens_…` and `EnsLib…`, but not a schema of yours such as `Ensure`). Remove an exclusion to ingest those schemas.
$$

$$section
### Default Table Filter Pattern $(id="tableFilterPattern")
Regex to only include/exclude tables that matches the pattern.
$$
