# Microsoft Fabric

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für Microsoft Fabric. Der Konnektor unterstützt Datenbanken in Microsoft Fabric Warehouse und Lakehouse.

## Requirements

### Dienstprinzipal (Anwendung) einrichten

OpenMetadata verbindet sich mit Microsoft Fabric über die Authentifizierung per Dienstprinzipal. So richten Sie die Authentifizierung ein:

1. **Azure-AD-Anwendung registrieren:**
   - Melden Sie sich beim <a href="https://portal.azure.com" target="_blank">Azure Portal</a> an
   - Öffnen Sie `Azure Active Directory` > `App registrations` > `New registration`
   - Geben Sie einen Namen für Ihre Anwendung an und klicken Sie auf `Register`
   - Kopieren Sie die `Application (client) ID` und die `Directory (tenant) ID` für später

2. **Anmeldeinformation für die Anwendung anlegen**, entweder ein Client-Geheimnis oder ein Zertifikat:
   - **Client-Geheimnis:** Öffnen Sie in Ihrer registrierten App `Certificates & secrets` > `Client secrets` > `New client secret`, wählen Sie eine Gültigkeitsdauer, klicken Sie auf `Add` und kopieren Sie den **Wert** des Geheimnisses (nicht die Secret ID). Der Wert wird nur einmal angezeigt.
   - **Zertifikat:** Öffnen Sie `Certificates & secrets` > `Certificates` > `Upload certificate` und laden Sie das öffentliche Zertifikat hoch (`.cer`, `.crt` oder `.pem`). Bewahren Sie den privaten Schlüssel auf. Er wird in der Verbindung eingetragen und nie zu Microsoft Entra ID hochgeladen. Ein Zertifikat vermeidet langlebige gemeinsame Geheimnisse: Der private Schlüssel bleibt auf dem Ingestion-Runner, der nur eine mit diesem Schlüssel signierte Assertion und das öffentliche Zertifikat sendet.

3. **Berechtigungen für den Fabric-Arbeitsbereich vergeben:**
   - Öffnen Sie Ihren Fabric-Arbeitsbereich in <a href="https://app.fabric.microsoft.com" target="_blank">Microsoft Fabric</a>
   - Öffnen Sie `Workspace settings` > `Manage access`
   - Klicken Sie auf `Add people or groups`
   - Suchen Sie nach dem Namen Ihrer registrierten Anwendung
   - Weisen Sie die passende Rolle zu:
     - **Admin** - Vollzugriff einschließlich der Extraktion der Metadaten
     - **Member** - Lese- und Schreibzugriff
     - **Contributor** - Lesezugriff (Minimum für die Extraktion der Metadaten)
     - **Viewer** - Nur-Lese-Zugriff

4. **Dienstprinzipale in Fabric zulassen:**
   - Ein Fabric-Administrator muss `Service principals can call Fabric public APIs` unter `Tenant settings` > `Developer settings` aktivieren, für die gesamte Organisation oder für eine Sicherheitsgruppe, die die Anwendung enthält.
   - Für die Anwendung sind weder API-Berechtigungen noch eine Administratorzustimmung nötig. Der Konnektor fordert ein Zugriffstoken für den SQL-Endpunkt an (`https://database.windows.net/.default`) und erneuert es, bevor es abläuft.

### Datenbankberechtigungen

Der Dienstprinzipal braucht mindestens **Leseberechtigungen** für:
- Tabellen und Ansichten im Warehouse (für die Extraktion der Metadaten)
- Tabellen im Lakehouse (für die Extraktion der Metadaten)
- Systemansichten in der Datenbank (für Schemainformationen)

### Profiler & Data Quality

Für Profiler-Workflows oder Datenqualitätstests braucht der Dienstprinzipal die Berechtigung `SELECT` für:
- alle Tabellen und Ansichten, auf denen das Profiling läuft
- Systemansichten zum Auslesen der Metadaten

Weitere Informationen:
- <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">Einrichtung des Profiler-Workflows</a>
- <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">Datenqualitätstests</a>

Weitere Informationen zum Konnektor für Microsoft Fabric finden Sie in der <a href="https://docs.getcollate.io/connectors/database/microsoftfabric" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")
SQLAlchemy-Treiberschema für Microsoft Fabric. Verwenden Sie `mssql+pyodbc` für Verbindungen zu einem Warehouse.
$$

$$section
### Host Port $(id="hostPort")
Der Verbindungsstring des SQL-Endpunkts Ihres Microsoft Fabric Warehouse oder Lakehouse.

Format: `<warehouse-name>.datawarehouse.fabric.microsoft.com` oder `<lakehouse-name>.dfs.fabric.microsoft.com`

So finden Sie ihn:
1. Öffnen Sie Ihr Warehouse oder Lakehouse in <a href="https://app.fabric.microsoft.com" target="_blank">Microsoft Fabric</a>
2. Klicken Sie auf die Option `SQL connection string` oder `SQL endpoint`
3. Kopieren Sie den Hostnamen (ohne Port)

Beispiel: `mywarehouse.datawarehouse.fabric.microsoft.com`
$$

$$section
### Database $(id="database")
Der Name der Datenbank in Ihrem Microsoft Fabric Warehouse oder Lakehouse.

Bei Warehouses ist das in der Regel der Name des Warehouse
Bei Lakehouses ist das der Name des Lakehouse
$$

$$section
### Driver $(id="driver")
ODBC-Treiber für die Verbindung. Standardwert ist `ODBC Driver 18 for SQL Server`.

