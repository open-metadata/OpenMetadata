# Airflow

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Airflow-Konnektors.

## Requirements

Es gibt verschiedene Ansätze, Metadaten aus Airflow zu extrahieren:
1. **Airflow Connector**: den wir in diesem Abschnitt konfigurieren. Er braucht Zugriff auf die zugrunde liegende Datenbank.
2. **Airflow Lineage Backend**: lässt sich in Ihrer Airflow-Instanz konfigurieren. Mehr zum Lineage Backend finden Sie <a href="https://docs.open-metadata.org/connectors/pipeline/airflow/lineage-backend" target="_blank">hier</a>.
3. **Airflow Lineage Operator**: sendet Metadaten direkt aus Ihren Airflow-DAGs. Mehr zum Lineage Operator finden Sie <a href="https://docs.open-metadata.org/connectors/pipeline/airflow/lineage-operator" target="_blank">hier</a>.

In der Oberfläche von OpenMetadata steht Ihnen Ansatz 1 zur Verfügung.

Weitere Informationen zum Airflow-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/airflow" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

URI für die Verwaltung des Pipeline-Dienstes. Geben Sie sie als URI-String im Format `scheme://hostname:port` an, z. B. `http://localhost:8080` oder `http://host.docker.internal:8080`.

$$

$$section
### Number Of Status $(id="numberOfStatus")

Anzahl der vergangenen Task-Status, die bei jeder Erfassung gelesen werden. Standardmäßig werden die letzten 10 Ausführungen abgerufen und aktualisiert.
$$

$$section
### Metadata Database Connection $(id="connection")

Wählen Sie die zugrunde liegende Datenbankverbindung. Unterstützt werden die <a href="https://airflow.apache.org/docs/apache-airflow/stable/howto/set-up-database.html" target="_blank">offiziellen</a> Backends von Airflow.

Die **Backend Connection** dient nur dazu, Metadaten aus einem DAG zu extrahieren, der direkt in Ihrer Instanz läuft, zum Beispiel um die Metadaten aus <a href="https://docs.open-metadata.org/connectors/pipeline/airflow/gcp-composer" target="_blank">GCS Composer</a> zu holen.

$$

## Airflow REST API Connection

Die REST-API-Verbindung ruft den Airflow-Webserver über HTTP/HTTPS auf und braucht keinen direkten Zugriff auf die Metadatendatenbank von Airflow. Damit ist sie die richtige Wahl für verwaltete Bereitstellungen (Astronomer, GCP Cloud Composer, MWAA) und für jedes selbst gehostete Airflow, bei dem direkter Datenbankzugriff nicht möglich oder nicht gewünscht ist.

$$note
Die REST-API-Verbindung liest DAG-Topologie, Task-Struktur, Zeitpläne und Ausführungsstatus. **Lineage wird über diese Verbindung nicht erfasst.** Für Lineage auf Tabellen- und Spaltenebene in OpenMetadata müssen Sie zusätzlich das <a href="https://docs.open-metadata.org/connectors/pipeline/airflow/lineage-backend" target="_blank">OpenMetadata Lineage Backend</a> in Airflow installieren (Ansatz 2) oder den <a href="https://docs.open-metadata.org/connectors/pipeline/airflow/lineage-operator" target="_blank">Lineage Operator</a> in Ihren DAGs verwenden (Ansatz 3). Sobald diese OpenLineage-Ereignisse senden, erscheinen die Lineage-Verbindungen automatisch in OpenMetadata.
$$

### Host-URL nach Bereitstellung

| Bereitstellung | Beispiel-URL für Host and Port |
|---|---|
| Selbst gehostet / Docker (Erfassung läuft auf dem Host) | `http://localhost:8080` |
| Selbst gehostet / Docker (Erfassung läuft in Docker) | `http://host.docker.internal:8080` |
| Google Cloud Composer | `https://ko82752sdo9f7zjf811c682mw1e5uuc9-dot-us-east1.composer.googleusercontent.com` |
| Astronomer | `https://cmn4c1zax823t00qf36gnlquw.ay.astronomer.run/v13jlquw/` |
| Amazon MWAA | `https://a1234awd1-5324-6f89-9523-1sq41234adqa.c2.airflow.eu-north-1.on.aws` |

