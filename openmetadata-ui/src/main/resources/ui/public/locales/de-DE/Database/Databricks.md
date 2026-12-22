# Databricks

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Databricks-Konnektors. Die vollständige Dokumentation zu Databricks finden Sie <a href="https://docs.open-metadata.org/connectors/database/databricks" target="_blank">hier</a>.

## Requirements

Mehr zu den Verbindungsdaten für Databricks (`hostPort`,`token`, `http_path`) finden Sie in dieser <a href="https://docs.open-metadata.org/connectors/database/databricks/troubleshooting" target="_blank">Dokumentation</a>.

$$note
Unterstützt wird die Databricks Runtime ab Version 9.
$$

### Grundlegende Metadaten extrahieren

Um grundlegende Metadaten (Kataloge, Schemata, Tabellen, Ansichten) aus Databricks zu extrahieren, braucht der Benutzer oder Dienstprinzipal die folgenden Berechtigungen in Unity Catalog:

```sql
-- Grant USE CATALOG on catalog
GRANT USE CATALOG ON CATALOG <catalog_name> TO '<user_or_service_principal>';

-- Grant USE SCHEMA on schemas
GRANT USE SCHEMA ON SCHEMA <schema_name> TO '<user_or_service_principal>';

-- Grant SELECT on tables and views
GRANT SELECT ON TABLE <table_name> TO '<user_or_service_principal>';
```

### Ansichtsdefinitionen (optional)

Um Ansichtsdefinitionen aus `INFORMATION_SCHEMA.VIEWS` zu extrahieren, stellen Sie sicher, dass der Benutzer SELECT-Berechtigungen hat:

```sql
-- Grant SELECT on INFORMATION_SCHEMA.VIEWS
GRANT SELECT ON VIEW information_schema.views TO '<user_or_service_principal>';
```

### Unity-Catalog-Tags (optional)

Um Tags auf verschiedenen Ebenen (Katalog, Schema, Tabelle, Spalte) zu extrahieren, braucht der Benutzer SELECT-Berechtigungen auf die Tag-Tabellen im Information Schema von Unity Catalog:

```sql
-- For catalog-level tags
GRANT SELECT ON TABLE system.information_schema.catalog_tags TO '<user_or_service_principal>';

-- For schema-level tags
GRANT SELECT ON TABLE system.information_schema.schema_tags TO '<user_or_service_principal>';

-- For table-level tags
GRANT SELECT ON TABLE system.information_schema.table_tags TO '<user_or_service_principal>';

-- For column-level tags
GRANT SELECT ON TABLE system.information_schema.column_tags TO '<user_or_service_principal>';
```

$$note
Die Extraktion von Tags wird erst ab Databricks-Version 13.3 unterstützt.
$$

### Lineage extrahieren (optional)

Um Lineage auf Tabellen- und Spaltenebene aus den Systemtabellen von Unity Catalog zu extrahieren, braucht der Benutzer Zugriff auf das Schema `system.access`:

```sql
-- For table lineage
GRANT SELECT ON TABLE system.access.table_lineage TO '<user_or_service_principal>';

-- For column lineage
GRANT SELECT ON TABLE system.access.column_lineage TO '<user_or_service_principal>';
```

$$note
Der Zugriff auf die Tabellen in `system.access` ist standardmäßig eingeschränkt. Diese Berechtigungen muss ein **Kontoadministrator** in der Kontokonsole von Databricks vergeben. Administratoren eines Arbeitsbereichs können keinen Zugriff auf Systemtabellen gewähren.
$$

### Usage & Lineage aus dem Abfrageverlauf

$$note
Für Verwendungs- und Lineage-Daten aus dem Abfrageverlauf brauchen Sie ein **Databricks-Premium-Konto**, weil diese Informationen über die History API Ihres SQL Warehouse abgerufen werden.
$$

Der Benutzer oder Dienstprinzipal braucht passende Berechtigungen für den Zugriff auf die SQL History API:

