# DuckDB

Mit diesem Konnektor erfassen Sie Schemata, Tabellen, Ansichten, Spalten und Einschränkungen aus einer DuckDB-Datenbankdatei. Außerdem unterstützt er Profiling, Stichproben, Datenqualitätstests, automatische Klassifizierung, die Lineage von Ansichten und, wenn die Datenbank eine Tabelle mit dem Abfrageprotokoll führt, Verwendung und Lineage aus Abfragen.

DuckDB-Objekte werden in OpenMetadata so abgebildet:

- DuckDB-Datenbankdatei (Katalog) → OpenMetadata-Datenbank, benannt nach der Datei, sofern `Database Name` nicht gesetzt ist
- DuckDB-Schema → OpenMetadata-Datenbankschema
- DuckDB-Tabelle oder -Ansicht → OpenMetadata-Tabelle

Die Tabelle `customers` im Schema `main` von `/data/shop.duckdb` wird zum Beispiel mit dem OpenMetadata-FQN `local_duckdb.shop.main.customers` erfasst.

Spaltentypen werden so erfasst, wie DuckDB sie meldet, auch verschachtelte Typen wie `STRUCT`, `LIST`, `ARRAY` und `MAP`, deren Felder als untergeordnete Spalten erscheinen. Kataloge, die an dieselbe Verbindung angehängt sind, werden nicht erfasst.

## Requirements

DuckDB ist eine eingebettete Datenbank: Die Erfassung öffnet die Datenbankdatei direkt, die Datei muss also auf dem Rechner, auf dem die Erfassung läuft, unter dem eingestellten Pfad lesbar sein. Läuft die Erfassung in Docker oder Airflow, binden Sie die Datei in diesen Container ein.

OpenMetadata öffnet die Datei nur lesend. DuckDB lässt keinen zweiten Prozess eine Datei öffnen, die ein anderer Prozess zum Schreiben geöffnet hat. Führen Sie die Erfassung deshalb aus, wenn keine Anwendung die Datei zum Lesen und Schreiben geöffnet hat, oder verweisen Sie auf eine Kopie.

### Verwendung und Lineage aus Abfragen

DuckDB speichert keinen Abfrageverlauf in der Datenbankdatei. Verwendung und Lineage aus Abfragen lesen eine Tabelle namens `main.duckdb_query_log`, die Ihre Anwendung oder ein geplanter Job befüllt:

```sql
CREATE TABLE main.duckdb_query_log (
    query_text   VARCHAR,
    user_name    VARCHAR,
    schema_name  VARCHAR,
    start_time   TIMESTAMP,
    duration_ms  DOUBLE,
    aborted      BOOLEAN
);
```

Die Tabelle muss alle diese Spalten haben. Jede Zeile braucht `query_text` und `start_time`, die übrigen Werte dürfen `NULL` sein. Ist `schema_name` `NULL`, lief die Abfrage gegen `main`, das Standardschema von DuckDB. Abfragen werden der Datenbank dieses Dienstes zugeordnet. Zeilen ohne `start_time` innerhalb der eingestellten Dauer des Abfrageprotokolls werden nicht gelesen.

Ohne diese Tabelle finden Verwendung und Lineage aus Abfragen keine Abfragen, und der optionale Schritt `GetQueries` beim Verbindungstest schlägt fehl. Metadaten, die Lineage von Ansichten, Profiling und Datenqualität brauchen die Tabelle nicht.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

SQLAlchemy-Treiberschema. Unterstützt wird nur `duckdb`.
$$

$$section
### Database File Path $(id="databaseFilePath")

Pfad zur DuckDB-Datenbankdatei, zum Beispiel `/data/shop.duckdb`, aus Sicht des Rechners oder Containers, auf dem die Erfassung läuft.
$$

$$section
### Database Name $(id="databaseName")

Optionaler Name der Datenbank in OpenMetadata. Bleibt das Feld leer, wird der Name des DuckDB-Katalogs verwendet, also der Dateiname ohne Endung.
$$

$$section
### Database Schema $(id="databaseSchema")

Optional. Beschränkt die Erfassung auf ein einzelnes Schema. Lassen Sie das Feld leer, um alle Schemata zu erfassen.
$$

$$section
### Connection Options $(id="connectionOptions")

DuckDB-Konfigurationsoptionen, die beim Öffnen der Datei gesetzt werden, zum Beispiel `threads` oder `memory_limit`. Siehe die [DuckDB configuration reference](https://duckdb.org/docs/stable/configuration/overview).
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Argumente, die beim Verbindungsaufbau an die SQLAlchemy-Engine für DuckDB übergeben werden.
$$

$$section
### Default Database Filter Pattern $(id="databaseFilterPattern")

Reguläre Ausdrücke, um die Datenbank einzuschließen oder auszuschließen.
$$

$$section
### Default Schema Filter Pattern $(id="schemaFilterPattern")

Reguläre Ausdrücke, um DuckDB-Schemata einzuschließen oder auszuschließen.
$$

$$section
### Default Table Filter Pattern $(id="tableFilterPattern")

Reguläre Ausdrücke, um DuckDB-Tabellen und -Ansichten einzuschließen oder auszuschließen.
$$