Für **Cloud Composer** finden Sie die URL des Webservers in der GCP Console unter **Composer → Environments → Open Airflow UI**. Kopieren Sie die Basis-URL (ohne nachfolgenden Pfad).

Für **Astronomer** finden Sie die URL Ihres Deployments in der Astronomer-UI unter **Deployments → Open Airflow**. Geben Sie **keinen** abschließenden Schrägstrich an.

### Wann REST API, wann Datenbankverbindung?

Verwenden Sie die **REST-API-Verbindung**, wenn:
- Sie Astronomer nutzen (kein Zugriff auf die Datenbank).
- Sie Cloud Composer oder MWAA nutzen (Zugriff auf die Datenbank nicht möglich oder unpraktisch).
- Sie Airflow 3.x betreiben.
- Sie keinen direkten Netzwerkzugriff auf die zugrunde liegende Metadatendatenbank (MySQL / Postgres / SQLite) haben.

Verwenden Sie eine **Datenbankverbindung** (Abschnitte zu MySQL / Postgres / SQLite unten), wenn:
- Sie Airflow selbst hosten und direkten Zugriff auf die Metadatendatenbank haben.
- Sie die Rohdaten der Task-Instanzen direkt aus der Datenbank statt über die API lesen möchten.
- Sie den Ansatz Backend Connection verwenden (Airflow-Plugin bzw. Lineage Backend).

$$section
### Authentication Configuration $(id="authConfig")

Legen Sie die Authentifizierungsmethode für die Airflow REST API fest. Wählen Sie eine der drei Optionen aus der Liste, danach erscheinen die passenden Felder:

- **Basic Auth**: Geben Sie Benutzername und Passwort ein. Bei Airflow 3.x wird beim Start automatisch ein kurzlebiges JWT eingetauscht, bei Airflow 2.x wird HTTP Basic Auth direkt verwendet.
- **Access Token**: Fügen Sie ein statisches Bearer-Token ein, das Sie in Airflow erzeugt haben.
- **GCP Service Account**: Empfohlen für **Google Cloud Composer**. GCP-OAuth2-Tokens werden zur Laufzeit über `google-auth` abgerufen und automatisch erneuert, sie laufen also nie während einer Ausführung ab.
- **MWAA Configuration**: AWS-Anmeldedaten für die Authentifizierung bei Amazon Managed Workflows for Apache Airflow (MWAA).

$$

### Authentifizierung im Überblick

| Bereitstellung | Empfohlene Authentifizierung |
|---|---|
| Selbst gehostetes Airflow 2.x oder 3.x | Basic Auth |
| Astronomer | Access Token (Deployment API Token) |
| Google Cloud Composer | GCP Service Account |
| Jede Bereitstellung mit vorab erzeugtem Bearer-Token | Access Token |

$$section
### Username $(id="username")

Benutzername für Basic Auth. Der Benutzer braucht die Berechtigung, die Airflow REST API aufzurufen.

Bei Airflow 3.x löst das einen automatischen JWT-Austausch aus (`POST /auth/token`). Bei Airflow 2.x wird HTTP Basic Auth direkt verwendet.

$$

$$section
### Password $(id="password")

Passwort für Basic Auth.

$$

$$section
### Token $(id="token")

Statisches Bearer-Token für die Authentifizierung per Access Token. Fügen Sie hier den Wert des Tokens ein. Er wird bei jeder Anfrage als `Authorization: Bearer <token>` gesendet.

Verwenden Sie das, wenn Sie in Ihrer Airflow-Bereitstellung ein langlebiges API-Token erzeugt haben.

$$

### Deployment-Token in Astronomer erzeugen

Für Bereitstellungen auf **Astronomer** verwenden Sie die Authentifizierung per Access Token mit einem Deployment API Token:
1. Öffnen Sie die Astronomer-UI und wechseln Sie zu **Deployments**.
2. Wählen Sie Ihr Deployment und öffnen Sie **API Keys** oder **Tokens** (die genaue Bezeichnung hängt von Ihrer Astronomer-Version ab).
3. Klicken Sie auf **Add API Key** / **Generate Token**, geben Sie einen aussagekräftigen Namen ein (z. B. `openmetadata-ingestion`) und kopieren Sie den Wert.
4. Fügen Sie ihn oben in das Feld **Token** ein.

