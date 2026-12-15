# Automatische Klassifizierung

Konfiguration der Pipeline für die automatische Klassifizierung.

Diese Pipeline erfasst vor allem Beispieldaten aus Ihren Quellen und klassifiziert Ihre Daten mithilfe von NLP-Modellen
automatisch nach PII (personenbezogenen Daten) und anderen sensiblen Informationen.

## Konfiguration

$$section
### Filtermuster: Datenbanken $(id="databaseFilterPattern")

Datenbank-Filtermuster, mit denen Sie festlegen, ob eine Datenbank in die Metadatenerfassung einbezogen wird.

**Einschließen**: Datenbanken gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Datenbanken ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Datenbanken werden ausgeschlossen.

Um zum Beispiel nur die Datenbanken einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Datenbanken gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Datenbanken aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Datenbanken werden eingeschlossen.

Um zum Beispiel alle Datenbanken auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Datenbank-Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Filtermuster: Schemata $(id="schemaFilterPattern")

Mit Schema-Filtermustern legen Sie fest, ob Schemata in die Metadatenerfassung einbezogen werden.

**Einschließen**: Schemata gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Schemata ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Schemata werden ausgeschlossen.

Um zum Beispiel nur die Schemata einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Schemata gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Schemata aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Schemata werden eingeschlossen.

Um zum Beispiel alle Schemata auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Schema-Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Filtermuster: Tabellen $(id="tableFilterPattern")

Mit Tabellen-Filtermustern legen Sie fest, ob Tabellen in die Metadatenerfassung einbezogen werden.

**Einschließen**: Tabellen gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Tabellen ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Tabellen werden ausgeschlossen.

Um zum Beispiel nur die Tabellen einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Tabellen gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Tabellen aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Tabellen werden eingeschlossen.

Um zum Beispiel alle Tabellen auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Tabellen-Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/table#table-filter-patterns" target="_blank">diesem</a> Dokument.
$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$

$$section
### Include Views $(id="includeViews")
Wenn aktiviert, berechnet der Profiler Metriken auch für Entitäten vom Typ Ansicht. Das kann die Leistung des Profilers beeinträchtigen.
$$

$$section
### Use FQN For Filtering Views $(id="useFqnForFiltering")
Setzen Sie dieses Flag, wenn die Filter auf vollständig qualifizierte Namen (z. B. `service_name.db_name.schema_name.table_name`) angewendet werden sollen statt auf den reinen Namen des Assets (z. B. `table_name`).

Dieses Flag ist nützlich, wenn Sie Schemata mit gleichem Namen in mehreren Datenbanken oder Tabellen mit gleichem Namen in verschiedenen Schemata haben und nur eines davon herausfiltern möchten.

Weitere Beispiele zur Verwendung dieses Felds finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/table#table-filter-patterns" target="_blank">diesem</a> Dokument.
$$


$$section
### Store Sample Data $(id="storeSampleData")

Mit dem Schalter „Store Sample Data“ legen Sie fest, ob im Workflow für die automatische Klassifizierung Beispieldaten gespeichert werden. Ist er aktiviert, werden standardmäßig 50 Zeilen erfasst. Die Zeilenzahl können Sie im Abschnitt „DatabaseServiceProfilerPipeline Advanced Config“ ändern (Einstellung `Sample Data Rows Count`).

Ist er deaktiviert, speichert OpenMetadata keine Beispieldaten, verwendet sie aber weiterhin während der Ausführung, um die automatische Klassifizierung zu berechnen.
$$

$$section
### Enable Auto Classification $(id="enableAutoClassification")

Mit dem Schalter „Enable Auto Classification“ legen Sie fest, ob Spalten, die sensible Informationen enthalten könnten, automatisch mit Tags versehen werden.

Mit der Einstellung `Confidence` legen Sie das Konfidenzniveau fest, mit dem die Tags für eine Spalte abgeleitet werden.
$$

$$section
### PII Inference Confidence Level $(id="confidence")
Konfidenzniveau, mit dem abgeleitet wird, ob die Klassifizierung auf eine Spalte angewendet werden soll (zwischen 0 und 100). Ein Wert näher an 100 führt zu weniger falsch positiven, aber möglicherweise mehr falsch negativen Ergebnissen.
$$

$$section
### Sample Data Rows Count $(id="sampleDataCount")
Anzahl der Zeilen, die erfasst werden, wenn der Schalter `Ingest Sample Data` aktiviert ist. Der Standardwert ist 50.
$$
