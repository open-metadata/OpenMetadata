# Lineage

Lineage-Informationen aus Datenbankdiensten werden gewonnen, indem die gegen den Dienst ausgeführten Abfragen ausgelesen und geparst werden.

Je nach Dienst werden diese Abfragen aus Tabellen mit dem Abfrageverlauf gelesen, etwa `query_history` in Snowflake, oder bei Databricks und Athena über API-Aufrufe abgerufen.

$$note

Beachten Sie: Damit Lineage-Informationen gefunden werden, müssen die Tabellen zuerst über den Metadaten-Workflow in OpenMetadata angelegt sein. Wir gleichen die in den Abfragen erkannten Tabellennamen mit den Informationen in OpenMetadata ab.

$$

## Konfiguration

$$section
### Filtermuster: Datenbanken $(id="databaseFilterPattern")

Regex-Muster, um nur Datenbanken abzurufen, die dem Muster entsprechen. Damit schließen Sie bestimmte Datenbanken in die Lineage-Verarbeitung ein oder davon aus.
$$

$$section
### Filtermuster: Schemata $(id="schemaFilterPattern")

Regex-Muster, um nur Schemata abzurufen, die dem Muster entsprechen. Damit beschränken Sie die Lineage-Verarbeitung auf bestimmte Schemata in Ihren Datenbanken.
$$

$$section
### Filtermuster: Tabellen $(id="tableFilterPattern")

Regex-Muster, um Tabellen oder Ansichten, die dem Muster entsprechen, ein- oder auszuschließen.

**Hinweis:** Derzeit wird dieser Filter nur bei der Verarbeitung der Lineage von Ansichten angewendet, und zwar nur auf Ansichten. Er legt fest, welche Ansichten für die Lineage-Extraktion verarbeitet werden.
$$

$$section
### Filtermuster: Gespeicherte Prozeduren $(id="storedProcedureFilterPattern")

Regex-Muster, um nur gespeicherte Prozeduren abzurufen, die dem Muster entsprechen. Damit legen Sie fest, welche gespeicherten Prozeduren auf Lineage analysiert werden.
$$

$$section
### Enable Debug Log $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$

$$section
### Query Log Duration $(id="queryLogDuration")

Dieser Wert in **Tagen** filtert zurückliegende Abfragen. Ist heute zum Beispiel der `2023/04/19` und setzen wir den Wert auf 2, werden die Abfragen vom `2023/04/17` bis einschließlich `2023/04/19` aufgelistet. Der Standardwert ist 1 Tag.
$$

$$section
### Query Log File Path $(id="queryLogFilePath")

Einstellung für den Dateipfad der Abfrageprotokolle. Das ist nützlich, wenn Sie Abfragen aus einer Datei lesen möchten statt aus den Tabellen mit dem Abfrageverlauf der Datenbank.
$$

$$section
### Result Limit $(id="resultLimit")

Höchstzahl der Datensätze, die aus dem Abfrageverlauf verarbeitet werden. Der Wert wirkt so:

```sql
SELECT xyz FROM query_history limit <resultLimit>
```

Dieser Wert hat Vorrang vor `Query Log Duration`. Der Standardwert ist 1000.
$$

$$section
### Query Parsing Timeout Limit $(id="parsingTimeoutLimit")

Zeitlimit in Sekunden für das Parsen der SQL-Abfragen bei der Lineage-Analyse. Der Standardwert ist 300 Sekunden (5 Minuten).
$$

$$section
### Query Parser Type $(id="type")

Wählen Sie den SQL-Parser für die Lineage-Extraktion:
- **Auto** (Standard): Versucht zuerst SqlGlot, weicht dann auf SqlFluff und danach auf SqlParse aus. Empfohlen für die besten Ergebnisse.
- **SqlGlot**: Leistungsstarker Parser mit guter Unterstützung für SQL-Dialekte. Weicht bei einem Fehler auf SqlParse aus.
- **SqlFluff**: Umfassender, aber langsamerer Parser mit starker Unterstützung für SQL-Dialekte. Weicht bei einem Fehler auf SqlParse aus.
$$

$$section
### Filtering Condition $(id="filterCondition")

