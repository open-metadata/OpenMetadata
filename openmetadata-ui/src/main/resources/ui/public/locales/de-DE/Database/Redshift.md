# Redshift
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Redshift-Konnektors. Die vollständige Dokumentation zu Redshift finden Sie <a href="https://docs.open-metadata.org/connectors/database/redshift" target="_blank">hier</a>.

## Requirements

Der Redshift-Benutzer braucht die Berechtigung `SELECT` für `SVV_TABLE_INFO`, um die Metadaten von Tabellen und Ansichten abzurufen.

```sql
-- Create a new user
-- More details <a href="https://docs.aws.amazon.com/redshift/latest/dg/r_CREATE_USER.html" target="_blank">https://docs.aws.amazon.com/redshift/latest/dg/r_CREATE_USER.html</a>
CREATE USER test_user with PASSWORD 'password';

-- Grant SELECT on table
GRANT SELECT ON TABLE svv_table_info to test_user;
```

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Außerdem sollte der Benutzer die Informationen in `SVV_TABLE_INFO` für alle Objekte der Datenbank sehen dürfen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Informationen zum Profiling der **Systemmetriken** finden Sie <a href="https://docs.open-metadata.org/latest/how-to-guides/data-quality-observability/profiler/metrics#redshift" target="_blank">hier</a>.

### Usage & Lineage

Für die Workflows zu Verwendung und Lineage braucht der Benutzer die Berechtigung `SELECT` für:
- die Ansichten `SVV_TABLE_INFO`, `STL_QUERY`, `STL_QUERYTEXT`, `STL_SCAN` und `SVL_STORED_PROC_CALL` bei einem bereitgestellten Cluster (Provisioned)
- `SYS_QUERY_HISTORY`, `SYS_QUERY_TEXT`, `SYS_QUERY_DETAIL` und `SYS_PROCEDURE_CALL` bei einer Serverless-Instanz.
Mehr zum Verwendungs-Workflow finden Sie <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage" target="_blank">hier</a>, zum Lineage-Workflow <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/lineage" target="_blank">hier</a>.

Weitere Informationen zum Redshift-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/redshift" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Wenn Sie bei dieser Einstellung unsicher sind, können Sie den Standardwert verwenden.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Redshift. Damit Metadaten extrahiert werden können, sollte dieser Benutzer Zugriff auf `SVV_TABLE_INFO` haben. Andere Workflows können andere Berechtigungen erfordern, mehr dazu im Abschnitt oben.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu Redshift.
$$

$$section
### Host Port $(id="hostPort")
Dieser Parameter gibt Host und Port der Redshift-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:5439` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:5439` als Wert.
$$

$$section
### Cluster Identifier $(id="clusterIdentifier")
Kennung des Redshift-Clusters. Wird nur bei IAM-Authentifizierung mit bereitgestellten Clustern (Provisioned) verwendet.

Bei Standard-Hostnamen von Redshift (`cluster-id.xxxxx.region.redshift.amazonaws.com`) wird die Kennung aus dem ersten DNS-Label des Hosts abgeleitet, das Feld kann dann leer bleiben. Bei Hostnamen von PrivateLink- bzw. VPC-Endpunkten (`vpce-xxx.vpce-svc-yyy.region.vpce.amazonaws.com`) und eigenen DNS-Namen ist das erste Label nicht die Cluster-Kennung. Die IAM-Authentifizierung ruft dann `GetClusterCredentials` mit einer falschen Kennung auf und scheitert, je nach Zuschnitt der IAM-Richtlinie, mit `AccessDenied` oder `ClusterNotFound`. Tragen Sie hier die echte Cluster-Kennung ein, dann wird sie nicht mehr aus dem Host abgeleitet.

Den Wert finden Sie in der AWS-Konsole unter **Amazon Redshift > Clusters** als „Cluster identifier“ (z. B. `analytics-prod`) oder über `aws redshift describe-clusters --query 'Clusters[].ClusterIdentifier'`. Der IAM-Principal braucht die Berechtigung `redshift:GetClusterCredentials` auf die ARNs `dbuser` und `dbname` dieses Clusters.

Schließt Workgroup Name aus: Verwenden Sie Cluster Identifier für bereitgestellte Cluster, Workgroup Name für Redshift Serverless.
$$

$$section
### Workgroup Name $(id="workgroupName")
Name der Arbeitsgruppe (Workgroup) in Redshift Serverless. Wird nur bei IAM-Authentifizierung mit Redshift Serverless verwendet.

Bei Standard-Hostnamen von Serverless (`workgroup.account-id.region.redshift-serverless.amazonaws.com`) wird die Arbeitsgruppe aus dem ersten DNS-Label des Hosts abgeleitet, das Feld kann dann leer bleiben. Bei Hostnamen von PrivateLink- bzw. VPC-Endpunkten (`vpce-...`) und eigenen DNS-Namen scheitert die Ableitung, und die Verbindung wird zusätzlich fälschlich als bereitgestellter Cluster erkannt, weil Serverless am Muster des Hostnamens erkannt wird. Ist das Feld gesetzt, stimmt die Arbeitsgruppe, und es wird die Credential-API von Serverless (`GetCredentials`) verwendet.

Den Wert finden Sie in der AWS-Konsole unter **Amazon Redshift > Redshift Serverless > Workgroups** (z. B. `default-workgroup`) oder über `aws redshift-serverless list-workgroups --query 'workgroups[].workgroupName'`. Der IAM-Principal braucht die Berechtigung `redshift-serverless:GetCredentials` für die Arbeitsgruppe.

Schließt Cluster Identifier aus: Verwenden Sie Workgroup Name für Redshift Serverless, Cluster Identifier für bereitgestellte Cluster.
$$

$$section
### Database $(id="database")

Redshift-Datenbank, mit der zuerst verbunden wird. Wenn Sie alle Datenbanken erfassen möchten, setzen Sie `ingestAllDatabases` auf true. Der Wert sollte als Zeichenfolge im Format `hostname:port` angegeben werden, z. B. `localhost:5439`, `host.docker.internal:5439`
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")
Wenn aktiviert, erfasst der Workflow alle Datenbanken im Cluster. Wenn nicht aktiviert, erfasst der Workflow nur Tabellen aus der oben angegebenen Datenbank.
$$

$$section
### SSL Mode $(id="sslMode")
SSL-Modus für die Verbindung zur Redshift-Datenbank, z. B. `prefer`, `verify-ca` usw.
$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung (`sslrootcert`).
$$
$$note
Redshift benötigt nur das CA-Zertifikat.
$$
$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Default Database Filter Pattern $(id="databaseFilterPattern")

Regulärer Ausdruck, um nur Datenbanken einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$

$$section
### Default Schema Filter Pattern $(id="schemaFilterPattern")

Regulärer Ausdruck, um nur Schemata einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$

$$section
### Default Table Filter Pattern $(id="tableFilterPattern")

Regulärer Ausdruck, um nur Tabellen einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$


$$section
### Default Stored Procedure Filter Pattern $(id="storedProcedureFilterPattern")
Regulärer Ausdruck, um nur gespeicherte Prozeduren einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$