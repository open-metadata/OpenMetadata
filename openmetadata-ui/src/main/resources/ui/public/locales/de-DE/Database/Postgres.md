# Postgres

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des PostgreSQL-Konnektors.

## Requirements

$$note
Wir unterstützen nur die offiziell unterstützten Postgres-Versionen. Die Liste der Versionen finden Sie <a href="https://www.postgresql.org/support/versioning/" target="_blank">hier</a>.
$$

### Metadatenextraktion

OpenMetadata extrahiert die Metadaten aus PostgreSQL aus zwei Hauptquellen:

#### PostgreSQL-Systemkataloge (`pg_*`)

Der Konnektor nutzt vor allem die Systemkatalog-Tabellen und -Ansichten von PostgreSQL, um Metadaten zu extrahieren. Dazu gehören:
- `pg_class` – Informationen zu Tabellen, Ansichten und anderen Relationen
- `pg_namespace` – Informationen zu Schemata
- `pg_attribute` – Informationen zu Spalten
- `pg_description` – Kommentare zu Datenbankobjekten
- `pg_constraint` – Informationen zu Einschränkungen (Constraints)
- `pg_database` – Informationen zu Datenbanken
- `pg_tables` – Eigentümerschaft und Metadaten von Tabellen
- `pg_partitioned_table` – Informationen zur Partitionierung
- `pg_policy` – Richtlinien für die Sicherheit auf Zeilenebene
- `pg_sequence` – Informationen zu Sequenzen
- `pg_attrdef` – Standardwerte von Spalten
- `pg_proc` – Gespeicherte Prozeduren und Funktionen
- `pg_user` – Informationen zu Benutzern
- `pg_stat_statements` – Abfragestatistiken (für Verwendung und Lineage)

