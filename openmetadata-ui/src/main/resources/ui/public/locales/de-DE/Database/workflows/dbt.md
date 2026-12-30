# Metadaten

Konfiguration der dbt-Pipeline.

## Konfiguration

$$section
### dbt Config Source $(id="dbtConfigSource")

Sie können eine von 5 Quellen wählen, aus denen die dbt-Dateien abgerufen werden:
1. **dbt Local Config**: Konfiguration, um die dbt-Dateien aus dem lokalen System abzurufen.
2. **dbt HTTP Config**: Konfiguration, um die dbt-Dateien von einem HTTP- oder Dateiserver abzurufen.
3. **dbt Cloud Config**: Konfiguration, um die dbt-Dateien über die APIs von dbt Cloud abzurufen.
4. **dbt S3 Config**: Konfiguration, um die dbt-Dateien aus S3 abzurufen.
5. **dbt GCS Config**: Konfiguration, um die dbt-Dateien aus GCP abzurufen.
$$

$$section
### dbt Local Config $(id="dbtLocalConfig")

In dieser Konfiguration rufen wir die dbt-Dateien `manifest.json`, `catalog.json` und `run_results.json` von demselben Host ab, auf dem der Erfassungsprozess läuft.
$$

$$section
#### dbt Catalog File Path $(id="dbtCatalogFilePath")

Diese Datei ist optional. Geben Sie den vollständigen Dateipfad der dbt-Datei `catalog.json` an, z. B. `/root/folder/catalog.json`.
$$

$$section
#### dbt Manifest File Path $(id="dbtManifestFilePath")

Diese Datei ist für die dbt-Erfassung erforderlich. Geben Sie den vollständigen Dateipfad der dbt-Datei `manifest.json` an, z. B. `/root/folder/manifest.json`.

$$

$$section
#### dbt Run Results File Path $(id="dbtRunResultsFilePath")

Diese Datei ist optional. Fehlt sie, werden dbt-Tests und ihre Ergebnisse nicht importiert.

Geben Sie den vollständigen Dateipfad der dbt-Datei `run_results.json` an, z. B. `/root/folder/run_results.json`.
$$

---

$$section
### dbt HTTP Config $(id="dbtHttpConfig")

In dieser Konfiguration rufen wir die dbt-Dateien `manifest.json`, `catalog.json` und `run_results.json` von einem HTTP- oder Dateiserver ab.

Liegen Ihre Dateien in einem öffentlichen Repository auf GitHub, können Sie die Raw-URL der Datei angeben, z. B. `https://raw.githubusercontent.com/dbtfiles/master/manifest.json`
$$

$$section
#### dbt Catalog HTTP Path $(id="dbtCatalogHttpPath")

Diese Datei ist optional. Geben Sie den vollständigen HTTP-Pfad der dbt-Datei `catalog.json` an, z. B. `https://localhost/files/catalog.json`.

$$

$$section
#### dbt Manifest HTTP Path $(id="dbtManifestHttpPath")

Diese Datei ist für die dbt-Erfassung erforderlich. Geben Sie den vollständigen HTTP-Pfad der dbt-Datei `manifest.json` an, z. B. `https://localhost/files/manifest.json`.
$$

$$section
#### dbt Run Results HTTP Path $(id="dbtRunResultsHttpPath")

Diese Datei ist optional. Fehlt sie, werden dbt-Tests und Testergebnisse nicht importiert

Geben Sie den vollständigen HTTP-Pfad der dbt-Datei `run_results.json` an, z. B. `https://localhost/files/run_results.json`.
$$

---

$$section
### dbt Cloud Config $(id="dbtCloudConfig")

In dieser Konfiguration rufen wir die dbt-Dateien `manifest.json`, `catalog.json` und `run_results.json` über die APIs von dbt Cloud ab.

Für das dbt-Cloud-Token ist mindestens die Berechtigung `Account Viewer` erforderlich.
$$

$$section
#### dbt Cloud Account ID $(id="dbtCloudAccountId")

Um Ihre dbt-Cloud-Konto-ID zu ermitteln, melden Sie sich im Browser bei dbt Cloud an. Notieren Sie die Zahl, die in der URL direkt auf den Pfadbestandteil „accounts“ folgt. Das ist Ihre Konto-ID.

Lautet die URL zum Beispiel `https://cloud.getdbt.com/#/accounts/1234/projects/6789/dashboard/`, ist die Konto-ID `1234`.
$$

$$section
#### dbt Cloud Authentication Token $(id="dbtCloudAuthToken")

Wie Sie ein API-Token für dbt Cloud erstellen, beschreibt die Dokumentation zur <a href="https://docs.getdbt.com/docs/dbt-cloud-apis/service-tokens" target="_blank">API von dbt Cloud</a>.
$$

$$section
#### dbt Cloud Project ID $(id="dbtCloudProjectId")

