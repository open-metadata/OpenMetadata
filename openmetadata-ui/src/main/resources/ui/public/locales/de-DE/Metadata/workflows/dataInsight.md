# Data-Insight-Erfassung

Konfiguration der Data-Insight-Erfassungspipeline.


Weitere Informationen zur Data-Insight-Erfassung finden Sie in der <a href="https://docs.open-metadata.org/how-to-guides/data-insights/ingestion" target="_blank">Dokumentation</a>.

$$section

### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Standard-Protokollierungsstufe auf Debug. Diese Protokolle können Sie später in Airflow einsehen.
$$

$$section

### CA Certificates $(id="caCerts")

Der Pfad zum Zertifikat muss in der Konfiguration angegeben werden. Es muss ein lokaler Pfad im Ingestion-Container sein.
$$

$$section

### Region Name $(id="regionName")

Der Regionsname ist erforderlich, wenn AWS-Anmeldedaten verwendet werden.

Jede AWS-Region ist ein eigenes geografisches Gebiet, in dem AWS Rechenzentren bündelt (<a href="https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.RegionsAndAvailabilityZones.html" target="_blank">Dokumentation</a>).

Da AWS Instanzen in mehreren Regionen haben kann, müssen wir wissen, zu welcher Region der Dienst gehört, den Sie erreichen möchten.
$$

$$section

### Timeout $(id="timeout")

Zeitüberschreitung der Verbindung.
$$

$$section

### Use AWS Credentials $(id="useAwsCredentials")

Gibt an, ob beim Verbinden mit OpenSearch in AWS die AWS-Anmeldedaten verwendet werden.
$$

$$section

### Verify Certificates $(id="useSSL")

Gibt an, ob beim Verbinden mit Elasticsearch SSL verwendet wird. Standardmäßig werden die SSL-Einstellungen ignoriert.
$$

$$section

### Enable Debug Logs $(id="verifyCerts")

Gibt an, ob bei einer SSL-Verbindung zu Elasticsearch die Zertifikate geprüft werden. Standardmäßig wird das ignoriert und ist auf true gesetzt. Stellen Sie sicher, dass Sie die Zertifikate in der Eigenschaft `CA Certificates` übergeben.
$$

$$section
### Anzahl der Wiederholungen $(id="retries")

Wie oft der Workflow wiederholt wird, wenn er mit einem Fehler endet.
$$

$$section
### Fehler beim Ausführen anzeigen $(id="raiseOnError")

Den Workflow als fehlgeschlagen markieren oder das Auslösen von Ausnahmen vermeiden.
$$