Der Treiber muss auf dem Rechner installiert sein, auf dem die Erfassung läuft:
- **Linux:** `apt-get install msodbcsql18` oder `yum install msodbcsql18`
- **Windows:** Download bei <a href="https://docs.microsoft.com/en-us/sql/connect/odbc/download-odbc-driver-for-sql-server" target="_blank">Microsoft</a>
- **macOS:** `brew install microsoft/mssql-release/msodbcsql18`
$$

$$section
### Client ID $(id="clientId")
Application (Client) ID der Anwendung in Azure Active Directory.

So erhalten Sie sie:
1. Melden Sie sich beim <a href="https://portal.azure.com" target="_blank">Azure Portal</a> an
2. Öffnen Sie `Azure Active Directory` > `App registrations`
3. Wählen Sie Ihre registrierte Anwendung aus
4. Kopieren Sie die `Application (client) ID`
$$

$$section
### Tenant ID $(id="tenantId")
Tenant ID in Azure Active Directory.

So erhalten Sie sie:
1. Melden Sie sich beim <a href="https://portal.azure.com" target="_blank">Azure Portal</a> an
2. Öffnen Sie `Azure Active Directory` > `App registrations`
3. Wählen Sie Ihre registrierte Anwendung aus
4. Kopieren Sie auf der Seite „Overview“ die `Directory (tenant) ID`
$$

$$section
### Authentication Type $(id="authType")
Anmeldeinformation, mit der der Dienstprinzipal Zugriffstokens von Microsoft Entra ID für den SQL-Endpunkt von Fabric bezieht.

- **Client Secret**: ein Client-Geheimnis der Anwendung.
- **Certificate**: ein X.509-Zertifikat, das bei der Anwendung registriert ist, mit seinem privaten Schlüssel.
$$

$$section
### Client Secret $(id="clientSecret")
Client-Geheimnis der Anwendung.

So erhalten Sie es:
1. Öffnen Sie in Ihrer registrierten App `Certificates & secrets` > `Client secrets`
2. Klicken Sie auf `New client secret`
3. Kopieren Sie den **Value** (nicht die Secret ID)
4. **Wichtig:** Dieser Wert wird nur einmal angezeigt, speichern Sie ihn sofort
$$

$$section
### Certificate $(id="certificate")
PEM-kodiertes X.509-Zertifikat, das auf der Seite `Certificates & secrets` > `Certificates` der Anwendung hochgeladen ist. Die PEM-Datei kann nach dem Zertifikat auch die Kette der ausstellenden Zertifikate enthalten.

Das Zertifikat muss in seinem Gültigkeitszeitraum liegen. Der Verbindungstest meldet ein abgelaufenes oder noch nicht gültiges Zertifikat, ein Zertifikat, das nicht zum privaten Schlüssel passt, und ein Zertifikat, das nicht bei der Anwendung registriert ist.

So erstellen Sie ein selbstsigniertes Zertifikat und seinen privaten Schlüssel:
```
openssl req -x509 -newkey rsa:2048 -sha256 -days 365 -keyout private-key.pem -out certificate.pem -subj "/CN=fabric-ingestion"
```

So extrahieren Sie das Zertifikat aus einer `.pfx`- oder `.p12`-Datei:
```
openssl pkcs12 -in certificate.pfx -clcerts -nokeys -out certificate.pem
```
$$

$$section
### Private Key $(id="privateKey")
PEM-kodierter privater Schlüssel des Zertifikats, als PKCS#8 (`BEGIN PRIVATE KEY` oder `BEGIN ENCRYPTED PRIVATE KEY`) oder PKCS#1 (`BEGIN RSA PRIVATE KEY`). Eine einzelne PEM-Datei, die privaten Schlüssel und Zertifikat enthält, kann in beiden Feldern angegeben werden.

So extrahieren Sie den privaten Schlüssel aus einer `.pfx`- oder `.p12`-Datei, geschützt durch eine neue Passphrase, die in `Private Key Passphrase` eingetragen wird:
```
openssl pkcs12 -in certificate.pfx -nocerts -out private-key.pem
```
$$

$$section
### Private Key Passphrase $(id="privateKeyPassphrase")
Passphrase eines verschlüsselten privaten Schlüssels. Lassen Sie das Feld leer, wenn der private Schlüssel nicht verschlüsselt ist.
$$

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.

Übliche Optionen:
```
{
  "Encrypt": "yes",
  "TrustServerCertificate": "no"
}
```
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.

Beispiel:
```
{
  "ssl": {"ssl-mode": "require"}
}
```
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")
Ist die Option aktiviert, erfasst OpenMetadata die Metadaten aller Datenbanken im Fabric-Arbeitsbereich. Ist sie deaktiviert, wird nur die Datenbank aus dem Feld `Database` erfasst.
$$

$$section
### Database Filter Pattern $(id="databaseFilterPattern")
Regulärer Ausdruck, um nur Datenbanken einzuschließen oder auszuschließen, die dem Muster entsprechen.

Beispiele:
- Nur bestimmte Datenbanken einschließen: `^(sales|marketing)$`
- Systemdatenbanken ausschließen: `^(?!system_).*`
$$

$$section
### Schema Filter Pattern $(id="schemaFilterPattern")
Regulärer Ausdruck, um nur Schemata einzuschließen oder auszuschließen, die dem Muster entsprechen.

Beispiele:
- Nur das Schema dbo einschließen: `^dbo$`
- Staging-Schemata ausschließen: `^(?!staging_).*`
$$

$$section
### Table Filter Pattern $(id="tableFilterPattern")
Regulärer Ausdruck, um nur Tabellen einzuschließen oder auszuschließen, die dem Muster entsprechen.

Beispiele:
- Nur Faktentabellen einschließen: `^fact_.*`
- Temporäre Tabellen ausschließen: `^(?!tmp_).*`
$$

