# MSSQL

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des MSSQL-Konnektors.

## Requirements

Der Benutzer braucht die Berechtigung `SELECT`, um die Metadaten von Tabellen und Ansichten abzurufen.

```sql
-- Create a new user
-- More details https://learn.microsoft.com/en-us/sql/t-sql/statements/create-user-transact-sql?view=sql-server-ver16
CREATE USER Mary WITH PASSWORD = '********';
-- Grant SELECT on table
GRANT SELECT TO Mary;
```

### Profiler & Data Quality
Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

### Usage & Lineage
Für die Workflows zu Verwendung und Lineage braucht der Benutzer die Berechtigung `SELECT` auf die Tabellen. Mehr zum Verwendungs-Workflow finden Sie <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage" target="_blank">hier</a>, zum Lineage-Workflow <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/lineage" target="_blank">hier</a>.

### Remote-Verbindung

#### 1. SQL Server läuft

Stellen Sie sicher, dass der SQL Server, mit dem Sie sich verbinden möchten, läuft.

#### 2. Remote-Verbindungen in MSSMS (Microsoft SQL Server Management Studio) zulassen

Mit diesem Schritt nimmt der SQL Server Anfragen für Remote-Verbindungen an.

![remote-connection](/locales/doc-images/Database/Mssql/remote-connection.png)

#### 3. Windows-Firewall konfigurieren

Wenn Sie SQL Server unter Windows betreiben, müssen Sie die Firewall auf dem Rechner, auf dem SQL Server läuft, so konfigurieren, dass sie den Zugriff erlaubt.

1. Wählen Sie im Startmenü `Run` aus, geben Sie `WF.msc` ein und wählen Sie `OK` aus.
2. Klicken Sie in `Windows Firewall with Advanced Security` im linken Bereich mit der rechten Maustaste auf `Inbound Rules` und wählen Sie dann im Aktionsbereich `New Rule` aus.
3. Wählen Sie im Dialogfeld `Rule Type` die Option `Port` aus und dann `Next`.
4. Wählen Sie im Dialogfeld `Protocol and Ports` die Option `TCP` aus. Wählen Sie „Specific local ports“ aus und geben Sie die Portnummer der Instanz der Datenbank-Engine ein, etwa 1433 für die Standardinstanz. Wählen Sie `Next` aus.
5. Wählen Sie im Dialogfeld `Action` die Option `Allow` für die Verbindung aus und dann „Next“.
6. Wählen Sie im Dialogfeld `Profile` alle Profile aus, die die Netzwerkumgebung des Rechners beschreiben, wenn Sie sich mit der Datenbank-Engine verbinden möchten, und wählen Sie dann `Next` aus.
7. Geben Sie im Dialogfeld `Name` einen Namen und eine Beschreibung für diese Regel ein und wählen Sie `Finish` aus.

Eine ausführliche Anleitung finden Sie unter diesem <a href="https://docs.microsoft.com/en-us/sql/database-engine/configure-windows/configure-a-windows-firewall-for-database-engine-access?view=sql-server-ver15" target="_blank">Link</a>.

Weitere Informationen zum MSSQL-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/mssql" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")
Je nachdem, wie Sie Daten aus MSSQL abrufen möchten, stehen drei Schemata zur Auswahl:
- **mssql+pytds**: Leistungsfähige Open-Source-Bibliothek für die Verbindung zu Microsoft SQL Server.
- **mssql+pyodbc**: Plattformübergreifende Python-Bibliothek, die sich über ODBC mit Microsoft SQL Server verbindet.
- **mssql+pymssql**: Python-Bibliothek, die sich über FreeTDS mit Microsoft SQL Server verbindet und Massendatenübertragung sowie Zeitlimits für Abfragen unterstützt.

Wenn Sie sich aus einer Linux-Docker-Installation mit Windows-Authentifizierung verbinden, verwenden Sie bitte `mssql+pymssql`.

$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu MSSQL. Der Benutzer sollte berechtigt sein, alle Metadaten in MSSQL zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu MSSQL.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der MSSQL-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:1433` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:1433` als Wert.
$$

$$section
### Database $(id="database")

MSSQL-Datenbank, mit der zuerst verbunden wird. Wenn Sie alle Datenbanken erfassen möchten, setzen Sie `ingestAllDatabases` auf true.
$$

$$section
### Driver $(id="driver")

Für eine Verbindung zu MSSQL über das Schema **pyodbc** muss der ODBC-Treiber installiert sein. Geben Sie den Namen des ODBC-Treibers in diesem Feld an.

Den ODBC-Treiber können Sie <a href="https://learn.microsoft.com/en-us/sql/connect/odbc/download-odbc-driver-for-sql-server?view=sql-server-ver16" target="_blank">hier</a> herunterladen.

