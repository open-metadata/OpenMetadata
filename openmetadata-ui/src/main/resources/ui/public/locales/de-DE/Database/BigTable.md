# BigTable

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des BigTable-Konnektors.

## Requirements

Sie müssen die BigTable API aktivieren und ein Konto mit den folgenden Mindestberechtigungen verwenden:

### Berechtigungen für die BigTable API

Klicken Sie auf `Enable API`. Damit werden die APIs im ausgewählten Projekt aktiviert:

- <a href="https://console.cloud.google.com/apis/api/bigtableadmin.googleapis.com" target="_blank">Cloud Bigtable Admin API</a>
- <a href="https://console.cloud.google.com/apis/library/bigtable.googleapis.com" target="_blank">Cloud Bigtable API</a>

### GCP-Berechtigungen

Damit die Metadatenextraktion und der Verwendungs-Workflow erfolgreich laufen, braucht der Benutzer oder das Dienstkonto ausreichende Berechtigungen, um die nötigen Daten abzurufen:

- `bigtable.instances.get`
- `bigtable.instances.list`
- `bigtable.tables.get`
- `bigtable.tables.list`
- `bigtable.tables.readRows` 

In <a href="https://docs.open-metadata.org/connectors/database/bigtable/roles" target="_blank">dieser</a> Dokumentation erfahren Sie, wie Sie in GCP eine benutzerdefinierte Rolle anlegen und der Rolle und dem Dienstkonto die obigen Berechtigungen zuweisen!

Weitere Informationen zum BigTable-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/bigtable" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Host Port $(id="hostPort")

URL der BigQuery-APIs. Standardmäßig ist die API-URL `bigquery.googleapis.com`. Sie können sie ändern, wenn Sie eine eigene Implementierung von BigQuery verwenden.
$$

$$section
### GCP Credentials Configuration $(id="gcpConfig")

Sie können sich bei Ihrer BigQuery-Instanz entweder über `GCP Credentials Path` authentifizieren und dort den Dateipfad zum Schlüssel des Dienstkontos angeben, oder Sie übergeben die Werte direkt, indem Sie `GCP Credentials Values` wählen und die Werte aus der Schlüsseldatei des Dienstkontos eintragen.

Wie Sie die Schlüssel für das Dienstkonto erstellen und herunterladen, lesen Sie in <a href="https://cloud.google.com/iam/docs/keys-create-delete#iam-service-account-keys-create-console" target="_blank">dieser</a> Dokumentation.

Wenn Sie für BigQuery die <a href="https://cloud.google.com/docs/authentication#adc" target="_blank">ADC-Authentifizierung</a> verwenden möchten, lassen Sie die GCP-Anmeldedaten einfach leer.

$$

$$section
### Credentials Type $(id="type")

Credentials Type ist der Typ des Kontos. Für ein Dienstkonto ist der Wert dieses Felds `service_account`. Sie finden ihn als Wert des Schlüssels `type` in der Schlüsseldatei des Dienstkontos.
$$

$$section
### Project ID $(id="projectId")

Eine Projekt-ID ist eine eindeutige Zeichenfolge, die Ihr Projekt von allen anderen in Google Cloud unterscheidet. Sie finden sie als Wert des Schlüssels `project_id` in der Schlüsseldatei des Dienstkontos.
$$

$$section
### Private Key ID $(id="privateKeyId")

Eine eindeutige Kennung für den privaten Schlüssel des Dienstkontos. Sie finden sie als Wert des Schlüssels `private_key_id` in der Datei des Dienstkontos.
$$

$$section
### Private Key $(id="privateKey")

Der private Schlüssel des Dienstkontos, mit dem der Zugriff auf GCP authentifiziert und autorisiert wird. Sie finden ihn als Wert des Schlüssels `private_key` in der Datei des Dienstkontos.

Achten Sie darauf, den Schlüssel im richtigen Format zu übergeben. Wenn Ihr privater Schlüssel so aussieht:

```
-----BEGIN ENCRYPTED PRIVATE KEY-----
MII..
MBQ...
CgU..
8Lt..
...
h+4=
-----END ENCRYPTED PRIVATE KEY-----
```

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der private Schlüssel, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN ENCRYPTED PRIVATE KEY-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END ENCRYPTED PRIVATE KEY-----\n
```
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

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
