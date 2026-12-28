# Snowflake

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Snowflake-Konnektors.

## Requirements

Um die grundlegenden Metadaten zu erfassen, braucht der Snowflake-Benutzer die folgenden Berechtigungen:

- Berechtigung `USAGE` für das Warehouse
- Berechtigung `USAGE` für die Datenbank
- Berechtigung `USAGE` für das Schema
- Berechtigung `SELECT` für die Tabellen

```sql
-- Create New Role
CREATE ROLE NEW_ROLE;

-- Create New User
CREATE USER NEW_USER DEFAULT_ROLE=NEW_ROLE PASSWORD='PASSWORD';

-- Grant role to user
GRANT ROLE NEW_ROLE TO USER NEW_USER;

-- Grant USAGE Privilege on Warehouse to New Role
GRANT USAGE ON WAREHOUSE WAREHOUSE_NAME TO ROLE NEW_ROLE;

-- Grant USAGE Privilege on Database to New Role
GRANT USAGE ON DATABASE TEST_DB TO ROLE NEW_ROLE;

-- Grant USAGE Privilege on required Schemas to New Role
GRANT USAGE ON SCHEMA TEST_SCHEMA TO ROLE NEW_ROLE;

-- Grant SELECT Privilege on required tables & views to New Role
GRANT SELECT ON ALL TABLES IN SCHEMA TEST_SCHEMA TO ROLE NEW_ROLE;
GRANT SELECT ON ALL VIEWS IN SCHEMA TEST_SCHEMA TO ROLE NEW_ROLE;
```

### Usage & Lineage

Beim Verwendungs-Workflow ruft OpenMetadata die Abfrageprotokolle über eine Abfrage der Tabelle `snowflake.account_usage.query_history` ab. Dafür braucht der Snowflake-Benutzer die Rolle `ACCOUNTADMIN` oder eine Rolle, der IMPORTED PRIVILEGES auf die Datenbank `SNOWFLAKE` gewährt wurden.

```sql
-- Grant IMPORTED PRIVILEGES on all Schemas of SNOWFLAKE DB to New Role
GRANT IMPORTED PRIVILEGES ON ALL SCHEMAS IN DATABASE SNOWFLAKE TO ROLE NEW_ROLE;
```

Mehr zum Schema `account_usage` finden Sie <a href="https://docs.snowflake.com/en/sql-reference/account-usage" target="_blank">hier</a>.

### Tags

Wenn Tags erfasst werden, braucht der Benutzer zusätzlich die Berechtigung, `snowflake.account_usage.tag_references` abzufragen. Dafür braucht der Snowflake-Benutzer die Rolle `ACCOUNTADMIN` oder eine Rolle, der IMPORTED PRIVILEGES auf die Datenbank

```sql
-- Grant IMPORTED PRIVILEGES on all Schemas of SNOWFLAKE DB to New Role
GRANT IMPORTED PRIVILEGES ON ALL SCHEMAS IN DATABASE SNOWFLAKE TO ROLE NEW_ROLE;
```

Weitere Informationen zum Snowflake-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/snowflake" target="_blank">Dokumentation</a>.


### Profiler & Data Quality
Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Außerdem sollte der Benutzer die Informationen in `tables` für alle Objekte der Datenbank sehen dürfen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Snowflake. Der Benutzer sollte berechtigt sein, alle Metadaten in Snowflake zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Snowflake.
$$

$$section
### Account $(id="account")

Die Snowflake-Kontokennung (Account Identifier) identifiziert ein Snowflake-Konto eindeutig innerhalb Ihrer Organisation und im gesamten globalen Netz der Cloud-Plattformen und Cloud-Regionen, die Snowflake unterstützt.

Lautet die Snowflake-URL `https://xyz1234.us-east-1.gcp.snowflakecomputing.com`, dann ist das Konto `xyz1234.us-east-1.gcp`
$$

$$section
### Role $(id="role")

Sie können die Rolle des Benutzers angeben, mit der erfasst werden soll. Ist keine Rolle angegeben, werden die Standardrollen des Benutzers verwendet.
$$

$$section
### Database $(id="database")

Datenbank der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf eine einzige Datenbank beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Datenbanken zu durchsuchen.
$$

$$section
### Warehouse $(id="warehouse")

Für die Abfragen, die die Metadaten abrufen, ist ein Snowflake-Warehouse erforderlich. Geben Sie den Namen des Warehouse ein, auf dem diese Abfragen laufen sollen.
$$

$$section
### Query Tag $(id="queryTag")

Query Tag der Sitzung, um die Verwendung in Snowflake zu überwachen. Um ein Query Tag zu verwenden, braucht der Snowflake-Benutzer ausreichende Berechtigungen, die Sitzung zu ändern
$$

