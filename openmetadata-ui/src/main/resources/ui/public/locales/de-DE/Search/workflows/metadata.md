# Metadaten

Konfiguration der Metadaten-Pipeline für Datenbankdienste.

## Konfiguration

$$section
### Filtermuster: Suchindizes $(id="searchIndexFilterPattern")

Filtermuster für Suchindizes, mit denen Sie festlegen, ob Suchindizes in die Metadatenerfassung einbezogen werden.

**Einschließen**: Suchindizes gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Suchindizes ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Suchindizes werden ausgeschlossen.

Um zum Beispiel nur die Suchindizes einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Suchindizes gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Suchindizes aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Suchindizes werden eingeschlossen.

Um zum Beispiel alle Suchindizes auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$


$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$


$$section
### Mark Deleted Search Indexes $(id="markDeletedSearchIndexes")

Optionale Einstellung, um `search indexes` in OpenMetadata vorläufig zu löschen, wenn die `search indexes` in der Quelle gelöscht werden. Nach dem Löschen werden alle zugehörigen Entitäten dieses `search index` wie Lineage usw. gelöscht.
$$

$$section
### Include Sample Data $(id="includeSampleData")

Mit dem Schalter „Ingest Sample Data“ legen Sie fest, ob bei der Metadatenerfassung Beispieldaten erfasst werden.
$$

$$section
### Override Metadata $(id="overrideMetadata")

Mit dem Schalter `Override Metadata` legen Sie fest, ob die vorhandenen Metadaten im OpenMetadata-Server durch die aus der Quelle abgerufenen Metadaten überschrieben werden.

Ist der Schalter `enabled`, überschreiben und ersetzen die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten in OpenMetadata.

Ist der Schalter `disabled`, überschreiben die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten im OpenMetadata-Server nicht. In diesem Fall werden nur die Felder aktualisiert, die in OpenMetadata noch keinen Wert haben.

Das gilt für Felder wie Beschreibung, Tags, Eigentümer und Anzeigename

$$

$$section
### Include Index Template $(id="includeIndexTemplate")

Mit dem Schalter `Include Index Template` legen Sie fest, ob Metadaten zu Indexvorlagen aus der Quelle erfasst werden.

Ist der Schalter `enabled`, werden Metadaten zu Indexvorlagen aus der Quelle erfasst.

Ist der Schalter `disabled`, werden keine Metadaten zu Indexvorlagen aus der Quelle erfasst.

$$

$$section
### Sample Size $(id="sampleSize")

Wenn Beispieldaten einbezogen werden, werden standardmäßig 10 Datensätze erfasst. Mit diesem Feld können Sie die Menge der Beispieldaten anpassen.
$$

