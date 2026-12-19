# Metadaten

Konfiguration der Metadaten-Pipeline für Datenbankdienste.

## Konfiguration

$$section
### Filtermuster: Datenbanken $(id="databaseFilterPattern")

Datenbank-Filtermuster, mit denen Sie festlegen, ob Datenbanken in die Metadatenerfassung einbezogen werden.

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
### Filtermuster: Gespeicherte Prozeduren $(id="storedProcedureFilterPattern")

Mit Filtermustern für gespeicherte Prozeduren legen Sie fest, ob gespeicherte Prozeduren in die Metadatenerfassung einbezogen werden.

**Einschließen**: Gespeicherte Prozeduren gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle gespeicherten Prozeduren ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen gespeicherten Prozeduren werden ausgeschlossen.

Um zum Beispiel nur die gespeicherten Prozeduren einzuschließen, deren Name mit dem Wort `sp_` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^sp_.*` ein.

**Ausschließen**: Gespeicherte Prozeduren gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle gespeicherten Prozeduren aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen gespeicherten Prozeduren werden eingeschlossen.

Um zum Beispiel alle gespeicherten Prozeduren auszuschließen, deren Name das Wort `temp` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*temp.*` ein.
$$

$$section
### Use FQN For Filtering $(id="useFqnForFiltering")

Setzen Sie dieses Flag, wenn die Filter auf vollständig qualifizierte Namen (z. B. `service_name.db_name.schema_name.table_name`) statt auf den reinen Namen des Daten-Assets (z. B. `table_name`) angewendet werden sollen.

Dieses Flag ist nützlich, wenn Sie Schemata mit gleichem Namen in mehreren Datenbanken oder Tabellen mit gleichem Namen in verschiedenen Schemata haben und nur eines davon herausfiltern möchten. 

Weitere Beispiele zur Verwendung dieses Felds finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/table#table-filter-patterns" target="_blank">diesem</a> Dokument.

$$

$$section
### Include Views $(id="includeViews")

Mit dem Schalter `Include Views` legen Sie fest, ob Ansichten in die Metadatenerfassung einbezogen werden.

$$

$$section
### Include Tags  $(id="includeTags")

Mit dem Schalter `Include Tags` legen Sie fest, ob Tags in die Metadatenerfassung einbezogen werden.

$$

$$section
### Override Metadata $(id="overrideMetadata")

Mit dem Schalter `Override Metadata` legen Sie fest, ob die vorhandenen Metadaten im OpenMetadata-Server durch die aus der Quelle abgerufenen Metadaten überschrieben werden.

Ist der Schalter `enabled`, überschreiben und ersetzen die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten in OpenMetadata.

Ist der Schalter `disabled`, überschreiben die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten im OpenMetadata-Server nicht. In diesem Fall werden nur die Felder aktualisiert, die in OpenMetadata noch keinen Wert haben.

Das gilt für Felder wie Beschreibung, Tags, Eigentümer und Anzeigename

$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$

$$section
### Mark Deleted Tables $(id="markDeletedTables")

Diese optionale Einstellung aktiviert die **vorläufige Löschung** von Tabellen während der Erfassung. Ist sie aktiviert, werden nur Tabellen vorläufig gelöscht, die in der Quelle gelöscht wurden, und das gilt NUR für das Schema, das die Pipeline gerade erfasst.

Zugehörige Entitäten wie Test-Suiten oder Lineage-Informationen, die mit diesen Tabellen verknüpft waren, werden ebenfalls gelöscht.

Einige Beispiele, in denen Tabellen bei aktiviertem Flag vorläufig gelöscht werden:

- Wurden keine Filter angewendet, aber eine Tabelle in der Datenquelle gelöscht, wird dieselbe Tabelle auch in OpenMetadata vorläufig gelöscht.
- Haben Sie ein Schema-Filtermuster angewendet, das `SchemaA` einschließt, wird jede in `SchemaA` gelöschte Tabelle auch in Openmetadata vorläufig gelöscht.
- Wurde `TableA` bereits in OpenMetadata erfasst und wenden Sie später ein Tabellen-Filtermuster an, das `TableA` ausschließt, wird `TableA` in OpenMetadata vorläufig gelöscht.

Einige Beispiele, in denen Tabellen bei aktiviertem Flag **NICHT** vorläufig gelöscht werden:

- Haben Sie `SchemaA` und `SchemaB` bereits in OpenMetadata erfasst und wenden später ein Schema-Filtermuster an, das `SchemaB` ausschließt, wird keine Tabelle aus `SchemaB` gelöscht.
- Haben Sie `SchemaA` und `SchemaB` bereits in OpenMetadata erfasst und für diese Erfassungspipeline ein Schema-Filtermuster angewendet, das nur `SchemaA` einschließt, wird keine in `SchemaB` gelöschte Tabelle gelöscht (weil es bei dieser Erfassung ignoriert wird).

In solchen Fällen können Sie die Tabelle bzw. das Schema manuell in der Oberfläche löschen.

$$