$$section
### Private Key $(id="privateKey")

Wenn Sie für den Benutzer die Authentifizierung per Schlüsselpaar eingerichtet haben, müssen Sie in diesem Feld den privaten Schlüssel des Benutzers angeben. Mehr zur Authentifizierung per Schlüsselpaar finden Sie in <a href="https://docs.snowflake.com/en/user-guide/key-pair-auth" target="_blank">dieser</a> Dokumentation.

Achten Sie außerdem darauf, den Schlüssel im richtigen Format anzugeben. Wenn Ihr privater Schlüssel so aussieht:

```
-----BEGIN ENCRYPTED PRIVATE KEY-----
MII..
MBQ...
CgU..
8Lt..
...
h+4=
-----END ENCRYPTED PRIVATE KEY-----
```

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der private Schlüssel, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN ENCRYPTED PRIVATE KEY-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END ENCRYPTED PRIVATE KEY-----\n
```
$$

$$section
### Snowflake Private Key Passphrase $(id="snowflakePrivatekeyPassphrase")

Wenn Sie für den Benutzer die Authentifizierung per verschlüsseltem Schlüsselpaar eingerichtet haben, müssen Sie in diesem Feld die Passphrase zum privaten Schlüssel angeben. Mehr zur Authentifizierung per Schlüsselpaar finden Sie in <a href="https://docs.snowflake.com/en/user-guide/key-pair-auth" target="_blank">dieser</a> Dokumentation.
$$

$$section
### Include Transient Tables $(id="includeTransientTables")

In Snowflake gibt es `TRANSIENT`-Tabellen, die bei der Erfassung standardmäßig ignoriert werden. Über eine Einstellung werden nur Transient-Tabellen extrahiert, temporäre Tabellen werden nicht unterstützt.
Aktivieren Sie diese Einstellung, um sie im Metadaten-Workflow zu erfassen.
$$

$$section
### Include Streams $(id="includeStreams")

In Snowflake gibt es Streams, die bei der Erfassung standardmäßig ignoriert werden.
Aktivieren Sie diese Einstellung, um sie im Metadaten-Workflow zu erfassen.
$$

$$section
### Client Session Keep Alive $(id="clientSessionKeepAlive")

Optionale Einstellung, die die Sitzung aktiv hält, falls der Erfassungsjob länger läuft.
$$

$$section
### Cost of Credit $(id="creditCost")

Mit diesem Wert werden die Gesamtkosten im Abschnitt „Teuerste Abfragen“ unter „Erkenntnisse“ berechnet, und zwar durch Multiplikation von:
`Credits Consumed by the Query × Cost of Credit`
$$

$$section
### System Metrics Batch Size $(id="systemMetricsBatchSize")

Anzahl der Tabellen, deren DML-Verlauf mit einer einzigen Abfrage aus `QUERY_HISTORY` gelesen wird, wenn der Profiler Systemmetriken berechnet (Einfügungen, Aktualisierungen und Löschungen). Werden zum Beispiel 1.000 Tabellen mit dem Standardwert `50` profiliert, gibt es 20 Scans statt 1.000.

Höhere Werte verringern die Zahl der Scans, solange der Verlauf eines Stapels in das gemeinsame Cache-Budget des Erfassungsprozesses passt. Überschreitet ein Stapel das Budget, werden seine Tabellen einzeln gescannt, ohne dass Metriken verloren gehen oder Verlaufsdaten auf die Festplatte geschrieben werden. Die Umgebungsvariable `OM_SNOWFLAKE_SYSTEM_METRICS_CACHE_MAX_BYTES` der Erfassung legt dieses Budget fest (Standard 33.554.432 Bytes, also 32 MiB; `0` schaltet das Caching der Stapel ab). Das Budget umfasst den zwischengespeicherten Verlauf der Stapel; der Verlauf und die fertigen Metriken einer einzelnen Tabelle können trotzdem zusätzlichen Speicher brauchen.
$$

$$section
### Snowflake Source Host $(id="snowflakeSourceHost")

Legen Sie den Snowflake-Hostnamen fest, aus dem die Quell-URLs der Entitäten gebildet werden. Die Quell-URLs werden von der Schaltfläche `View on Snowflake` verwendet (in der deutschen Oberfläche „In Snowflake anzeigen“), um eine Entität in Snowflake zu öffnen.

Der Standard-Host von Snowflake ist `app.snowflake.com`. Er muss nur geändert werden, wenn Sie PrivateLink oder einen anderen eigenen Host für Snowflake verwenden.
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