Für die Abfrageanalyse führen wir eine Abfrage auf der Tabelle mit dem Abfrageverlauf der jeweiligen Datenquelle aus und gewinnen daraus die Informationen zu Lineage und Verwendung. Dieses Feld ist nützlich, wenn Sie bestimmte Abfragen von dieser Analyse ausschließen möchten. Hier können Sie eine SQL-Bedingung angeben, die auf die Ergebnismenge des Abfrageverlaufs angewendet wird.

Zum Beispiel: `query_text not ilike '--- metabase query %'`

Weitere Beispiele für Filterbedingungen finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage/filter-query-set" target="_blank">diesem</a> Dokument.
$$

$$section
### Override View Lineage $(id="overrideViewLineage")

Mit dem Schalter `Override View Lineage` legen Sie fest, ob die vorhandene Lineage von Ansichten überschrieben wird. Ist er aktiviert, ersetzt neu gefundene Lineage die gesamte vorhandene Lineage der Ansichten. Der Standardwert ist `false`.
$$

$$section
### Process View Lineage $(id="processViewLineage")

Mit dem Schalter `Process View Lineage` legen Sie fest, ob die Lineage von Ansichten verarbeitet wird. Ist er aktiviert (Standard), analysiert OpenMetadata die Definitionen der Ansichten, um daraus Lineage-Informationen zu gewinnen. Der Standardwert ist `true`.
$$

$$section
### Process Query Lineage $(id="processQueryLineage")

Mit dem Schalter `Process Query Lineage` legen Sie fest, ob die Lineage aus dem Abfrageverlauf verarbeitet wird. Ist er aktiviert (Standard), analysiert OpenMetadata zurückliegende Abfragen, um Lineage-Beziehungen aufzubauen. Der Standardwert ist `true`.
$$

$$section
### Process Stored Procedure Lineage $(id="processStoredProcedureLineage")

Mit dem Schalter `Process Stored Procedure Lineage` legen Sie fest, ob die Lineage gespeicherter Prozeduren verarbeitet wird. Ist er aktiviert (Standard), analysiert OpenMetadata die gespeicherten Prozeduren, um daraus Lineage-Informationen zu gewinnen. Der Standardwert ist `true`.
$$

$$section
### Number of Threads $(id="threads")

Anzahl der Threads für die parallele Lineage-Erfassung. Ein höherer Wert kann die Verarbeitung beschleunigen, verbraucht aber mehr Ressourcen. Der Mindestwert ist 1. Der Standardwert ist `1`.
$$

$$section
### Process Cross Database Lineage $(id="processCrossDatabaseLineage")

Mit dem Schalter `Process Cross Database Lineage` legen Sie fest, ob die Lineage von Tabellen über verschiedene Datenbanken hinweg verarbeitet wird. Ist er aktiviert, kann OpenMetadata Lineage-Beziehungen zwischen Tabellen in verschiedenen Datenbanken verfolgen. Der Standardwert ist `false`.
$$

$$section
### Cross Database Service Names $(id="crossDatabaseServiceNames")

Liste der Namen von Datenbankdiensten, die bei der datenbankübergreifenden Lineage berücksichtigt werden. Die Liste ist erforderlich, wenn `Process Cross Database Lineage` aktiviert ist. Geben Sie die Namen der Dienste an, die in die datenbankübergreifende Lineage-Analyse einbezogen werden sollen.

Beispiel: `database_service_1`, `database_service_2`
$$

$$section
### Enable Temp Table Lineage $(id="enableTempTableLineage")

Mit dem Schalter `Enable Temp Table Lineage` wird die Lineage temporärer und transienter Tabellen verarbeitet (speziell für Snowflake). Ist er aktiviert, verfolgt OpenMetadata auch Lineage mit temporären Tabellen, die sonst übergangen würden. Der Standardwert ist `false`.
$$

$$section
### Incremental Lineage Processing $(id="incrementalLineageProcessing")

Mit dem Schalter `Incremental Lineage Processing` legen Sie fest, ob die Lineage inkrementell verarbeitet wird. Ist er aktiviert (Standard), verarbeitet OpenMetadata nur Abfragen, die seit dem letzten Lauf neu hinzugekommen sind oder sich geändert haben, und arbeitet dadurch schneller. Der Standardwert ist `true`.
$$