**Für die meisten dieser Systemkataloge sind keine besonderen Berechtigungen nötig**, da jeder verbundene Benutzer sie standardmäßig lesen kann. **Ausnahme**: `pg_stat_statements` erfordert die Rolle `pg_read_all_stats` (siehe Abschnitt [Verwendung und Lineage](#verwendung-und-lineage) weiter unten).

#### INFORMATION_SCHEMA-Ansichten

Der Konnektor greift außerdem auf die Ansichten `information_schema.tables` und `information_schema.columns` zu. In PostgreSQL filtern die `INFORMATION_SCHEMA`-Ansichten die Ergebnisse automatisch, sodass nur Objekte erscheinen, für die der aktuelle Benutzer Berechtigungen hat.

**Wichtig**: Damit die Metadaten vollständig extrahiert werden, muss Ihr OpenMetadata-Benutzer passende Berechtigungen für die Schemata und Objekte haben, die erkannt werden sollen. Für `INFORMATION_SCHEMA` selbst ist kein ausdrückliches `GRANT` nötig. Der Benutzer braucht aber die Berechtigung `USAGE` für die Schemata, um die Objekte darin zu sehen:

```sql
-- Grant USAGE on schemas to allow metadata extraction
GRANT USAGE ON SCHEMA your_schema TO your_user;

-- For multiple schemas, repeat for each schema you want to discover
GRANT USAGE ON SCHEMA schema1, schema2, schema3 TO your_user;
```

Wenn Sie Metadaten bestimmter Tabellen extrahieren möchten, ohne weitreichenden Zugriff zu gewähren, können Sie `SELECT` für einzelne Tabellen gewähren. Für die reine Metadatenextraktion reicht aber in der Regel `USAGE` auf dem Schema.

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

```sql
-- Grant SELECT for profiling and data quality tests
GRANT SELECT ON ALL TABLES IN SCHEMA your_schema TO your_user;
```

### Verwendung und Lineage

Informationen zu Lineage und Verwendung ermitteln wir aus der Tabelle `pg_stat_statements`. Mehr dazu finden Sie in der offiziellen <a href="https://www.postgresql.org/docs/current/pgstatstatements.html#id-1.11.7.39.6" target="_blank">Dokumentation</a>.

Ein weiterer wichtiger Punkt wird in dieser <a href="https://stackoverflow.com/questions/50803147/what-is-the-timeframe-for-pg-stat-statements" target="_blank">Frage</a> auf Stack Overflow erklärt.

Zusammengefasst:
- `pg_stat_statements` enthält keine Zeitangaben.
- Die Tabelle zeigt alle Abfragen seit dem letzten Zurücksetzen (mit `pg_stat_statements_reset()`).

Beim Extrahieren von Verwendungs- und Lineage-Daten spielt die Dauer des Abfrageprotokolls deshalb keine Rolle, nur das Abfragelimit.

**Gewähren Sie Ihrem Benutzer für Verwendung und Lineage die Berechtigung `pg_read_all_stats`:**

```sql
GRANT pg_read_all_stats TO your_user;
```

### Übersicht der erforderlichen Berechtigungen

Hier ein vollständiges Beispiel, wie Sie einen Benutzer für OpenMetadata einrichten:

```sql
-- Create user
CREATE USER openmetadata_user WITH PASSWORD 'your_password';

-- Grant connection to database
GRANT CONNECT ON DATABASE your_database TO openmetadata_user;

-- Grant USAGE on schemas for metadata extraction
-- Repeat for each schema you want OpenMetadata to discover
GRANT USAGE ON SCHEMA schema1, schema2, schema3 TO openmetadata_user;

-- For profiling and data quality (optional, only if needed)
-- Repeat for each schema where you want to run profiling/tests
GRANT SELECT ON ALL TABLES IN SCHEMA schema1 TO openmetadata_user;
GRANT SELECT ON ALL TABLES IN SCHEMA schema2 TO openmetadata_user;

-- For usage and lineage extraction (optional, only if needed)
GRANT pg_read_all_stats TO openmetadata_user;
```

Weitere Informationen zum Postgres-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/postgres" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Connection Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Postgres. Der Benutzer sollte berechtigt sein, alle Metadaten in Postgres zu lesen.
$$


$$section
### Auth Config $(id="authType")
Es gibt drei Arten der Authentifizierung:
- Basic Auth.
- IAM based Auth.
- Azure Based Auth.

Sie können sich bei der Postgres-Instanz mit `Basic Authentication` anmelden, also mit einem Passwort, **oder** mit `IAM based Authentication` für AWS-Dienste **oder** mit `Azure Based Authentication` für Azure-Dienste.
$$

## Basic Auth
$$section
### Password $(id="password")

Passwort für die Verbindung zu Postgres.
$$

## IAM Auth Config

$$section
### AWS Access Key ID $(id="awsAccessKeyId")

Wenn Sie mit AWS arbeiten, geben Sie Ihre AWS-Sicherheitsanmeldedaten an. Damit weisen Sie nach, wer Sie sind und ob Sie auf die angeforderten Ressourcen zugreifen dürfen. AWS authentifiziert und autorisiert Ihre Anfragen anhand dieser Anmeldedaten (<a href="https://docs.aws.amazon.com/IAM/latest/UserGuide/security-creds.html" target="_blank">Dokumentation</a>).

Zugriffsschlüssel bestehen aus zwei Teilen:
1. einer Zugriffsschlüssel-ID (zum Beispiel `AKIAIOSFODNN7EXAMPLE`),
2. und einem geheimen Zugriffsschlüssel (zum Beispiel `wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY`).

Um Ihre Anfragen zu authentifizieren, müssen Sie die Zugriffsschlüssel-ID und den geheimen Zugriffsschlüssel immer zusammen verwenden.

Weitere Informationen zur Verwaltung Ihrer Zugriffsschlüssel finden Sie <a href="https://docs.aws.amazon.com/IAM/latest/UserGuide/id_credentials_access-keys.html" target="_blank">hier</a>.
$$

$$section
### AWS Secret Access Key $(id="awsSecretAccessKey")

Geheimer Zugriffsschlüssel (zum Beispiel `wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY`).
$$

$$section
### AWS Region $(id="awsRegion")

Jede AWS-Region ist ein eigenes geografisches Gebiet, in dem AWS Rechenzentren bündelt (<a href="https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.RegionsAndAvailabilityZones.html" target="_blank">Dokumentation</a>).

Da AWS Instanzen in mehreren Regionen haben kann, müssen wir wissen, zu welcher Region der Dienst gehört, den Sie erreichen möchten.

Die AWS-Region ist der einzige Pflichtparameter beim Konfigurieren einer Verbindung. Bei programmatischen Verbindungen zu den Diensten gibt es verschiedene Wege, die übrigen AWS-Einstellungen zu ermitteln und zu verwenden. Weitere Informationen zum Konfigurieren Ihrer Anmeldedaten finden Sie <a href="https://boto3.amazonaws.com/v1/documentation/api/latest/guide/credentials.html#configuring-credentials" target="_blank">hier</a>.
$$

$$section
### AWS Session Token $(id="awsSessionToken")

Wenn Sie temporäre Anmeldedaten für den Zugriff auf Ihre Dienste verwenden, geben Sie die AWS Access Key ID und den AWS Secret Access Key an. Dazu gehört dann auch ein AWS Session Token.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/IAM/latest/UserGuide/id_credentials_temp_use-resources.html" target="_blank">Using temporary credentials with AWS resources</a>.
$$

$$section
### Endpoint URL $(id="endPointURL")

Für eine programmatische Verbindung zu einem AWS-Dienst verwenden Sie einen Endpunkt. Ein *Endpunkt* ist die URL des Einstiegspunkts eines AWS-Webdienstes. Die AWS SDKs und die AWS Command Line Interface (AWS CLI) verwenden automatisch den Standardendpunkt jedes Dienstes in einer AWS-Region. Sie können aber einen anderen Endpunkt für Ihre API-Anfragen angeben.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/general/latest/gr/rande.html" target="_blank">AWS service endpoints</a>.
$$

$$section
### Profile Name $(id="profileName")

Ein benanntes Profil ist eine Sammlung von Einstellungen und Anmeldedaten, die Sie auf einen AWS-CLI-Befehl anwenden können. Wenn Sie beim Ausführen eines Befehls ein Profil angeben, werden dessen Einstellungen und Anmeldedaten verwendet. In den Konfigurations- und Anmeldedatendateien können mehrere benannte Profile gespeichert sein.

Füllen Sie dieses Feld aus, wenn Sie ein anderes Profil als `default` verwenden möchten.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/cli/latest/userguide/cli-configure-profiles.html" target="_blank">Named profiles for the AWS CLI</a>.
$$

$$section
### Assume Role ARN $(id="assumeRoleArn")

`AssumeRole` verwenden Sie in der Regel innerhalb Ihres Kontos oder für kontoübergreifenden Zugriff. In diesem Feld geben Sie den `ARN` (Amazon Resource Name) der Richtlinie des anderen Kontos an.

Ein Benutzer, der auf eine Rolle in einem anderen Konto zugreifen möchte, braucht außerdem Berechtigungen, die der Administrator dieses Kontos delegiert hat. Der Administrator muss eine Richtlinie zuweisen, die dem Benutzer erlaubt, `AssumeRole` für den `ARN` der Rolle im anderen Konto aufzurufen.

Dieses Feld ist erforderlich, wenn Sie `AssumeRole` verwenden möchten.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html" target="_blank">AssumeRole</a>.
$$

$$section
### Assume Role Session Name $(id="assumeRoleSessionName")

Eine Kennung für die Sitzung der übernommenen Rolle. Mit diesem Sitzungsnamen unterscheiden Sie Sitzungen eindeutig, wenn dieselbe Rolle von verschiedenen Prinzipalen oder aus verschiedenen Gründen übernommen wird.

Standardmäßig verwenden wir den Namen `OpenMetadataSession`.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html#:~:text=An%20identifier%20for%20the%20assumed%20role%20session." target="_blank">Role Session Name</a>.
$$

$$section
### Assume Role Source Identity $(id="assumeRoleSourceIdentity")

Die Quellidentität, die der Prinzipal angibt, der die Operation `AssumeRole` aufruft. Anhand der Quellidentität in den AWS-CloudTrail-Protokollen können Sie feststellen, wer mit einer Rolle Aktionen ausgeführt hat.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html#:~:text=Required%3A%20No-,SourceIdentity,-The%20source%20identity" target="_blank">Source Identity</a>.
$$

$$section
### Bucket Name $(id="bucketName")

Ein Bucket-Name in einem Data Lake ist eine eindeutige Kennung, mit der Datenobjekte organisiert und gespeichert werden.

Er ähnelt einem Ordnernamen, wird aber für Objektspeicher statt für Dateispeicher verwendet.
$$

$$section
### Prefix $(id="prefix")

Das Präfix einer Datenquelle ist der erste Teil des Datenpfads, der die Quelle oder den Ursprung der Daten kennzeichnet.

Es dient dazu, Daten im Container zu organisieren und zu kategorisieren, und hilft Benutzern, die benötigten Daten schnell zu finden.
$$

## Azure Auth Config

$$section
### Client ID $(id="clientId")

Eine eindeutige Kennung für das Dienstkonto. Sie finden sie als Wert des Schlüssels `client_id` in der Schlüsseldatei des Dienstkontos.
$$

$$section
### Client Secret $(id="clientSecret")
So erhalten Sie das Client-Geheimnis:

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für diese Verbindung verwenden.
4. Wählen Sie unter `Manage` den Eintrag `Certificates & secrets` aus.
5. Wählen Sie unter `Client secrets` den Eintrag `New client secret` aus.
6. Geben Sie im Pop-up-Fenster `Add a client secret` eine Beschreibung für das Anwendungsgeheimnis ein. Legen Sie fest, wann es ablaufen soll, und wählen Sie `Add` aus.
7. Kopieren Sie im Abschnitt `Client secrets` die Zeichenfolge in der Spalte `Value` des neu erstellten Anwendungsgeheimnisses.

$$

$$section
### Tenant ID $(id="tenantId")

So erhalten Sie die Mandanten-ID:

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für Power BI verwenden.
4. Kopieren Sie im Abschnitt `Overview` die `Directory (tenant) ID`.
$$

$$section
### Storage Account Name $(id="accountName")

Kontoname Ihres Speicherkontos.
$$

$$section
### Key Vault Name $(id="vaultName")

Name des Key Vault.
$$

$$section
### Scopes $(id="scopes")

Damit OM die Trino-Auth-APIs über Ihre Azure-AD-App nutzen kann, müssen Sie den Scope hinzufügen:
1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für Trino verwenden.
4. Kopieren Sie im Abschnitt `Expose an API` den `Application ID URI`.
5. Stellen Sie sicher, dass der URI auf `/.default` endet. Falls nicht, können Sie die Endung manuell anhängen.
$$

$$section
### Host and Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Postgres-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:5432` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:5432` als Wert.
$$

$$section
### Database $(id="database")

Postgres-Datenbank, mit der zuerst verbunden wird. Wenn Sie alle Datenbanken erfassen möchten, setzen Sie `ingestAllDatabases` auf true.
$$

$$section
### SSL Mode $(id="sslMode")

SSL-Modus für die Verbindung zur Postgres-Datenbank, z. B. `prefer`, `verify-ca`, `allow` usw.
$$
$$note
Wenn Sie `IAM auth` verwenden, wählen Sie `allow` (empfohlen) oder eine andere Option, die zu Ihrem Anwendungsfall passt.
$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung (`sslrootcert`).
$$
$$note
Postgres benötigt nur das CA-Zertifikat.
$$
$$section
### Classification Name $(id="classificationName")

Standardmäßig werden die Postgres-Richtlinien-Tags in OpenMetadata unter dem Namen `PostgresPolicyTags` klassifiziert. Sie können für diese Tags aber einen eigenen Klassifizierungsnamen festlegen. Sobald Sie Postgres-Daten erfasst haben, erscheint der eigene Klassifizierungsname in der Liste der Klassifizierungen auf der Seite „Tags“.
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")

Wenn aktiviert, erfasst der Workflow alle Datenbanken im Cluster. Wenn nicht aktiviert, erfasst der Workflow nur Tabellen aus der oben angegebenen Datenbank.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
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
### Query Statement Source $(id="queryStatementSource")

Vollständig qualifizierter Name der Ansicht oder Tabelle für die Abfrageprotokolle. Ohne Angabe wird `pg_stat_statements` verwendet.

Damit können Sie eine eigene Ansicht konfigurieren (z. B. `my_schema.custom_pg_stat_statements`), wenn der direkte Zugriff auf `pg_stat_statements` eingeschränkt ist. Das ist hilfreich in Umgebungen, deren Sicherheitsrichtlinien verlangen, dass der Inhalt von `pg_stat_statements` über eine eigene Ansicht bereitgestellt wird, statt direkten Zugriff zu gewähren.

Die eigene Ansicht muss dieselben Spalten wie `pg_stat_statements` haben (`query`, `dbid`, `userid` und je nach Postgres-Version `total_exec_time` oder `total_time`).
$$


$$section
### Default Stored Procedure Filter Pattern $(id="storedProcedureFilterPattern")
Regulärer Ausdruck, um nur gespeicherte Prozeduren einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$