- **Zugriff auf das SQL Warehouse**: Der Benutzer braucht für das SQL Warehouse mindestens die Berechtigungsstufe **CAN USE** (vergeben über die Databricks-Oberfläche, die API oder Terraform, nicht über SQL-GRANT-Befehle)
- **Zugriff auf den Abfrageverlauf**: Berechtigung, den Abfrageverlauf über den Endpunkt `/api/2.0/sql/history/queries` abzurufen
- **API-Authentifizierung**: gültiges Authentifizierungstoken (Personal Access Token) oder OAuth-Anmeldedaten mit aktiviertem API-Zugriff

$$note
Berechtigungen für SQL Warehouses vergeben Sie über die Databricks-Oberfläche („SQL Warehouses → Permissions“), die REST API oder Infrastructure-as-Code-Werkzeuge. Über SQL-GRANT-Anweisungen lassen sie sich nicht vergeben.
$$


### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum Databricks-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/databricks" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Wenn Sie bei dieser Einstellung unsicher sind, können Sie den Standardwert verwenden.
$$

$$section
### Host Port $(id="hostPort")
Dieser Parameter gibt Host und Port der Databricks-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `adb-xyz.azuredatabricks.net:443` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:3000` als Wert.
$$

$$section
### Authentication Type $(id="authType")
Wählen Sie die Authentifizierungsmethode für die Verbindung zu Ihrem Databricks-Arbeitsbereich.

- **Personal Access Token**: Ein erzeugtes Personal Access Token für die Authentifizierung beim Databricks-Arbeitsbereich.

- **Databricks OAuth**: OAuth2-Authentifizierung von Maschine zu Maschine über einen Dienstprinzipal.

- **Azure AD Setup**: Speziell für Azure-Databricks-Arbeitsbereiche, die Azure Active Directory für die Identitätsverwaltung nutzen. Authentifiziert sich über einen Azure-Dienstprinzipal in Azure AD.
$$

$$section
### Token $(id="token")
Personal Access Token (PAT) für die Authentifizierung beim Databricks-Arbeitsbereich.
(z. B. `dapi1234567890abcdef`)
$$

$$section
### Client ID $(id="clientId")
Die Application ID Ihres Databricks-Dienstprinzipals für die OAuth2-Authentifizierung.
(z. B. `12345678-1234-1234-1234-123456789abc`)
$$

$$section
### Client Secret $(id="clientSecret")
OAuth-Secret des Databricks-Dienstprinzipals.
$$

$$section
### Azure Client ID $(id="azureClientId")
„Application (client) ID“ der Anwendung in Azure Active Directory für die Authentifizierung bei Azure Databricks.
(z. B. `a1b2c3d4-e5f6-7890-abcd-ef1234567890`)
$$

$$section
### Azure Client Secret $(id="azureClientSecret")
Geheimer Schlüssel der Azure-AD-Anwendung.
$$

$$section
### Azure Tenant ID $(id="azureTenantId")
Die Mandanten-ID Ihres Azure Active Directory.
(z. B. `98765432-dcba-4321-abcd-1234567890ab`)
$$

$$section
### HTTP Path $(id="httpPath")
URL der Compute-Ressourcen in Databricks, z. B. `/sql/1.0/warehouses/xyz123`.
$$

$$section
### Catalog $(id="catalog")
Katalog der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf einen einzigen Katalog beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Kataloge zu durchsuchen. Beispiel: `hive_metastore`
$$

$$section
### Database Schema $(id="databaseSchema")
Schema der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf ein einziges Schema beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Schemata zu durchsuchen.
$$

$$section
### Connection Timeout $(id="connectionTimeout")
Die maximale Zeit in Sekunden, die auf eine erfolgreiche Verbindung zur Datenquelle gewartet wird. Dauert der Verbindungsversuch länger, wird ein Fehler zurückgegeben.

Wenn die Verbindung fehlschlägt, weil Ihr Cluster nicht genug Zeit zum Starten hatte, erhöhen Sie diesen Wert.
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
### Query History Table $(id="queryHistoryTable")
Name der Tabelle, aus der der Abfrageverlauf gelesen wird.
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
