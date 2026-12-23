# Google Cloud Pub/Sub

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für Google Cloud Pub/Sub.

## Requirements

Der Pub/Sub-Konnektor erfasst die Metadaten über die Google Cloud Pub/Sub API. Das Dienstkonto braucht die folgenden Rollen:

- `roles/pubsub.viewer`: zum Auflisten von Topics, Subscriptions und Schemas

Weitere Informationen zum Erstellen und Verwalten von Schlüsseln für Dienstkonten finden Sie in der <a href="https://cloud.google.com/iam/docs/keys-create-delete#iam-service-account-keys-create-console" target="_blank">GCP-Dokumentation</a>.

Weitere Informationen zum Pub/Sub-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/messaging/pubsub" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### GCP Credentials Configuration $(id="gcpConfig")

Sie können sich bei Google Cloud Pub/Sub entweder über `GCP Credentials Path` authentifizieren und dort den Dateipfad zum Schlüssel des Dienstkontos angeben, oder Sie übergeben die Werte direkt, indem Sie `GCP Credentials Values` wählen und die Werte aus der Schlüsseldatei des Dienstkontos eintragen.

Wie Sie die Schlüssel für das Dienstkonto erstellen und herunterladen, lesen Sie in <a href="https://cloud.google.com/iam/docs/keys-create-delete#iam-service-account-keys-create-console" target="_blank">dieser</a> Dokumentation.

Wenn Sie für Pub/Sub die <a href="https://cloud.google.com/docs/authentication#adc" target="_blank">ADC-Authentifizierung</a> verwenden möchten, lassen Sie die GCP-Anmeldedaten einfach leer oder wählen Sie `GCP Application Default Credentials`.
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
### Target Service Account Email $(id="impersonateServiceAccount")

E-Mail-Adresse des Dienstkontos für den Identitätswechsel. Wird verwendet, wenn Sie mit einem anderen Dienstkonto auf die Pub/Sub-Ressourcen zugreifen möchten als dem, das die Anmeldedaten liefert.
$$

$$section
### Lifetime $(id="lifetime")

Anzahl der Sekunden, die die delegierten Anmeldedaten gültig sein sollen. Standardwert: 3600 (1 Stunde).
$$

$$section
### GCP Project ID $(id="projectId")

Die ID des GCP-Projekts, in dem Ihre Pub/Sub-Topics liegen. Ist sie nicht angegeben, wird die Projekt-ID aus der Konfiguration der GCP-Anmeldedaten gelesen.
$$

$$section
### Host and Port $(id="hostPort")

Die URL des API-Endpunkts von Pub/Sub. Standardwert ist `pubsub.googleapis.com` für den produktiven Dienst von Google Cloud.

Für lokale Tests mit dem Pub/Sub-Emulator setzen Sie hier die Adresse des Emulators (z. B. `localhost:8085`) und aktivieren den Schalter **Use Emulator**.
$$

$$section
### Use Emulator $(id="useEmulator")

Aktivieren Sie diese Option, um sich statt mit dem produktiven Dienst von Google Cloud mit einem lokalen Pub/Sub-Emulator zu verbinden. Ist sie aktiviert, setzt der Konnektor die Umgebungsvariable `PUBSUB_EMULATOR_HOST` und überspringt die Prüfung der GCP-Anmeldedaten.

Setzt voraus, dass **Host and Port** auf die Adresse des Emulators gesetzt ist (z. B. `localhost:8085`).
$$

$$section
### Enable Schema Registry $(id="schemaRegistryEnabled")

Aktiviert das Abrufen von Schemadefinitionen aus der Pub/Sub Schema Registry. Ist die Option aktiviert, ruft der Konnektor die Avro- oder Protobuf-Schemadefinitionen zu jedem Topic ab und wandelt sie in Felddefinitionen von OpenMetadata um.

$$note
Die Schema Registry wird mit dem Pub/Sub-Emulator nicht unterstützt.
$$
$$

$$section
### Include Subscriptions $(id="includeSubscriptions")

Erfasst die Metadaten der Subscriptions zu jedem Topic. Ist die Option aktiviert, werden Angaben zu den Subscriptions wie Bestätigungsfrist (Acknowledgement Deadline), Aufbewahrungsdauer der Nachrichten, Push-Endpunkt, Dead-Letter-Topic und Filterausdrücke in der Konfiguration des Topics gespeichert.
$$

$$section
### Include Dead Letter Topics $(id="includeDeadLetterTopics")

Bezieht Dead-Letter-Topics in die Extraktion der Metadaten ein. Standardmäßig werden Dead-Letter-Topics ausgeschlossen, damit die Liste der Topics auf die primären Datenströme beschränkt bleibt.
$$

$$section
### Topic Filter Pattern $(id="topicFilterPattern")

Mit Topic-Filtermustern legen Sie fest, ob Topics in die Metadatenerfassung einbezogen werden.

**Einschließen**: Topics gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Topics ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Topics werden ausgeschlossen.

Um zum Beispiel nur die Topics einzuschließen, deren Name mit dem Wort `orders` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^orders.*` ein.

**Ausschließen**: Topics gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Topics aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Topics werden eingeschlossen.

Um zum Beispiel alle Topics auszuschließen, deren Name das Wort `test` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*test.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$