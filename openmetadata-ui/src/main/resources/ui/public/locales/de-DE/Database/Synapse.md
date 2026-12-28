# Synapse

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Synapse-Konnektors.

## Requirements

Stellen Sie sicher, dass die IP-Adresse der Erfassung in den Firewallregeln von Azure SQL freigegeben ist. Wie Sie Ihre IP-Adresse im Azure-Portal freigeben, lesen Sie in <a href="https://learn.microsoft.com/en-us/azure/azure-sql/database/firewall-configure?view=azuresql#use-the-azure-portal-to-manage-server-level-ip-firewall-rules" target="_blank">diesem</a> Dokument.

Damit die Metadaten von Tabellen und Ansichten abgerufen werden können, muss der Datenbankbenutzer von Synapse die Berechtigung `SELECT` erhalten.

```sql
-- Create a new user
-- More details <a href="https://learn.microsoft.com/en-us/sql/t-sql/statements/create-user-transact-sql?view=azure-sqldw-latest" target="_blank">https://learn.microsoft.com/en-us/sql/t-sql/statements/create-user-transact-sql?view=azure-sqldw-latest</a>
CREATE USER Mary WITH PASSWORD = '********';
-- Grant SELECT on table
GRANT SELECT TO Mary;
```

Weitere Informationen zum Azure-Synapse-Konnektor finden Sie in der <a href="https://docs.getcollate.io/connectors/database/synapse" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Synapse. Der Benutzer sollte berechtigt sein, die Metadaten zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Synapse.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Synapse-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `azure-synapse-service-name.database.windows.net:1433` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:3000` als Wert.
$$

$$section
### Database $(id="database")

Datenbank der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf eine einzige Datenbank beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Datenbanken zu durchsuchen.
$$

$$section
### Driver $(id="driver")

Für eine Verbindung zu Synapse muss der ODBC-Treiber installiert sein. Geben Sie den Namen des ODBC-Treibers in diesem Feld an.

Den ODBC-Treiber können Sie <a href="https://learn.microsoft.com/en-us/sql/connect/odbc/download-odbc-driver-for-sql-server?view=azure-sqldw-latest" target="_blank">hier</a> herunterladen.

Bei Docker- oder Kubernetes-Installationen ist der Treiber in der Version `ODBC Driver 18 for SQL Server` bereits enthalten.

$$

**Authentication Mode**:

$$section
### Authentication $(id="authentication")
   - Der Parameter `authentication` legt fest, wie Sie sich bei der Verbindung zu Synapse über ODBC (Open Database Connectivity) authentifizieren.
   - Wenn Sie **"Active Directory Password"** wählen, müssen Sie das Passwort Ihres Azure-Active-Directory-Kontos angeben.
   - Wählen Sie stattdessen **"Active Directory Integrated"**, verwendet die Verbindung die Anmeldedaten des aktuell angemeldeten Benutzers. Dieser Modus sorgt für sichere und reibungslose Verbindungen zu Synapse.
$$

$$section
### Encrypt $(id="encrypt")
   - Die Einstellung `encrypt` in der Verbindungszeichenfolge betrifft die Verschlüsselung der Daten bei der Kommunikation mit Synapse.
   - Ist sie aktiviert, werden die Daten zwischen Ihrer Anwendung und der Datenbank verschlüsselt übertragen. Das erhöht die Sicherheit.
$$

$$section

### Trust Server Certificate $(id="trustServerCertificate"):
   - Die Option `trustServerCertificate` betrifft ebenfalls die Sicherheit.
   - Ist sie auf true gesetzt, vertraut Ihre Anwendung dem SSL-Zertifikat des Servers ohne Prüfung. Verwenden Sie das mit Vorsicht, denn damit wird die Prüfung des Zertifikats umgangen.
$$

$$section
### Connection Timeout $(id="connectionTimeout"):
   - Der Parameter `connectionTimeout` gibt an, wie lange (in Sekunden) Ihre Anwendung höchstens wartet, während sie versucht, eine Verbindung zu Synapse aufzubauen.
   - Kommt die Verbindung in dieser Zeit nicht zustande, wird ein Fehler ausgelöst.
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")
Wenn aktiviert, erfasst der Workflow alle Datenbanken im Cluster. Wenn nicht aktiviert, erfasst der Workflow nur Tabellen aus der oben angegebenen Datenbank.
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
### Default Stored Procedure Filter Pattern $(id="storedProcedureFilterPattern")
Regulärer Ausdruck, um nur gespeicherte Prozeduren einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$