Gibt es in einem dbt-Cloud-Konto mehrere Projekte, geben Sie die ID des Projekts an, aus dem die Artefakte der dbt-Läufe extrahiert werden sollen.

Bleibt das Feld leer, werden die dbt-Artefakte aus dem letzten Lauf in dbt Cloud abgerufen.

Um Ihre Projekt-ID zu finden, melden Sie sich bei Ihrem dbt-Cloud-Konto an und wählen ein Projekt. Notieren Sie die URL, sie sieht etwa so aus: `https://cloud.getdbt.com/#/accounts/1234/settings/projects/6789/`. Die Projekt-ID ist `6789`.

Der eingegebene Wert muss eine Zahl (`numeric`) sein.
$$

$$section
#### dbt Cloud Job IDs $(id="dbtCloudJobId")

Kommagetrennte IDs der dbt-Cloud-Jobs, aus denen die Artefakte der dbt-Läufe extrahiert werden, z. B. `553344,553345`. Erfasst werden die Artefakte des letzten abgeschlossenen Laufs jedes Jobs. Artefakte von Jobs in derselben Umgebung werden zusammengeführt.

Bleibt das Feld leer, werden die dbt-Artefakte aus dem letzten Lauf in dbt Cloud abgerufen, außer **Ingest From All Jobs** ist aktiviert.

Notieren Sie nach dem Anlegen eines dbt-Jobs die URL, sie sieht etwa so aus: `https://cloud.getdbt.com/#/accounts/1234/projects/6789/jobs/553344/`. Die Job-ID ist `553344`.

Die eingegebenen Werte müssen Zahlen (`numeric`) sein.
$$

$$section
#### dbt Cloud Ingest From All Jobs $(id="dbtCloudIngestAllJobs")

Sind keine Job-IDs gesetzt, werden die dbt-Artefakte nicht nur aus dem letzten Lauf abgerufen, sondern aus dem letzten abgeschlossenen Lauf jedes Jobs des Projekts (oder des ganzen Kontos, wenn keine Projekt-ID gesetzt ist).

CI-Jobs werden übersprungen, weil ihre Läufe in temporäre Schemata für Pull Requests schreiben. Die Artefakte von Jobs in derselben dbt-Cloud-Umgebung werden zusammengeführt, ein Modell behält also das kompilierte SQL und den Katalog des Jobs, der es gebaut hat. Jobs ohne abgeschlossenen Lauf werden übersprungen. Jeder andere Fehler bei einem Job, etwa ein letzter Lauf, der vor dem Schreiben eines Manifests fehlgeschlagen ist, lässt die Umgebung dieses Jobs aus (damit ihre Modelle nicht mit unvollständigen Daten überschrieben werden) und lässt die Erfassung fehlschlagen, sobald die übrigen Umgebungen erfasst sind.

Diese Option wird ignoriert, wenn Job-IDs gesetzt sind.
$$

$$section
#### dbt Cloud URL $(id="dbtCloudUrl")

URL für die Verbindung zu Ihrer dbt-Cloud-Instanz. Dieses Feld ist erforderlich.

Gängige dbt-Cloud-URLs:
- **Multi-tenant (US)**: `https://cloud.getdbt.com`
- **Multi-tenant (EMEA)**: `https://emea.dbt.com`
- **Single-tenant**: Ihre eigene dbt-Cloud-URL

Prüfen Sie Ihre dbt-Cloud-URL in der Adresszeile des Browsers, während Sie bei dbt Cloud angemeldet sind.

Eine vollständige Liste der Zugriffs-URLs von dbt Cloud nach Region finden Sie in der Dokumentation <a href="https://docs.getdbt.com/docs/cloud/about-cloud/access-regions-ip-addresses" target="_blank">dbt Cloud Regions & IP Addresses</a>.
$$

---

$$section
### dbt S3 Config $(id="dbtS3Config")

In dieser Konfiguration rufen wir die dbt-Dateien `manifest.json`, `catalog.json` und `run_results.json` aus einem S3-Bucket ab.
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

---

$$section
### dbt GCS Config $(id="dbtGcsConfig")

In dieser Konfiguration rufen wir die dbt-Dateien `manifest.json`, `catalog.json` und `run_results.json` aus einem GCS-Bucket ab.

Wie Sie die Schlüssel für das Dienstkonto erstellen und herunterladen, lesen Sie in <a href="https://cloud.google.com/iam/docs/keys-create-delete#iam-service-account-keys-create-console" target="_blank">dieser</a> Dokumentation.
$$

$$section
### GCS Credentials Path $(id="GCSCredentialsPath")

Geben Sie den Pfad der Datei an, die die Schlüssel des GCP-Dienstkontos enthält.
$$

$$section
### Credentials Type $(id="type")

Der Kontotyp gibt die Art des Google-Cloud-Kontos an. Sie finden ihn als Wert des Schlüssels `type` in der Schlüsseldatei des Dienstkontos.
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

---

$$section
### dbt Bucket Name $(id="dbtBucketName")

