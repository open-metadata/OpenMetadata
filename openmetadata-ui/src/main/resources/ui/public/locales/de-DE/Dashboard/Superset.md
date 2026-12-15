# Superset

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Superset-Konnektors.

## Requirements

Die Metadaten von Superset lassen sich entweder über die API auslesen (das funktioniert nur bei Instanzen ohne SSO) oder direkt aus der Datenbank von Superset (MySQL oder Postgres).

Weitere Informationen zum Superset-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/superset" target="_blank">Dokumentation</a>.

## Superset-Verbindungsdaten

Für das Abrufen der Metadaten aus Superset gibt es drei Authentifizierungsmethoden:
- API connection
- MySQL Connection
- Postgres Connection

$$section
### Host Port $(id="hostPort")

Der Parameter `Host and Post` gilt für alle drei Authentifizierungsmethoden und gibt Host und Port der Superset-Instanz an. Geben Sie ihn als Zeichenfolge im Format `http://hostname:port` oder `https://hostname:port` an. 

Sie können diesen Parameter zum Beispiel auf `https://org.superset.com:8088` setzen.

--------
$$

$$section
## Superset API Connection $(id="connection")

Die Superset-API-Verbindung ist die Standardmethode. Dabei werden die Metadaten über die <a href="https://superset.apache.org/docs/api/" target="_blank">Superset APIs</a> abgerufen. 

$$

$$note

Über die APIs unterstützt Superset nur Basic- oder LDAP-Authentifizierung. Ist auf Ihrer Superset-Instanz SSO aktiviert, funktioniert diese Methode daher nicht. Wählen Sie dann MySQL Connection oder Postgres Connection, um die Metadaten direkt aus der Datenbank hinter Superset abzurufen.

$$

$$section
### Provider $(id="provider")

Wählen Sie als Authentifizierungsanbieter für den Superset-Dienst `db` (Standard) oder `ldap`. Der Parameter wird intern für die Verbindung zur REST API von Superset verwendet.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Superset, z. B. `user@organization.com`. Der Benutzer braucht Zugriff auf die betreffenden Dashboards und Diagramme in Superset, damit die Metadaten abgerufen werden können.
$$

$$section
### Password $(id="password")

Passwort des Benutzerkontos für die Verbindung zu Superset.
$$

$$section
### Verify SSL $(id="verifySSL")

Prüfung des SSL-Zertifikats durch den Client. Wenn Sie sie aktivieren, konfigurieren Sie auch die SSLConfig.
Mögliche Werte:
- `validate`: Das Zertifikat wird mit dem öffentlichen Zertifikat geprüft (empfohlen).
- `ignore`: Die Zertifikatsprüfung wird übersprungen (für Produktivumgebungen nicht empfohlen).
- `no-ssl`: Keine SSL-Prüfung.
$$

$$section
### SSL Config $(id="sslConfig")

SSL-Konfiguration des Clients, falls die Verbindung zu einem Host mit aktiviertem SSL geht.
$$

### Certificate Path

Pfad zum CA-Zertifikat auf der Instanz, auf der die Erfassung läuft, z. B. `/path/to/public.cert`.
Wird verwendet, wenn Verify SSL auf `validate` steht.

--------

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
