# Alation

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Alation-Konnektors.

## Requirements

Erstellen Sie ein API-Zugriffstoken nach der offiziellen Dokumentation, die Sie <a href="https://developer.alation.com/dev/docs/authentication-into-alation-apis#create-an-api-access-token" target="_blank">hier</a> finden

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")

Host und Port des Alation-Dienstes.
$$

$$section
### Authentication Type $(id="authType")

Folgende Authentifizierungsarten werden unterstützt:

1. Basic Authentication: Aus den Zugangsdaten des Benutzers wird das Zugriffstoken erzeugt, das für die Authentifizierung an den Alation-APIs nötig ist.
- username: Benutzername des Benutzers.
- password: Passwort des Benutzers.

2. Access Token Authentication: Ein Zugriffstoken, das Sie mit den <a href="https://developer.alation.com/dev/docs/authentication-into-alation-apis#create-via-ui" target="_blank">hier</a> beschriebenen Schritten erstellt haben, können Sie direkt eintragen. Es wird unmittelbar für die Authentifizierung an den Alation-APIs verwendet
- accessToken: erzeugtes Zugriffstoken
$$

## Verbindungsdaten der Alation-Backend-Datenbank
Einige Metadaten liefern die Alation-APIs nicht. Diese Metadaten werden direkt aus der Backend-Datenbank von Alation gelesen, indem die Tabellen direkt abgefragt werden.
Diese Konfiguration ist optional. Fehlt sie, werden die primären Metadaten trotzdem erfasst.
Folgende Metadaten werden aus der Alation-Datenbank gelesen:
`1. User and Group Relationships`

Wählen Sie je nach Datenbank die Postgres- oder die MySQL-Verbindung:
## Postgres Connection 

Postgres Connection können Sie verwenden, wenn SSO aktiviert ist und Superset eine Postgres-Datenbank nutzt.

### Connection Scheme

Schema-Optionen des SQLAlchemy-Treibers.


### Username

Benutzername für die Verbindung zu Postgres. 


$$note

Stellen Sie sicher, dass der Benutzer die Berechtigung SELECT für die Tabellen `dashboards`, `tables` und `slices` im Superset-Schema hat.

$$

$$section
### Auth Config $(id="authType")
Es gibt zwei Arten der Authentifizierung:
- Basic Auth.
- IAM based Auth.

Sie können sich bei der Postgres-Instanz mit `Basic Authentication` anmelden, also mit einem Passwort, **oder** mit `IAM based Authentication` für AWS-Dienste.
$$

## Basic Auth

### Password

Passwort für die Verbindung zu Postgres.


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

### Host and Port

Host und Port des Postgres-Dienstes.

Beispiel: `localhost:5432`

$$section
### Database $(id="database")

Postgres-Datenbank, mit der zuerst verbunden wird. Wenn Sie alle Datenbanken erfassen möchten, setzen Sie `ingestAllDatabases` auf true.
$$

### SSL Mode

SSL-Modus für die Verbindung zur Postgres-Datenbank.

$$section
### Classification Name $(id="classificationName")

Standardmäßig werden die Postgres-Richtlinien-Tags in OpenMetadata unter dem Namen `PostgresPolicyTags` klassifiziert. Sie können für diese Tags aber einen eigenen Klassifizierungsnamen festlegen. Sobald Sie Postgres-Daten erfasst haben, erscheint der eigene Klassifizierungsname in der Liste der Klassifizierungen auf der Seite „Tags“.
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")

Wenn aktiviert, erfasst der Workflow alle Datenbanken im Cluster. Wenn nicht aktiviert, erfasst der Workflow nur Tabellen aus der oben angegebenen Datenbank.
$$

$$section
### SSL Mode $(id="sslMode")

SSL-Modus für die Verbindung zur Postgres-Datenbank, z. B. `prefer`, `verify-ca`, `allow` usw.
$$
$$note
Wenn Sie `IAM auth` verwenden, wählen Sie `allow` (empfohlen) oder eine andere Option, die zu Ihrem Anwendungsfall passt.
$$


### SSL CA 
Das CA-Zertifikat für die SSL-Validierung (`sslrootcert`).