Name des Buckets, in dem die dbt-Dateien liegen.

- Liegen die dbt-Dateien bei S3 unter der URL `s3://bucket-name/main-dir/dbt-files/`, tragen Sie `bucket-name` in das Feld ein.

- Liegen die dbt-Dateien bei GCS unter dem Pfad `bucket-name/main-dir/dbt_files`, tragen Sie `bucket-name` in das Feld ein.

$$

$$section
### dbt Object Prefix $(id="dbtObjectPrefix")

Pfad des Ordners, in dem die dbt-Dateien liegen.

- Liegen die dbt-Dateien bei S3 unter der URL `s3://bucket-name/main-dir/dbt-files/`, tragen Sie `main-dir/dbt-files/` in das Feld ein.

- Liegen die dbt-Dateien bei GCS unter dem Pfad `bucket-name/main-dir/dbt_files`, tragen Sie `main-dir/dbt-files` in das Feld ein.
$$

$$section
### dbt Tags Classification Name $(id="dbtClassificationName")

Name der Klassifizierung, unter der die dbt-Tags angelegt werden, wenn die Option `Include dbt Tags` aktiviert ist.

Standardmäßig lautet der Name der Klassifizierung `dbtTags`.
$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$


$$section
### Search Tables Across Databases Services $(id="searchAcrossDatabases")

Legt fest, ob bei der dbt-Metadatenerfassung über Datenbankdienste hinweg nach Tabellen gesucht wird.
Ist die Option aktiviert, sucht OpenMetadata Tabellen zuerst im selben Datenbankdienst. Werden sie dort nicht gefunden, sucht es in allen Datenbankdiensten.

Ist die Option deaktiviert, beschränkt sich die Suche auf die Tabellen im selben Datenbankdienst.
$$

$$section
### Catalog Mapping $(id="catalogMapping")

Verwenden Sie diese Einstellung, wenn die Engine, auf der dbt läuft, eine Datenbank anders benennt, als sie in OpenMetadata erfasst wurde. Zum Beispiel schreibt dbt-trino den Namen des Trino-Katalogs (`bq_catalog`) in das dbt-Manifest, während der BigQuery-Konnektor dieselben Tabellen unter der GCP-Projekt-ID (`my-gcp-project`) erfasst.

Legen Sie je Katalog einen Eintrag an: Der Schlüssel ist der Datenbankname im dbt-Manifest, der Wert der Datenbankname in OpenMetadata, z. B. `bq_catalog` → `my-gcp-project`. Beim Abgleich der Schlüssel wird die Groß- und Kleinschreibung ignoriert.

Tabellen eines zugeordneten Katalogs werden in jedem Datenbankdienst unter der zugeordneten Datenbank gesucht, unabhängig davon, ob `Search Tables Across Databases Services` aktiviert ist. Wird dort keine Tabelle gefunden, wird wie bisher die Datenbank aus dem Manifest verwendet.
$$

$$section
### Update Descriptions $(id="dbtUpdateDescriptions")

Diese Option aktualisiert die Beschreibungen von Tabellen und Spalten in OpenMetadata mit den Beschreibungen aus dbt.

Ist die Option deaktiviert, werden anhand des dbt-Manifests nur die Beschreibungen von Tabellen und Spalten aktualisiert, die noch keine Beschreibung haben.

Ist die Option dagegen aktiviert, werden die Beschreibungen aller Tabellen und Spalten im dbt-Manifest in OpenMetadata aktualisiert.
$$

$$section
### Update Owners $(id="dbtUpdateOwners")

Diese Option aktualisiert die Eigentümer von Tabellen in OpenMetadata mit den Eigentümern aus dbt.

Ist die Option deaktiviert, werden anhand des dbt-Manifests nur bei Tabellen ohne Eigentümer die Eigentümer gesetzt.

Ist die Option dagegen aktiviert, werden die Eigentümer aller Tabellen und Spalten im dbt-Manifest in OpenMetadata aktualisiert.
$$

$$section
### Include dbt Tags $(id="includeTags")

Legt fest, ob die Tag-Metadaten aus dbt abgerufen werden.

Ist die Option aktiviert, ruft OpenMetadata die Tags von Tabellen und Spalten aus der dbt-Datei `manifest.json` ab und weist sie den entsprechenden Tabellen in OpenMetadata zu.
$$


$$section
### Query Parsing Timeout Limit $(id="parsingTimeoutLimit")

Geben Sie das Zeitlimit für das Parsen der SQL-Abfragen an, mit denen die Lineage-Analyse durchgeführt wird.
$$

$$section
### Anzahl der Wiederholungen $(id="retries")

Wie oft der Workflow wiederholt wird, wenn er mit einem Fehler endet.
$$

$$section
### Fehler beim Ausführen anzeigen $(id="raiseOnError")

Den Workflow als fehlgeschlagen markieren oder das Auslösen von Ausnahmen vermeiden.
$$