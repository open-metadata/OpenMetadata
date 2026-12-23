# Google Drive

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Google-Drive-Konnektors.

Mit dem Google-Drive-Konnektor extrahieren Sie Metadaten aus Google Drive, darunter Dateien, Ordner und Shared Drives. Sie können ihn so konfigurieren, dass er bestimmte Dateitypen extrahiert, etwa Google Sheets für ein detailliertes Profiling der Daten.

## Requirements

Um Metadaten aus Google Drive zu extrahieren, richten Sie ein Dienstkonto mit passenden Berechtigungen ein:

### Berechtigungen für die Google Drive API

Für die Extraktion der Metadaten aus Google Drive brauchen Sie ein **Dienstkonto** mit Folgendem:
- aktivierte Google Drive API
- „Domain-wide Delegation“ (für den Zugriff auf Drives der gesamten Organisation)
- passende OAuth2-Bereiche (Scopes):
  - `https://www.googleapis.com/auth/drive.readonly`
  - `https://www.googleapis.com/auth/drive.metadata.readonly`
  - `https://www.googleapis.com/auth/spreadsheets.readonly` (wenn Google Sheets verarbeitet werden)

Weitere Informationen zum Google-Drive-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/drive/googledrive" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### GCP Credentials Configuration $(id="gcpConfig")

Sie können sich entweder über `GCP Credentials Path` authentifizieren und dort den Dateipfad zum Schlüssel des Dienstkontos angeben, oder Sie übergeben die Werte direkt, indem Sie `GCP Credentials Values` wählen und die Werte aus der Schlüsseldatei des Dienstkontos eintragen.

Wie Sie die Schlüssel für das Dienstkonto erstellen und herunterladen, lesen Sie in <a href="https://cloud.google.com/iam/docs/keys-create-delete#iam-service-account-keys-create-console" target="_blank">dieser</a> Dokumentation.

Wenn Sie die <a href="https://cloud.google.com/docs/authentication#adc" target="_blank">ADC-Authentifizierung</a> verwenden möchten, lassen Sie die GCP-Anmeldedaten einfach leer.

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
### Delegated Email $(id="delegatedEmail")

E-Mail-Adresse des Benutzers, dessen Identität per „Domain-wide Delegation“ übernommen wird. So kann das Dienstkonto im Namen eines bestimmten Benutzers Ihrer Organisation auf Dateien und Ordner zugreifen.
$$

$$section
### Drive ID $(id="driveId")

Geben Sie die ID eines bestimmten Shared Drive an, um die Extraktion der Metadaten auf dieses Drive zu beschränken. Lassen Sie das Feld leer, um alle Drives zu durchsuchen, auf die das Dienstkonto Zugriff hat.
$$

$$section
### Include Team Drives $(id="includeTeamDrives")

Legt fest, ob Shared Drives bzw. Team Drives in die Extraktion der Metadaten einbezogen werden. Standardmäßig aktiviert.
$$

$$section
### Include Google Sheets $(id="includeGoogleSheets")

Metadaten von Google-Sheets-Dateien extrahieren. Ist die Option aktiviert, werden der Aufbau der Tabellenkalkulationen und die Angaben zu ihren Arbeitsblättern katalogisiert.
$$

$$section
### Directory Filter Pattern $(id="directoryFilterPattern")

Regulärer Ausdruck, um nur Verzeichnisse einzuschließen oder auszuschließen, die dem Muster entsprechen.

Beispiele:
- Nur bestimmte Ordner einschließen: `^(data|reports)$`
- Archivordner ausschließen: `^(?!archive_).*`
$$

$$section
### File Filter Pattern $(id="fileFilterPattern")

Regulärer Ausdruck, um nur Dateien einzuschließen oder auszuschließen, die dem Muster entsprechen.

Beispiele:
- Nur CSV-Dateien einschließen: `.*\.csv$`
- Temporäre Dateien ausschließen: `^(?!tmp_).*`
$$

$$section
### Spreadsheet Filter Pattern $(id="spreadsheetFilterPattern")

Regulärer Ausdruck, um nur Tabellenkalkulationen in Google Sheets einzuschließen oder auszuschließen, die dem Muster entsprechen.

Beispiele:
- Nur Tabellenkalkulationen für Berichte einschließen: `^report_.*`
- Entwürfe ausschließen: `^(?!draft_).*`
$$

$$section
### Worksheet Filter Pattern $(id="worksheetFilterPattern")

Regulärer Ausdruck, um nur Arbeitsblätter in Google Sheets einzuschließen oder auszuschließen, die dem Muster entsprechen.

Beispiele:
- Nur Übersichtsblätter einschließen: `^Summary.*`
- Ausgeblendete Blätter ausschließen: `^(?!Sheet\d+$).*`
$$

$$section
### Connection Options $(id="connectionOptions")

Optional. Zusätzliche Verbindungsparameter, mit denen Sie das Verhalten des Clients für die Google Drive API anpassen.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Optional. Erweiterte Argumente für die Feinabstimmung des Clients für die Google Drive API. Verwenden Sie sie für besondere Fälle, die ein bestimmtes Verhalten der API erfordern.
$$
