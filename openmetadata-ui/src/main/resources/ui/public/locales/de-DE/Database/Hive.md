# Hive
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Hive-Konnektors. Die vollständige Dokumentation zu Hive finden Sie <a href="https://docs.open-metadata.org/connectors/database/hive" target="_blank">hier</a>.

## Requirements
Um Metadaten zu extrahieren, muss der Benutzer der Verbindung in der Datenbank bzw. dem Schema, aus dem die Metadaten extrahiert werden sollen, die Operationen `SELECT`, `SHOW` und `DESCRIBE` ausführen dürfen.

### Profiler & Data Quality
Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum Hive-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/hive" target="_blank">Dokumentation</a>.

## Verbindungsdaten des Hive-Servers

$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Wenn Sie bei dieser Einstellung unsicher sind, können Sie den Standardwert verwenden. OpenMetadata unterstützt sowohl `Hive` als auch `Impala`.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Hive. Der Benutzer sollte die im Abschnitt oben beschriebenen Berechtigungen haben.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu Hive.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Hive-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `myhivehost:10000` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:10000` als Wert.
$$
$$section
### Authentication Mode $(id="auth")
Der Parameter auth legt die Authentifizierungsmethode für die Verbindung zum Hive-Server fest. Mögliche Werte sind `LDAP`, `NONE`, `CUSTOM` oder `KERBEROS`. Für die Kerberos-Authentifizierung setzen Sie auth auf `KERBEROS`. Für eine benutzerdefinierte Authentifizierung setzen Sie auth auf `CUSTOM` und geben im Parameter `authOptions` weitere Optionen an.
$$

$$section
### Kerberos Service Name $(id="kerberosServiceName")
Dieser Parameter gibt den Kerberos-Dienstnamen für die Authentifizierung an. Geben Sie ihn nur bei Kerberos-Authentifizierung an. Der Standardwert ist `hive`.
$$

$$section
### Database Schema $(id="databaseSchema")
Schema der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf ein einziges Schema beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Schemata zu durchsuchen.
$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei Hive gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Auth Options $(id="authOptions")
Authentifizierungsoptionen, die an den Hive-Konnektor übergeben werden. Die Optionen basieren auf SQLAlchemy.
$$

### Connection Options
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden. Der Parameter connectionOptions hängt von der verwendeten Verbindungsmethode ab.

### Connection Arguments
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.

## Verbindungsdaten für den Postgres-Metastore von Hive

### Username

Benutzername für die Verbindung zu Postgres. Der Benutzer sollte berechtigt sein, alle Metadaten in Postgres zu lesen.

$$section
### Auth Config $(id="authType")
Es gibt zwei Arten der Authentifizierung:
- Basic Auth.
- IAM based Auth.
- Azure Based Auth.

Sie können sich bei der Postgres-Instanz mit `Basic Authentication` anmelden, also mit einem Passwort, **oder** mit `IAM based Authentication` für AWS-Dienste **oder** mit `Azure Based Authentication` für Azure-Dienste.
$$

## Basic Auth

$$section
### Password $(id="password")

Passwort für die Verbindung zu Postgres/MySQL.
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

### Host and Port

Dieser Parameter gibt Host und Port der Postgres-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:5432` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:5432` als Wert.

### Database

Postgres-Datenbank, mit der zuerst verbunden wird. Wenn Sie alle Datenbanken erfassen möchten, setzen Sie `ingestAllDatabases` auf true.

### SSL Mode

SSL-Modus für die Verbindung zur Postgres-Datenbank, z. B. `prefer`, `verify-ca`, `allow` usw.

$$note
Wenn Sie `IAM auth` verwenden, wählen Sie `allow` (empfohlen) oder eine andere Option, die zu Ihrem Anwendungsfall passt.
$$

$$section
### Classification Name $(id="classificationName")

Standardmäßig werden die Postgres-Richtlinien-Tags in OpenMetadata unter dem Namen `PostgresPolicyTags` klassifiziert. Sie können für diese Tags aber einen eigenen Klassifizierungsnamen festlegen. Sobald Sie Postgres-Daten erfasst haben, erscheint der eigene Klassifizierungsname in der Liste der Klassifizierungen auf der Seite „Tags“.
$$

### Ingest All Databases

Wenn aktiviert, erfasst der Workflow alle Datenbanken im Cluster. Wenn nicht aktiviert, erfasst der Workflow nur Tabellen aus der oben angegebenen Datenbank.


## Verbindungsdaten für den MySQL-Metastore von Hive

$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Wenn Sie bei dieser Einstellung unsicher sind, können Sie den Standardwert verwenden.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu MySQL. Damit Metadaten extrahiert werden können, sollte dieser Benutzer Zugriff auf das `INFORMATION_SCHEMA` haben. Andere Workflows können andere Berechtigungen erfordern, mehr dazu im Abschnitt oben.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der MySQL-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:3306` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:3306` als Wert.
$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei MySQL gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Database Schema $(id="databaseSchema")
Dieser Parameter ist optional. Ist er gesetzt, werden nur die Metadaten einer einzigen Datenbank gelesen (der in diesem Feld angegebenen). Bleibt er leer, durchsucht OpenMetadata alle Datenbanken.
$$


$$section
### SSL CA $(id="sslCA")
Geben Sie den Pfad zur SSL-CA-Datei an. Die Datei muss lokal im Erfassungsprozess liegen.
$$

$$section
### SSL Certificate $(id="sslCert")
Geben Sie den Pfad zur Datei mit dem SSL-Client-Zertifikat an (`ssl_cert`)
$$

$$section
### SSL Key $(id="sslKey")
Geben Sie den Pfad zur SSL-Schlüsseldatei an (`ssl_key`)
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden. Wenn Sie zum Beispiel SSL-Verschlüsselung verwenden, setzen Sie den Parameter auf {'ssl_cert': '/path/to/ca/cert'}.
Stellen Sie sicher, dass der Server auf das Zertifikat zugreifen kann. Wenn Sie OpenMetadata mit Docker oder Kubernetes betreiben, aktualisieren Sie das CA-Zertifikat im OpenMetadata-Server.
$$