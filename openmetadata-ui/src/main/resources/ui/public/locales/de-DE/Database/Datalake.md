# Data Lake

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Data-Lake-Konnektors.

## Requirements

Der Data-Lake-Konnektor unterstützt das Extrahieren von Metadaten aus den folgenden Formaten: `JSON`, `CSV`, `TSV`, `Parquet` und `Avro`.

### S3-Berechtigungen

Für die Extraktion der Metadaten braucht das AWS-Konto ausreichend Zugriff, um die nötigen Daten abzurufen. Die **Bucket Policy** in AWS braucht mindestens diese Berechtigungen:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": [
        "s3:GetObject",
        "s3:ListBucket"
      ],
      "Resource": [
        "arn:aws:s3:::bucketName",
        "arn:aws:s3:::bucketName/*"
      ]
    }
  ]
}
```

### GCP-Berechtigungen

Für die Extraktion der Metadaten braucht das GCP-Konto ausreichend Zugriff, um die nötigen Daten abzurufen. Die **Bucket Policy** braucht mindestens diese Berechtigungen:

- `storage.buckets.get`
- `storage.buckets.list`
- `storage.objects.get`
- `storage.objects.list`

Weitere Informationen zum Data-Lake-Konnektor finden Sie in der Dokumentation für <a href="https://docs.open-metadata.org/connectors/database/s3-datalake" target="_blank">S3</a>, <a href="https://docs.open-metadata.org/connectors/database/gcs-datalake" target="_blank">GCS</a> und <a href="https://docs.open-metadata.org/connectors/database/adls-datalake" target="_blank">ADLS</a>.

## Verbindungsdaten

$$section
### Config Source $(id="configSource")
Für die Konfiguration Ihrer Data-Lake-Verbindung stehen drei Optionen zur Wahl:

- **AzureConfig**: Azure Blob Storage ist ein vollständig verwalteter, hoch skalierbarer und sicherer Cloud-Speicherdienst mit erweiterten Funktionen für die Datenverwaltung, integrierten Analysewerkzeugen und flexiblen Preismodellen für die Anforderungen jeder Data-Lake-Lösung.
- **GCSConfig**: Google Cloud Storage ist ein hoch skalierbarer, vollständig verwalteter Objektspeicherdienst mit erweiterten Sicherheitsfunktionen, weltweiter Verfügbarkeit und einer benutzerfreundlichen Oberfläche zum Speichern und Verarbeiten großer Datenmengen.
- **S3Config**: Amazon S3 ist ein hochverfügbarer, langlebiger und sicherer Objektspeicherdienst mit erweiterten Verwaltungsfunktionen, leistungsfähigen Analysemöglichkeiten und nahtloser Integration in andere AWS-Dienste.
$$

$$section
### Security Config $(id="securityConfig")
$$

$$section
### Client ID $(id="clientId")

#### Azure

So erhalten Sie die Client-ID (auch Anwendungs-ID genannt):

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für diese Verbindung verwenden.
4. Kopieren Sie im Abschnitt „Overview“ die `Application (client) ID`.

#### GCS

Die Client-ID des GCS-Dienstkontos finden Sie in der Datei des Dienstkontos: Öffnen Sie die JSON-Datei und suchen Sie nach dem Feld `client_id`. So gehen Sie vor:

1. Öffnen Sie die JSON-Datei des GCP-Dienstkontos in einem Texteditor oder einer IDE.
2. Suchen Sie das Feld `client_id`, das unter dem Objekt `private_key` stehen sollte.
3. Der Wert des Felds `client_id` ist die Client-ID des GCP-Dienstkontos.

$$

## Azure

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
### Account Name $(id="accountName")

So finden Sie Schritt für Schritt den Kontonamen eines Azure-Data-Lake-Storage-Kontos:

1. Melden Sie sich beim Azure-Portal an und öffnen Sie die Seite `Storage accounts`.
2. Suchen Sie das Data-Lake-Storage-Konto, auf das Sie zugreifen möchten, und klicken Sie auf seinen Namen.
3. Suchen Sie auf der Übersichtsseite des Kontos das Feld `Account name`. Das ist die eindeutige Kennung des Data-Lake-Storage-Kontos.
4. Mit diesem Kontonamen können Sie auf die Ressourcen des Kontos zugreifen und sie verwalten, etwa Container und Verzeichnisse anlegen und verwalten.
$$

## GCS

$$section
### GCP Credentials Configuration $(id="gcsConfig")
- **GCS credentials value**: Sie können Ihre Anmeldedaten für Google Cloud Storage (GCS) als JSON-Objekt übergeben. Dabei stehen die Anmeldedaten direkt im Code oder in einer Umgebungsvariablen.
- **GCS Credentials Path**: Sie können den Pfad zu Ihrer GCS-Anmeldedatendatei übergeben. Dabei liegen die Anmeldedaten in einer Datei, und der Pfad zu dieser Datei steht im Code oder in einer Umgebungsvariablen.
$$


$$section
### Credentials Type $(id="type")
Der Kontotyp ist standardmäßig `service_account`. Das Konto kann sich damit mit eigenen, eindeutigen Anmeldedaten authentifizieren und Zugriff auf verschiedene Dienste und Ressourcen von Google Cloud erhalten.
$$

$$section
### Project ID $(id="projectId")
Die ID des Projekts, zu dem das Dienstkonto gehört. Sie finden sie als Wert des Schlüssels `project_id` in der Datei des Dienstkontos.

- **Single Project ID**: Ressourcen aus einer einzelnen BigQuery-/GCP-Projekt-ID abrufen
- **Multiple Project IDs**: Ressourcen aus mehreren BigQuery-/GCP-Projekt-IDs abrufen

#### Projekt-ID finden

1. Melden Sie sich unter <a href="https://console.cloud.google.com/" target="_blank">https://console.cloud.google.com/</a> bei der Google Cloud Console an.
2. Wählen Sie oben auf der Seite im Auswahlmenü der Projekte Ihr Projekt aus.
3. Die Projekt-ID steht oben im Dashboard der Konsole, direkt unter dem Projektnamen.
$$

$$section
### Private Key ID $(id="privateKeyId")

Eine eindeutige Kennung für den privaten Schlüssel des Dienstkontos. Sie finden sie als Wert des Schlüssels `private_key_id` in der Datei des Dienstkontos.
$$

$$section
### Private Key $(id="privateKey")

Der private Schlüssel des Dienstkontos, mit dem der Zugriff auf GCP authentifiziert und autorisiert wird. Sie finden ihn als Wert des Schlüssels `private_key` in der Datei des Dienstkontos.
$$

$$section
### Client Email $(id="clientEmail")

Die E-Mail-Adresse des Dienstkontos. Sie finden sie als Wert des Schlüssels `client_email` in der Schlüsseldatei des Dienstkontos.
$$

$$section
### Client ID $(id="clientId")

Eine eindeutige Kennung für das Dienstkonto. Sie finden sie als Wert des Schlüssels `client_id` in der Schlüsseldatei des Dienstkontos.
$$

$$section
### Auth URI $(id="authUri")

Die URI des Autorisierungsservers. Sie finden sie als Wert des Schlüssels `auth_uri` in der Schlüsseldatei des Dienstkontos.
$$

$$section
### Token URI $(id="tokenUri")

Die Token-URI von Google Cloud ist ein Endpunkt, über den Sie beim IAM-Dienst von Google Cloud ein OAuth-2.0-Zugriffstoken erhalten. Mit diesem Token authentifizieren Sie sich und greifen auf Ressourcen und APIs von Google Cloud zu, die eine Autorisierung verlangen.

Sie finden sie als Wert des Schlüssels `token_uri` in der Anmeldedatendatei des Dienstkontos.
$$

$$section
### Auth Provider X509Cert URL $(id="authProviderX509CertUrl")

Die URL des Zertifikats, mit dem die Echtheit des Autorisierungsservers geprüft wird. Sie finden sie als Wert des Schlüssels `auth_provider_x509_cert_url` in der Schlüsseldatei des Dienstkontos.
$$

$$section
### Client X509Cert URL $(id="clientX509CertUrl")

Die URL des Zertifikats, mit dem die Echtheit des Dienstkontos geprüft wird. Sie finden sie als Wert des Schlüssels `client_x509_cert_url` in der Schlüsseldatei des Dienstkontos.
$$

## AWS S3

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

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:

```
Database Service > Database > Schema > Table
```

Beim Data Lake gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### CSV Escape Character $(id="csvEscapeChar")

Das Zeichen, mit dem Anführungszeichen und Trennzeichen in CSV- und TSV-Dateien maskiert werden, auch in komprimierten CSV-Dateien. Standardwert ist ein Backslash (`\`).

Lassen Sie das Feld leer, wenn Backslashes in Ihren Dateien zu den Daten gehören, etwa in Windows-Pfaden (`C:\temp`). Mit dem Standardwert werden diese Backslashes entfernt, und ein Wert kann in die falsche Spalte rutschen.

Geben Sie nur ein Zeichen ein. Andere Dateiformate sind nicht betroffen.
$$
