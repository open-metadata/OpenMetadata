# Metadaten

Konfiguration der Metadaten-Pipeline für Messaging-Dienste.

## Konfiguration

$$section

### Filtermuster: Topics $(id="topicFilterPattern")

Mit Topic-Filtermustern legen Sie fest, ob Topics in die Metadatenerfassung einbezogen werden.

**Einschließen**: Topics gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Topics ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Topics werden ausgeschlossen.

Um zum Beispiel nur die Topics einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Topics gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Topics aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Topics werden eingeschlossen.

Um zum Beispiel alle Topics auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Ingest Sample Data $(id="generateSampleData")

Mit dem Schalter „Ingest Sample Data“ legen Sie fest, ob bei der Metadatenerfassung Beispieldaten erfasst werden.
$$

$$section
### Sample Data Count $(id="sampleDataCount")

Anzahl der Nachrichten, die beim Erfassen von Beispieldaten aus jedem Topic gelesen werden. Standard ist 10, höchstens 1000.

Es zählen nur Nachrichten, die sich lesen lassen: Tombstones, Consumer-Fehler und Inhalte, die sich nicht dekodieren lassen, werden übersprungen. Das Lesen eines Topics endet vorzeitig, wenn es keine weiteren Nachrichten gibt, ein dünn befülltes oder leeres Topic liefert also weniger Nachrichten. Kafka und Redpanda beenden das Abfragen eines Topics außerdem nach 10 Sekunden. Diese Grenze gilt je Topic, nicht für den ganzen Workflow. Aus Pub/Sub-Topics werden keine Beispieldaten gelesen.
$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$

$$section
### Mark Deleted Topics $(id="markDeletedTopics")

Optionale Einstellung, um `topics` in OpenMetadata vorläufig zu löschen, wenn die `topics` in der Quelle gelöscht werden. Nach dem Löschen werden alle zugehörigen Entitäten dieses `topic` wie Lineage usw. gelöscht.
$$

$$section
### Override Metadata $(id="overrideMetadata")

Mit dem Schalter `Override Metadata` legen Sie fest, ob die vorhandenen Metadaten im OpenMetadata-Server durch die aus der Quelle abgerufenen Metadaten überschrieben werden.

Ist der Schalter `enabled`, überschreiben und ersetzen die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten in OpenMetadata.

Ist der Schalter `disabled`, überschreiben die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten im OpenMetadata-Server nicht. In diesem Fall werden nur die Felder aktualisiert, die in OpenMetadata noch keinen Wert haben.

Das gilt für Felder wie Beschreibung, Tags, Eigentümer und Anzeigename

$$

$$section
### Anzahl der Wiederholungen $(id="retries")

Wie oft der Workflow wiederholt wird, wenn er mit einem Fehler endet.
$$

$$section
### Fehler beim Ausführen anzeigen $(id="raiseOnError")

Den Workflow als fehlgeschlagen markieren oder das Auslösen von Ausnahmen vermeiden.
$$