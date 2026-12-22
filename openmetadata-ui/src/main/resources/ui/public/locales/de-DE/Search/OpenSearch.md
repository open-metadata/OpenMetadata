# OpenSearch

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des OpenSearch-Konnektors. Die vollständige Dokumentation zu OpenSearch finden Sie <a href="https://docs.open-metadata.org/connectors/search/opensearch" target="_blank">hier</a>.

## Requirements

Die Metadaten von OpenSearch werden über die <a href="https://opensearch.org/docs/latest/api-reference/" target="_blank">API</a> ausgelesen. Für diese Erfassung brauchen Sie nur einen Benutzer mit Berechtigungen für die OpenSearch-Instanz.

Weitere Informationen zum OpenSearch-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/search/opensearch" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Dieser Parameter gibt Host und Port der OpenSearch-Instanz an. Geben Sie ihn als Zeichenfolge im Format `http://hostname:port` an. Sie können hostPort zum Beispiel auf `http://localhost:9200` oder `https://localhost:9200` setzen.

Wenn Sie die Erfassung von OpenMetadata in Docker ausführen und Ihre Dienste unter `localhost` laufen, verwenden Sie `http://host.docker.internal:9200` als Wert.
$$


$$section
### Auth Config $(id="authType")
Es gibt drei Arten der Authentifizierung:

- Basic Auth.
- IAM based Auth.

Sie können sich bei der OpenSearch-Instanz mit `Basic Authentication` anmelden, also mit Benutzername und Passwort, **oder** mit `IAM based Authentication` für AWS-Dienste.
$$

## Basic Auth

$$section
### Username $(id="username")
Benutzername für die Verbindung zu OpenSearch. Erforderlich, wenn in OpenSearch die Basic Authentication aktiviert ist.
$$

$$section
### Password $(id="password")
Passwort des Benutzerkontos für die Verbindung zu OpenSearch.
$$

## IAM based Auth Config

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
### Verify SSL $(id="verifySSL")

SSL-Prüfung auf Client-Seite. Ist sie aktiviert, konfigurieren Sie auch die SSLConfig.

Mögliche Werte:
- `validate`: Das Zertifikat wird mit dem öffentlichen Zertifikat geprüft (empfohlen).
- `ignore`: Die Zertifikatsprüfung wird übersprungen (für den Produktivbetrieb nicht empfohlen).
- `no-ssl`: Keine SSL-Prüfung nötig.
$$


$$section
### SSL Certificates $(id="certificates")
Wenn für Ihre OpenSearch-Instanz SSL/TLS aktiviert ist, müssen Sie die passenden SSL-Zertifikate übergeben, damit die Kommunikation mit der OpenSearch-Instanz funktioniert. Sie können entweder angeben, wo diese Zertifikate gespeichert sind, oder die Werte der Zertifikate direkt übergeben.
$$

$$section
### CA Certificate Path $(id="caCertPath")
Dieses Feld gibt den Pfad des CA-Zertifikats an, das für die Authentifizierung nötig ist. 
$$

$$section
### Client Certificate Path $(id="clientCertPath")
Dieses Feld gibt den Pfad des Client-Zertifikats an, das für die Authentifizierung nötig ist. 
$$


$$section
### Private Key Path $(id="privateKeyPath")
Dieses Feld gibt den Pfad des Client-Schlüssels (privaten Schlüssels) an, der für die Authentifizierung nötig ist. 
$$


$$section
### CA Certificate Value $(id="caCertValue")

Dieses Feld gibt den Wert des CA-Zertifikats an, das für die Authentifizierung nötig ist.


Achten Sie darauf, den Wert des Zertifikats im richtigen Format zu übergeben. Wenn Ihr Zertifikat so aussieht:

```
-----BEGIN CERTIFICATE-----
MII..
MBQ...
CgU..
8Lt..
...
h+4=
-----END CERTIFICATE-----
```

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der Wert, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN CERTIFICATE-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END CERTIFICATE-----\n
```
$$

$$section
### Client Certificate Value $(id="clientCertValue")

Dieses Feld gibt den Wert des Client-Zertifikats an, das für die Authentifizierung nötig ist.


Achten Sie darauf, den Wert im richtigen Format zu übergeben. Wenn Ihr Zertifikat so aussieht:

```
-----BEGIN CERTIFICATE-----
MII..
MBQ...
CgU..
8Lt..
...
h+4=
-----END CERTIFICATE-----
```

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der Wert, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN CERTIFICATE-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END CERTIFICATE-----\n
```
$$


$$section
### Private Key Value $(id="privateKeyValue")

Dieses Feld gibt den Wert des privaten Schlüssels an, der für die Authentifizierung nötig ist.


Achten Sie darauf, den Schlüssel im richtigen Format zu übergeben. Wenn Ihr Zertifikat so aussieht:

```
-----BEGIN RSA PRIVATE KEY-----
MII..
MBQ...
CgU..
8Lt..
...
h+4=
-----END RSA PRIVATE KEY-----
```

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der private Schlüssel, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN CERTIFICATE-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END CERTIFICATE-----\n
```
$$


$$section
### Staging Directory Path $(id="stagingDir")

Dieses Feld enthält den Pfad zu einem temporären Staging-Verzeichnis. Dort werden die Zertifikate während der Erfassung zwischengespeichert und nach Abschluss des Erfassungs-Jobs gelöscht. 
$$