Bei selbst gehostetem Airflow können Sie ein API-Token in der Airflow-UI unter **Admin → Users** oder über die Airflow-CLI erzeugen.


$$section

### MWAA Configuration $(id="mwaaConfig")

AWS-Anmeldedaten für die Authentifizierung bei Amazon Managed Workflows for Apache Airflow (MWAA).

Für die Authentifizierung sind der Name der MWAA-Umgebung und eine AWS-Konfiguration nötig.

#### Konfigurationsfelder
**MWAA Environment Name**: Der Name der Amazon-MWAA-Umgebung, mit der die Verbindung hergestellt wird.
**AWS Region**: Die AWS-Region, in der die MWAA-Umgebung bereitgestellt ist.
**AWS Access Key ID**: Der Zugriffsschlüssel für die Authentifizierung bei AWS.
**AWS Secret Access Key**: Der geheime Schlüssel zum AWS-Zugriffsschlüssel.
**AWS Session Token (Optional)**: Erforderlich bei temporären AWS-Anmeldedaten.
**Assume Role ARN (Optional)**: ARN der IAM-Rolle, die für kontoübergreifenden Zugriff angenommen wird.
**Assume Role Session Name (Optional)**: Sitzungsname für die angenommene Rolle.
**Endpoint URL (Optional)**: Eigene Endpunkt-URL für AWS-kompatible Dienste (MinIO, LocalStack).

$$

$$section
### GCP Credentials $(id="credentials")

GCP-Anmeldedaten, mit denen kurzlebige OAuth2-Tokens für die Authentifizierung bei Google Cloud Composer abgerufen werden. Abgelaufene Tokens werden automatisch erneuert, deshalb unterbricht ein Ablauf keine Erfassung.

Alle vier GCP-Authentifizierungstypen werden unterstützt:

- **GCP Credentials Values**: Fügen Sie die Felder aus der JSON-Datei des Dienstkontos direkt ein (Projekt-ID, Client-E-Mail, privater Schlüssel usw.).
- **GCP Credentials Path**: Geben Sie den Pfad zu einer JSON-Schlüsseldatei des Dienstkontos auf dem Host der Erfassung an.
- **GCP External Account (Workload Identity Federation)**: Für GKE oder andere Umgebungen mit Workload Identity.
- **GCP ADC (Application Default Credentials)**: Verwendet die Anmeldedaten, die in der Umgebung schon verfügbar sind (z. B. über `gcloud auth application-default login` oder den GCE-Metadatenserver).

Optional können Sie auch einen **Identitätswechsel für das Dienstkonto** über `gcpImpersonateServiceAccount` konfigurieren.

$$

### URL von Airflow in Cloud Composer finden

Öffnen Sie in der GCP Console **Composer → Environments**, wählen Sie Ihre Umgebung und klicken Sie auf **Open Airflow UI**. Kopieren Sie die Basis-URL (z. B. `https://<hash>-dot-<region>.composer.googleusercontent.com`). Diesen Wert tragen Sie oben in das Feld **Host and Port** ein.

### GCP-Anmeldedatentyp auswählen

| Anmeldedatentyp | Wann verwenden |
|---|---|
| **GCP Credentials Values** | Die Erfassung läuft außerhalb von GCP (On-Premises, lokaler Rechner). Fügen Sie die Felder aus der JSON-Datei des Dienstkontos direkt ein. |
| **GCP Credentials Path** | Die Erfassung läuft auf einem Host, auf dem die JSON-Schlüsseldatei des Dienstkontos schon unter einem bekannten lokalen Pfad liegt. |
| **GCP ADC (Application Default Credentials)** | Die Erfassung läuft auf einer GCE-VM oder in einem GKE-Pod mit zugewiesenem Dienstkonto. Verwendet den GCE-Metadatenserver oder `gcloud auth application-default login`. |
| **GCP External Account (Workload Identity Federation)** | Die Erfassung läuft auf GKE mit Workload Identity oder auf einem System außerhalb von GCP mit föderierter Identität (z. B. AWS → GCP). |

$$section
### API Version $(id="apiVersion")