$$section
### Mark Deleted Stored Procedures $(id="markDeletedStoredProcedures")
Diese optionale Einstellung aktiviert die **vorläufige Löschung** von gespeicherten Prozeduren während der Erfassung. Ist sie aktiviert, werden nur gespeicherte Prozeduren vorläufig gelöscht, die in der Quelle gelöscht wurden, und das gilt NUR für das Schema, das die Pipeline gerade erfasst.

Zugehörige Entitäten wie Test-Suiten oder Lineage-Informationen, die mit diesen gespeicherten Prozeduren verknüpft waren, werden ebenfalls gelöscht.

Einige Beispiele, in denen gespeicherte Prozeduren bei aktiviertem Flag vorläufig gelöscht werden:

- Wurden keine Filter angewendet, aber eine gespeicherte Prozedur in der Datenquelle gelöscht, wird dieselbe gespeicherte Prozedur auch in OpenMetadata vorläufig gelöscht.
- Haben Sie ein Schema-Filtermuster angewendet, das `SchemaA` einschließt, wird jede in `SchemaA` gelöschte gespeicherte Prozedur auch in Openmetadata vorläufig gelöscht.
- Wurde `StoredProcedureA` bereits in OpenMetadata erfasst und wenden Sie später ein Filtermuster für gespeicherte Prozeduren an, das `StoredProcedureA` ausschließt, wird `StoredProcedureA` in OpenMetadata vorläufig gelöscht.

Einige Beispiele, in denen gespeicherte Prozeduren bei aktiviertem Flag **NICHT** vorläufig gelöscht werden:

- Haben Sie `SchemaA` und `SchemaB` bereits in OpenMetadata erfasst und wenden später ein Schema-Filtermuster an, das `SchemaB` ausschließt, wird keine gespeicherte Prozedur aus `SchemaB` gelöscht.
- Haben Sie `SchemaA` und `SchemaB` bereits in OpenMetadata erfasst und für diese Erfassungspipeline ein Schema-Filtermuster angewendet, das nur `SchemaA` einschließt, wird keine in `SchemaB` gelöschte gespeicherte Prozedur gelöscht (weil es bei dieser Erfassung ignoriert wird).

In solchen Fällen können Sie die gespeicherte Prozedur bzw. das Schema manuell in der Oberfläche löschen.

$$

$$section
### View Definition Parsing Timeout Limit $(id="viewParsingTimeoutLimit")

Geben Sie das Zeitlimit für das Parsen der SQL-Abfragen in Ansichtsdefinitionen an, mit denen die Lineage-Analyse durchgeführt wird.
$$

$$section
### Max Schema Inference Depth $(id="maxSchemaInferenceDepth")

Maximale Verschachtelungstiefe der Unterelemente einer Spalte, die die Erfassung aus JSON-Stichprobenwerten ableitet. Die direkten Unterelemente einer Spalte haben die Tiefe 1.

Tiefere Unterelemente werden nicht erfasst. Eine Spalte an der Grenze behält ihren Datentyp (etwa `JSON` oder `ARRAY`), aber keine Unterelemente. Mit `0` werden überhaupt keine abgeleiteten Unterelemente behalten. Lassen Sie das Feld leer, wenn es keine Grenze geben soll.

Gilt für JSON-Objekte aus Stichproben von Datalake-Dateien (JSON, JSON Lines sowie CSV- oder TSV-Zellen mit JSON-Objekten), für NoSQL-Dokumente (MongoDB, Couchbase, DynamoDB, Bigtable) und für JSON-Spalten, die mit `Extract JSON Schema` gelesen werden. Dort wird das gespeicherte JSON-Schema auf dieselbe Weise begrenzt. Deklarierte Schemata (JSON-Schema-Dateien, Avro-, Parquet-, Iceberg- oder Delta-Metadaten) werden nie begrenzt.

Entfernt die Grenze Unterelemente, meldet der Lauf je Tabelle eine Warnung, die die betroffenen Spalten nennt.
$$

$$section
### Max Children Per Column $(id="maxChildrenPerColumn")

Höchstzahl direkter Unterelemente, die für eine aus JSON-Stichprobenwerten abgeleitete Spalte behalten werden, auf jeder Verschachtelungsebene.

Hat eine Spalte mehr Unterelemente, werden diejenigen behalten, deren Namen in Codepunkt-Reihenfolge zuerst kommen, und zwar in ihrer ursprünglichen Reihenfolge. Die Auswahl hängt nicht von der Reihenfolge der Stichprobendatensätze ab. Wiederholte Läufe behalten also dieselben Unterelemente und erzeugen keine neuen Entitätsversionen. Mit `0` werden überhaupt keine abgeleiteten Unterelemente behalten. Lassen Sie das Feld leer, wenn es keine Grenze geben soll.

Zusammen mit `Max Schema Inference Depth` begrenzt dieses Feld jeden abgeleiteten Baum auf so viele Unterelemente je Spalte und so viele Ebenen. Es gilt für dieselben Quellen und meldet seine Warnungen auf dieselbe Weise.
$$

$$section
### Anzahl der Wiederholungen $(id="retries")

Wie oft der Workflow wiederholt wird, wenn er mit einem Fehler endet.
$$

$$section
### Fehler beim Ausführen anzeigen $(id="raiseOnError")

Den Workflow als fehlgeschlagen markieren oder das Auslösen von Ausnahmen vermeiden.
$$