Bei Docker- oder Kubernetes-Installationen ist der Treiber in der Version `ODBC Driver 18 for SQL Server` bereits enthalten.
$$

$$section
### Encrypt Connection $(id="encrypt")

Fordert für die MSSQL-Verbindung eine SSL/TLS-Verschlüsselung an. Die Treiber können das unterschiedlich weit durchsetzen, deshalb hängt die Wirkung dieser Einstellung vom Verbindungsschema ab:

**Wichtig:**
- **mssql+pyodbc**: wird direkt umgesetzt (`Encrypt=yes`), mit oder ohne Zertifikat.
- **mssql+pytds**: Der Treiber aktiviert TLS nur, wenn unter SSL Configuration ein CA-Zertifikat angegeben ist. Ist diese Option aktiviert, aber kein CA-Zertifikat angegeben, bleibt die Verbindung **unverschlüsselt**, und eine Warnung wird protokolliert.
- **mssql+pymssql**: Der Treiber nimmt keine TLS-Einstellungen an. Ob verschlüsselt wird, legt die FreeTDS-Konfiguration fest (`encryption = require` in `freetds.conf`). Diese Einstellung wirkt dann nicht, und eine Warnung wird protokolliert.
- Kann zusammen mit der Option Trust Server Certificate konfiguriert werden
- Standardwert ist `false`
$$

$$section
### Trust Server Certificate $(id="trustServerCertificate")

Dem Serverzertifikat ohne Prüfung vertrauen.

**Wichtig:**
- **mssql+pyodbc**: überspringt die Zertifikatsprüfung vollständig (`TrustServerCertificate=yes`).
- **mssql+pytds**: Der Treiber prüft die Zertifikatskette immer gegen das CA-Zertifikat, das Sie angeben. Diese Einstellung lässt nur die Prüfung des *Hostnamens* weg, für ein Zertifikat, das auf einen anderen Namen als den konfigurierten Host ausgestellt ist.
- Kann mit der Option Encrypt Connection kombiniert werden
- Standardwert ist `false`
$$

$$section
### SSL Configuration $(id="sslConfig")

Konfiguration der SSL/TLS-Zertifikate für die Client-Authentifizierung. Geben Sie das CA-Zertifikat für die gegenseitige TLS-Authentifizierung an.

**Wichtig:**
- Für die zertifikatsbasierte Authentifizierung mit dem Schema **pytds** geben Sie in der SSL Configuration den Dateipfad des CA-Zertifikats an
- Bei **pytds** schaltet erst das CA-Zertifikat die Verschlüsselung überhaupt ein. Ohne Zertifikat verbindet sich der Treiber unverschlüsselt
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")
Wenn aktiviert, erfasst der Workflow alle Datenbanken im Cluster. Wenn nicht aktiviert, erfasst der Workflow nur Tabellen aus der oben angegebenen Datenbank.
$$

$$section
### Query History Table $(id="queryHistoryTable")
Tabelle oder Ansicht, aus der der Abfrageverlauf für Lineage und Verwendung gelesen wird, statt aus dem Query Store oder den Plan-Cache-DMVs. Sie muss die Spalten `database_name`, `query_text`, `start_time`, `end_time`, `duration`, `schema_name`, `query_type`, `user_name` und `aborted` bereitstellen.
$$


$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Geben Sie zusätzliche Verbindungsargumente an, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an MSSQL übergeben werden. Die Angaben müssen als Schlüssel-Wert-Paare eingetragen werden.

Für eine Verbindung zu MSSQL über das Schema **pyodbc** sind die Verbindungsargumente Encrypt: No und TrustServerCertificate: Yes erforderlich. Sie können beides auch über die entsprechenden Felder konfigurieren.

Wenn Sie das Verbindungsschema pytds mit einem CA-Zertifikat verwenden, dessen Name nicht zum Host passt, aktivieren Sie Trust Server Certificate. Die Option setzt `validate_host: false` für Sie.

Abfragen sind standardmäßig auf ein Zeitlimit von 12 Stunden begrenzt, damit ein Lesevorgang, der nie zurückkehrt, einen Workflow nicht unbegrenzt blockiert. Der Standardwert ist bewusst großzügig, weil dieselbe Verbindung auch für Profiling und Datenqualität genutzt wird, deren eigenes Standardbudget 12 Stunden pro Tabelle beträgt. Für ein engeres Limit setzen Sie in den Verbindungsargumenten `timeout` (in Sekunden). Bei **pytds** und **pymssql** begrenzt dieser Wert die Abfrage selbst, bei **pyodbc** begrenzt derselbe Wert sowohl die Anmeldung als auch jede Abfrage.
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
