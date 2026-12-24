# Metadaten

Konfiguration der Metadaten-Pipeline für Pipeline-Dienste.

## Konfiguration

$$section

### Filtermuster: Pipelines $(id="pipelineFilterPattern")

Mit Pipeline-Filtermustern legen Sie fest, ob Pipelines in die Metadatenerfassung einbezogen werden.

**Einschließen**: Pipelines gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Pipelines ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Pipelines werden ausgeschlossen.

Um zum Beispiel nur die Pipelines einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Pipelines gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Pipelines aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Pipelines werden eingeschlossen.

Um zum Beispiel alle Pipelines auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Database Service Name $(id="dbServiceNames")

Bei der Verarbeitung von Pipelines können wir Informationen über die Eingangs- und Ausgangstabellen extrahieren.

Um die Lineage zwischen den Eingangs- und Ausgangstabellen anzulegen, müssen wir wissen, wo nach diesen Tabellen gesucht werden soll.

Sie können eine Liste der Datenbankdienste angeben, in denen die Eingangs- und Ausgangstabellen liegen.
$$

$$section
### Include Lineage $(id="includeLineage")

Mit dem Schalter „Include Lineage“ legen Sie fest, ob bei der Metadatenerfassung die Lineage zwischen Pipelines und Datenquellen einbezogen wird.
$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$

$$section
### Include Tags $(id="includeTags")

Mit dem Schalter „Include Tags“ legen Sie fest, ob Tags in die Metadatenerfassung einbezogen werden.
$$

$$section
### Include UnDeployed Pipelines $(id="includeUnDeployedPipelines")

Mit dem Schalter „Include UnDeployed Pipelines“ legen Sie fest, ob bei der Metadatenerfassung nicht bereitgestellte Pipelines einbezogen werden.
$$

$$section
### Mark Deleted Pipelines $(id="markDeletedPipeline")

Optionale Einstellung, um `pipelines` in OpenMetadata vorläufig zu löschen, wenn die `pipelines` in der Quelle gelöscht werden. Nach dem Löschen werden alle zugehörigen Entitäten dieser `pipeline` wie Lineage usw. gelöscht.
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