# Elasticsearch-Neuindexierung

Konfiguration der Pipeline für die Elasticsearch-Neuindexierung.

$$section

### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Standard-Protokollierungsstufe auf Debug. Diese Protokolle können Sie später in Airflow einsehen.
$$

$$section

### Batch Size $(id="batchSize")

Höchstzahl der Entitäten, die in einem Durchlauf gemeinsam verarbeitet werden.
$$

$$section

### Search Index Mapping Language $(id="searchIndexMappingLanguage")

Wählen Sie die Standardsprache für die Neuindexierung der Suche.
$$

$$section

### Recreate Index $(id="recreateIndex")

Wenn aktiviert, löscht diese Option die vorhandenen Indizes und legt sie neu an.
$$

$$section
### Anzahl der Wiederholungen $(id="retries")

Wie oft der Workflow wiederholt wird, wenn er mit einem Fehler endet.
$$

$$section
### Fehler beim Ausführen anzeigen $(id="raiseOnError")

Den Workflow als fehlgeschlagen markieren oder das Auslösen von Ausnahmen vermeiden.
$$