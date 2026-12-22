# Metadaten

Konfiguration der Metadaten-Pipeline für Dashboard-Dienste.

## Konfiguration

$$section

### Filtermuster: Dashboards $(id="dashboardFilterPattern")

Dashboard-Filtermuster, mit denen Sie festlegen, ob Dashboards in die Metadatenerfassung einbezogen werden.

**Einschließen**: Dashboards gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Dashboards ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Dashboards werden ausgeschlossen.

Um zum Beispiel nur die Dashboards einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Dashboards gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Dashboards aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Dashboards werden eingeschlossen.

Um zum Beispiel alle Dashboards auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Filtermuster: Diagramme $(id="chartFilterPattern")

Mit Diagramm-Filtermustern legen Sie fest, ob Diagramme in die Metadatenerfassung einbezogen werden.

**Einschließen**: Diagramme gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Diagramme ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Diagramme werden ausgeschlossen.

Um zum Beispiel nur die Diagramme einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Diagramme gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Diagramme aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Diagramme werden eingeschlossen.

Um zum Beispiel alle Diagramme auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Filtermuster: Datenmodelle $(id="dataModelFilterPattern")

Mit Datenmodell-Filtermustern legen Sie fest, ob Datenmodelle in die Metadatenerfassung einbezogen werden.

**Einschließen**: Datenmodelle gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Datenmodelle ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Datenmodelle werden ausgeschlossen.

Um zum Beispiel nur die Datenmodelle einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Datenmodelle gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Datenmodelle aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Datenmodelle werden eingeschlossen.

Um zum Beispiel alle Datenmodelle auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Database Service Prefixes $(id="dbServicePrefixes")

Beim Verarbeiten von Dashboards und Diagrammen lässt sich auslesen, welche Tabellen für sie verwendet werden.

Um die Lineage zwischen den Quellen eines Dashboards und ihren Ursprungstabellen herzustellen, muss bekannt sein, wo diese Tabellen zu suchen sind.

Liste von Pfadpräfixen der Dienste für die Lineage-Zuordnung. Unterstützte Formate: 
**DBServiceName**
**DBServiceName.DatabaseName**
**DBServiceName.DatabaseName.SchemaName**
**DBServiceName.DatabaseName.SchemaName.TableName**
$$

$$section
### Query Parser Type $(id="type")

Wählen Sie den SQL-Parser für die Lineage-Extraktion:
- **Auto** (Standard): Versucht zuerst SqlGlot, weicht dann auf SqlFluff und danach auf SqlParse aus. Empfohlen für die besten Ergebnisse.
- **SqlGlot**: Leistungsstarker Parser mit guter Unterstützung für SQL-Dialekte. Weicht bei einem Fehler auf SqlParse aus.
- **SqlFluff**: Umfassender, aber langsamerer Parser mit starker Unterstützung für SQL-Dialekte. Weicht bei einem Fehler auf SqlParse aus.
$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$

$$section
### Include Owners $(id="includeOwners")

Mit dem Schalter `Include Owner` legen Sie fest, ob bei der Metadatenerfassung Eigentümer zur erfassten Entität hinzugefügt werden, wenn deren E-Mail-Adresse zu einem im OM-Server gespeicherten Benutzer passt. Existiert die erfasste Entität bereits und hat sie einen Eigentümer, wird dieser nicht überschrieben.
$$

$$section
### Include Tags  $(id="includeTags")

Mit dem Schalter „Include Tags“ legen Sie fest, ob Tags in die Metadatenerfassung einbezogen werden.
$$

$$section
### Include Data Models $(id="includeDataModels")

Mit dem Schalter „Include Tags“ legen Sie fest, ob Datenmodelle in die Metadatenerfassung einbezogen werden.
$$

$$section
### Mark Deleted Dashboard $(id="markDeletedDashboards")

Optionale Einstellung, um `dashboards` in OpenMetadata vorläufig zu löschen, wenn die `dashboards` in der Quelle gelöscht wurden. Nach dem Löschen werden alle mit diesem `dashboard` verbundenen Entitäten, etwa die Lineage, ebenfalls gelöscht.
$$

$$section
### Include Draft Dashboard $(id="includeDraftDashboard")

Option, um Dashboard-Entwürfe ein- oder auszuschließen. Standardmäßig werden Dashboard-Entwürfe eingeschlossen.
$$

$$section
### Include Custom Properties $(id="includeCustomProperties")

Option, um Dashboards quellspezifische benutzerdefinierte Eigenschaften hinzuzufügen, etwa die App-Aufrufe, den Status des letzten Laufs, die Laufzeit und die Aktualisierungszeit von Hex-Projekten. Die Definitionen der benutzerdefinierten Eigenschaften gelten für alle Dashboards in OpenMetadata, deshalb ist die Option standardmäßig deaktiviert.
$$

$$section
### Include Direct Chart Lineage $(id="includeDirectChartLineage")

Einige Konnektoren ziehen die Lineage direkt von den vorgelagerten Quellen eines Diagramms zum Diagramm, etwa vom Looker-Explore zum Diagramm oder von der Metabase-Tabelle zum Diagramm. Diese Option ist standardmäßig aktiviert. Deaktivieren Sie sie, um diese direkten Verbindungen und das Nachschlagen der Diagramme dafür zu überspringen. Die Lineage von diesen Quellen zum Dashboard und die Lineage vom Dashboard zum Diagramm werden weiterhin erstellt, sodass jedes Diagramm über sein Dashboard mit seinen Quellen verbunden bleibt.

Direkte Verbindungen aus früheren Läufen bleiben bestehen, außer `Override Lineage` ist aktiviert. Dann ersetzen die Verbindungen vom Dashboard zum Diagramm aus dem nächsten Lauf die Dashboard-Lineage, die zuvor für jedes Diagramm geschrieben wurde.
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