$$note
Postgres benötigt nur das CA-Zertifikat.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
--------

## Mysql Connection 

Mysql Connection können Sie verwenden, wenn SSO aktiviert ist und Superset eine MySQL-Datenbank nutzt.

### Scheme
Schema-Optionen des SQLAlchemy-Treibers.

### Username
Benutzername für die Verbindung zu MySQL.

$$note

Stellen Sie sicher, dass der Benutzer die Berechtigung SELECT für die Tabellen `dashboards`, `tables` und `slices` im Superset-Schema hat.

$$

### Password
Passwort für die Verbindung zu MySQL.

### Host Port
Host und Port des MySQL-Dienstes, als Zeichenfolge im Format `hostname:port`.

**Beispiel**: `localhost:3306`, `host.docker.internal:3306`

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
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung (`ssl_ca`)
$$

$$section
### SSL Certificate $(id="sslCertificate")
Das SSL-Zertifikat für die Client-Authentifizierung (`ssl_cert`)
$$

$$section
### SSL Key $(id="sslKey")
Der private Schlüssel zum SSL-Zertifikat (`ssl_key`)
$$

### Connection Options
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.

### Connection Arguments
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.


$$section
### Project Name $(id="projectName")

Projektname, unter dem das refreshToken erstellt wird. Der Name ist frei wählbar.
$$


$$section
### Pagination Limit $(id="paginationLimit")

Paginierungslimit für die Paginierung der Alation-APIs
$$

$$section
### Include Undeployed Datasources $(id="includeUndeployedDatasources")

Legt fest, ob nicht bereitgestellte Datenquellen bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `false`.
$$

$$section
### Include Hidden Datasources $(id="includeHiddenDatasources")

Legt fest, ob ausgeblendete Datenquellen bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `false`.
$$

$$section
### Ingest Datasources $(id="ingestDatasources")

Legt fest, ob Datenbanken, Schemas und Tabellen bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `true`.
$$

$$section
### Ingest Users And Groups $(id="ingestUsersAndGroups")

Legt fest, ob Benutzer und Gruppen bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `true`.
$$

$$section
### Ingest Domains $(id="ingestDomains")

Legt fest, ob Domänen und Subdomänen bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `true`.
$$

$$section
### Ingest KnowledgeArticles $(id="ingestKnowledgeArticles")

Legt fest, ob Wissensartikel bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `true`.
$$

$$section
### Ingest Dashboards $(id="ingestDashboards")

Legt fest, ob BI-Quellen und Dashboards bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `true`.
$$

$$section
### Alation Tag Classification Name $(id="alationTagClassificationName")

Legt fest, ob ausgeblendete Datenquellen bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `false`.
$$

$$section
### Ingest Datasources $(id="ingestDatasources")

Legt fest, ob ausgeblendete Datenquellen bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `false`.
$$

$$section
### Ingest Datasources $(id="ingestDatasources")

Legt fest, ob ausgeblendete Datenquellen bei der Erfassung einbezogen werden. Standardmäßig steht der Wert auf `false`.
$$


$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.

Die folgenden Argumente sind für die gemeinsame Verwendung gedacht und gelten speziell für die DataSource-APIs von Alation:
- skip: Dieser Parameter bestimmt, wie viele Datensätze am Anfang des Datenbestands übersprungen werden. Mit 0, wie in diesem Fall, wird kein Datensatz übersprungen. Mit 10 werden die ersten 10 Datensätze übersprungen.

- limit: Dieses Argument legt die Höchstzahl der zurückgegebenen Datensätze fest. Hier steht es auf 10, es werden also nur die ersten 10 Datensätze zurückgegeben.

Für eine inkrementelle Erfassung verwenden Sie diese Argumente zusammen. Gibt es in Alation zum Beispiel insgesamt 30 Datenquellen, kann die Erfassung so eingerichtet werden, dass sie dreimal läuft und jedes Mal 10 Datenquellen erfasst. 
- 1. Ausführung: {"skip": 0, "limit": 10}
- 2. Ausführung: {"skip": 10, "limit": 10}
- 3. Ausführung: {"skip": 20, "limit": 10}

$$
