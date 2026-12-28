# BigQuery

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des BigQuery-Konnektors.

## Requirements

Dafür muss die Data Catalog API aktiviert sein, und Sie brauchen ein Konto mit bestimmten Mindestberechtigungen:

### Berechtigungen für die Data Catalog API

- Öffnen Sie die Seite <a href="https://console.cloud.google.com/apis/library/datacatalog.googleapis.com" target="_blank">Google Cloud Data Catalog API</a>,
- wählen Sie die `GCP Project ID`, für die Sie die `Data Catalog API` aktivieren möchten,
- und klicken Sie auf `Enable API`. Damit wird die Data Catalog API für das ausgewählte Projekt aktiviert.

### GCP-Berechtigungen

Damit die Metadatenextraktion und der Verwendungs-Workflow erfolgreich laufen, braucht der Benutzer oder das Dienstkonto ausreichende Berechtigungen, um die nötigen Daten abzurufen:

- `bigquery.datasets.get`
- `bigquery.tables.get`
- `bigquery.tables.getData`
- `bigquery.tables.list`
- `resourcemanager.projects.get`
- `bigquery.jobs.create`
- `bigquery.jobs.listAll`

Optionale Berechtigungen, nötig für das Abrufen von Policy-Tags
- `datacatalog.taxonomies.get` 
- `datacatalog.taxonomies.list` 

Optionale Berechtigungen, nötig für den Workflow zu Verwendung und Lineage
- `bigquery.readsessions.create`
- `bigquery.readsessions.getData`


Wie Sie in GCP eine benutzerdefinierte Rolle anlegen und der Rolle und dem Dienstkonto die oben genannten Berechtigungen zuweisen, steht in <a href="https://docs.open-metadata.org/connectors/database/bigquery/create-credentials" target="_blank">dieser</a> Dokumentation!

Weitere Informationen zum BigQuery-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/bigquery" target="_blank">Dokumentation</a>.


### Profiler & Data Quality
Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Außerdem sollte der Benutzer die Informationen in `table_storage` für alle Objekte der Datenbank sehen dürfen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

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
### Include Policy Tags $(id="includePolicyTags")

Aktivieren Sie diese Option, um die Policy-Tags von BigQuery zu erfassen. Achten Sie darauf, dass im Agenten für die Erfassung die Option `Include Tags` aktiviert ist. Ist „Include Policy Tags“ deaktiviert, erfasst der Agent Labels nur nach der Einstellung „Include Tags“.
$$

$$section
### Billing Project ID $(id="billingProjectId")

Die ID des Abrechnungsprojekts ist eine eindeutige Zeichenfolge, mit der Ihr Projekt in Google Cloud für die Abrechnung identifiziert und autorisiert wird.
$$

$$section
### Project ID $(id="projectId")

Eine Projekt-ID ist eine eindeutige Zeichenfolge, die Ihr Projekt von allen anderen Projekten in Google Cloud unterscheidet. Sie finden sie als Wert des Schlüssels `project_id` in der Schlüsseldatei des Dienstkontos. 
Im Auswahlmenü können Sie eine oder mehrere Projekt-IDs auswählen und damit festlegen, mit welchen Projekten Sie sich verbinden möchten.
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
### Taxonomy Project ID $(id="taxonomyProjectID")

BigQuery verwendet Taxonomien, um hierarchische Gruppen von Policy-Tags zu bilden. Um Zugriffskontrollen auf BigQuery-Spalten anzuwenden, versehen Sie die Spalten mit Policy-Tags. Wie Sie Policy-Tags erstellen und die Zugriffskontrolle auf Spaltenebene einrichten, erfahren Sie <a href="https://cloud.google.com/bigquery/docs/column-level-security" target="_blank">hier</a>

Wenn Sie den Spalten einer Tabelle in BigQuery Policy-Tags zugewiesen haben, ruft OpenMetadata diese Tags ab und weist sie den jeweiligen Spalten zu.

In diesem Feld geben Sie die ID des Projekts an, in dem die Taxonomie erstellt wurde.
$$

$$section
### Taxonomy Location $(id="taxonomyLocation")

BigQuery verwendet Taxonomien, um hierarchische Gruppen von Policy-Tags zu bilden. Um Zugriffskontrollen auf BigQuery-Spalten anzuwenden, versehen Sie die Spalten mit Policy-Tags. Wie Sie Policy-Tags erstellen und die Zugriffskontrolle auf Spaltenebene einrichten, erfahren Sie <a href="https://cloud.google.com/bigquery/docs/column-level-security" target="_blank">hier</a>

Wenn Sie den Spalten einer Tabelle in BigQuery Policy-Tags zugewiesen haben, ruft OpenMetadata diese Tags ab und weist sie den jeweiligen Spalten zu.

In diesem Feld geben Sie den Standort bzw. die Region an, in der die Taxonomie erstellt wurde.
$$

$$section
### Usage Location $(id="usageLocation")

Standort, mit dem `INFORMATION_SCHEMA.JOBS_BY_PROJECT` abgefragt wird, um die Verwendungsdaten abzurufen. Sie können Multiregionen wie `us` oder `eu` angeben oder Ihre konkrete Region, etwa `us-east1`.

Multiregionen in Australien und Asien werden noch nicht unterstützt.
$$

$$section
### Cost Per TiB $(id="costPerTB")

Die Kosten (in USD) pro Tebibyte (TiB) verarbeiteter Daten bei der Verwendungsanalyse von BigQuery. Mit diesem Wert werden die Abfragekosten geschätzt, wenn Verwendungsmetriken aus `INFORMATION_SCHEMA.JOBS_BY_PROJECT` ausgewertet werden.

Diese Einstellung wirkt sich **nicht** auf die tatsächliche Abrechnung aus. Sie dient nur der internen Auswertung und Darstellung der geschätzten Kosten.

Ist kein Wert gesetzt, kann der Standardwert vom regulären On-Demand-Preis von BigQuery ausgehen (z. B. $5.00 pro TiB). Passen Sie den Wert aber an die mit Ihrer Organisation ausgehandelten Konditionen oder an Ihr Pauschalpreismodell an.

$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Target Service Account Email $(id="impersonateServiceAccount")

E-Mail-Adresse des Dienstkontos für den Identitätswechsel.
$$

$$section
### Lifetime $(id="lifetime")

Anzahl der Sekunden, die die delegierten Anmeldedaten gültig sein sollen.
$$

$$section
### Audience $(id="audience")

Audience des Google Security Token Service. Sie enthält den Ressourcennamen des Workload Identity Pools und die Kennung des Anbieters in diesem Pool.
$$

$$section
### Subject Token Type $(id="subjectTokenType")

Typ des Subject Tokens für den Google Security Token Service nach der Spezifikation für den OAuth-2.0-Token-Austausch.
$$

$$section
### Token URL $(id="tokenURL")

Endpunkt des Google Security Token Service für den Token-Austausch.
$$

$$section
### Credential Source $(id="credentialSource")

Dieses Objekt legt fest, wie die externen Anmeldedaten aus der lokalen Umgebung abgerufen werden, damit sie über den STS-Endpunkt gegen ein GCP-Zugriffstoken getauscht werden können.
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
### Default Stored Procedure Filter Pattern $(id="storedProcedureFilterPattern")
Regulärer Ausdruck, um nur gespeicherte Prozeduren einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$