Zu verwendende Version der Airflow REST API:

- **auto** (Standard): OpenMetadata versucht zuerst `v2` (Airflow 3.x) und weicht dann auf `v1` (Airflow 2.x) aus.
- **v1**: Erzwingt die API von Airflow 2.x.
- **v2**: Erzwingt die API von Airflow 3.x.

$$

$$section
### Verify SSL $(id="verifySSL")

Ob bei der Verbindung zur Airflow REST API die SSL-Zertifikate geprüft werden. Setzen Sie den Wert nur in Entwicklungsumgebungen mit selbstsignierten Zertifikaten auf `false`.

$$


## MySQL Connection

Wenn Airflow eine MySQL-Datenbank verwendet, müssen Sie diese Angaben ausfüllen:

### Username & Password

Zugangsdaten mit der Berechtigung, sich mit der Datenbank zu verbinden. Lesende Berechtigungen sind erforderlich.

### Host and Port

Host und Port des MySQL-Dienstes, als Zeichenfolge im Format `hostname:port`, z. B. `localhost:3306` oder `host.docker.internal:3306`.

### Database Schema

MySQL-Schema, das die Tabellen von Airflow enthält.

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


## Postgres Connection

Wenn Airflow eine Postgres-Datenbank verwendet, müssen Sie diese Angaben ausfüllen:

### Username & Password

Zugangsdaten mit der Berechtigung, sich mit der Datenbank zu verbinden. Lesende Berechtigungen sind erforderlich.

### Host and Port

Host und Port des Postgres-Dienstes, z. B. `localhost:5432` oder `host.docker.internal:5432`.

### Database

Postgres-Datenbank, die die Tabellen von Airflow enthält.

$$section
### SSL Mode $(id="sslMode")

SSL-Modus für die Verbindung zur Postgres-Datenbank, z. B. `prefer`, `verify-ca` usw.

Die übrigen Eigenschaften können Sie ignorieren, da wir weder Datenbanken noch Policy-Tags erfassen.
$$


## MSSQL Connection

Wenn Airflow eine MSSQL-Datenbank verwendet, müssen Sie diese Angaben ausfüllen:

### Username

Zugangsdaten mit der Berechtigung, sich mit der Datenbank zu verbinden. Lesende Berechtigungen sind erforderlich.

### Host and Port

Host und Port des Postgres-Dienstes, z. B. `localhost:1433` oder `host.docker.internal:1433`.


$$section
### Auth Config $(id="authType")
Es gibt zwei Arten der Authentifizierung:
- Basic Auth.
- IAM based Auth.
- Azure Based Auth.

Sie können sich bei der MySQL-Instanz mit `Basic Authentication` anmelden, also mit einem Passwort, **oder** mit `IAM based Authentication` für AWS-Dienste **oder** mit `Azure Based Authentication` für Azure-Dienste.
$$

## Basic Auth

$$section
### Password $(id="password")
Passwort für die Verbindung zu MySQL.
$$

## IAM Auth Config

$$note
Wenn Sie IAM-Authentifizierung verwenden, fügen Sie <br />`"ssl": {"ssl-mode": "allow"}` unter „Connection Arguments“ hinzu.
$$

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

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$


## Postgres Connection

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

$$note
Wenn Sie `IAM auth` verwenden, wählen Sie `allow` (empfohlen) oder eine andere Option, die zu Ihrem Anwendungsfall passt.
$$

$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung (`sslrootcert`).

$$note
Postgres benötigt nur das CA-Zertifikat.
$$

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


## SQLite Connection

$$section
### Username $(id="username")

Benutzername für die Verbindung zu SQLite. Bei einer In-Memory-Datenbank leer lassen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu SQLite. Bei einer In-Memory-Datenbank leer lassen.
$$

$$section
### Host Port $(id="hostPort")
Dieser Parameter gibt Host und Port der SQLite-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:3306` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:3306` als Wert.

Bei In-Memory-Datenbanken leer lassen.
$$

$$section
### Database $(id="database")

Datenbank der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf eine einzige Datenbank beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Datenbanken zu durchsuchen.
$$

$$section
### Database Mode $(id="databaseMode")

Wie die SQLite-Datenbank ausgeführt wird. Standard ist :memory:.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$