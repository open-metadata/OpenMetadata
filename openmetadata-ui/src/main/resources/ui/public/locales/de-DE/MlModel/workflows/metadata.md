# Metadaten

Konfiguration der Metadaten-Pipeline für ML-Modelle.

## Konfiguration

$$section

### Filtermuster: ML-Modelle $(id="mlModelFilterPattern")

Filtermuster für ML-Modelle, mit denen Sie festlegen, ob ML-Modelle in die Metadatenerfassung einbezogen werden.

**Einschließen**: ML-Modelle gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle ML-Modelle ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen ML-Modelle werden ausgeschlossen.

Um zum Beispiel nur die ML-Modelle einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: ML-Modelle gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle ML-Modelle aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen ML-Modelle werden eingeschlossen.

Um zum Beispiel alle ML-Modelle auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$

$$section
### Mark Deleted Ml Model $(id="markDeletedMlModels")

Optionale Einstellung, um ML-Modelle in OpenMetadata vorläufig zu löschen, wenn die Modelle in der Quelle gelöscht werden. Nach dem Löschen werden alle zugehörigen Entitäten dieses ML-Modells wie Lineage usw. gelöscht.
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