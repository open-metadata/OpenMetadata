# Verwendung

Informationen zur Verwendung von Datenbankdiensten gewinnen wir, indem wir die gegen den Dienst ausgeführten Abfragen auslesen und parsen.

Je nach Dienst werden diese Abfragen aus Tabellen mit dem Abfrageverlauf gelesen, etwa `query_history` in Snowflake, oder bei Databricks und Athena über API-Aufrufe abgerufen.

$$note

Beachten Sie: Damit die Verwendungsinformationen gefunden werden, müssen die Tabellen zuerst über den Metadaten-Workflow in OpenMetadata angelegt sein. Wir gleichen die in den Abfragen erkannten Tabellennamen mit den Informationen in OpenMetadata ab.

$$

Aus diesen Informationen berechnen wir die Relevanz der Daten-Assets, zeigen in der Oberfläche die gegen jede Tabelle ausgeführten Abfragen an und ermitteln häufig verknüpfte Tabellen.

## Konfiguration

Je nach Zahl der im Dienst ausgeführten Abfragen kann das aufwendig werden. Es gibt zwei Möglichkeiten, die Zahl der geparsten Abfragen zu begrenzen:

$$section
### Query Log Duration $(id="queryLogDuration")

Dieser Wert in **Tagen** filtert zurückliegende Abfragen. Ist heute zum Beispiel der `2023/04/19` und setzen wir den Wert auf 2, werden die Abfragen vom `2023/04/17` bis einschließlich `2023/04/19` aufgelistet.
$$

$$section
### Result Limit $(id="resultLimit")

Eine weitere Möglichkeit ist eine Höchstzahl zu verarbeitender Datensätze. Dieser Wert wirkt so:

```sql
SELECT xyz FROM query_history limit <resultLimit>
```

Dieser Wert hat Vorrang vor `Query Log Duration`.
$$


$$section
### Filtering Condition $(id="filterCondition")

Für die Abfrageanalyse führen wir eine Abfrage auf der Tabelle mit dem Abfrageverlauf der jeweiligen Datenquelle aus und gewinnen daraus die Informationen zu Lineage und Verwendung. Dieses Feld ist nützlich, wenn Sie bestimmte Abfragen von dieser Analyse ausschließen möchten. Hier können Sie eine SQL-Bedingung angeben, die auf die Ergebnismenge des Abfrageverlaufs angewendet wird.

Zum Beispiel: `query_text not ilike '--- metabase query %'`


Weitere Beispiele für Filterbedingungen finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage/filter-query-set" target="_blank">diesem</a> Dokument.
$$

$$section
### Anzahl der Wiederholungen $(id="retries")

Wie oft der Workflow wiederholt wird, wenn er mit einem Fehler endet.
$$

$$section
### Fehler beim Ausführen anzeigen $(id="raiseOnError")

Den Workflow als fehlgeschlagen markieren oder das Auslösen von Ausnahmen vermeiden.
$$