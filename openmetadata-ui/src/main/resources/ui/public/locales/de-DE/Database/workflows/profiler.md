# Profiler

Mit diesem Workflow erstellen Sie Profile Ihrer Tabellen-Assets und gewinnen Einblicke in deren Struktur (z. B. berechnete Metriken wie `max`, `min`, `mean` usw. Die vollständige Liste finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/metrics" target="_blank">hier</a>).

Wir empfehlen, vor dem Anlegen eines Profiler-Workflows die <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow#profiler-best-practices" target="_blank">bewährten Vorgehensweisen</a> zu lesen, um lang laufende Pipelines und unerwartete Kosten zu vermeiden.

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
### Profil-Sample-Typ $(id="profileSampleType")
Als Stichprobentyp stehen zur Wahl:  

* **Prozentsatz**: Die Stichprobe wird über einen Prozentsatz bestimmt (z. B. hat die Tabelle 100 Zeilen und setzen wir den Stichprobenanteil auf 50 %, verwendet der Profiler 50 zufällige Zeilen, um die Metriken zu berechnen).
* **Zeilen**: Die Stichprobe wird über eine Anzahl von Zeilen bestimmt (z. B. hat die Tabelle 100 Zeilen und setzen wir die Zeilenzahl auf 10, verwendet der Profiler 10 zufällige Zeilen, um die Metriken zu berechnen).
$$

$$section
### Profilstichprobe $(id="profileSample")
Prozentsatz der Daten oder Anzahl der Zeilen, die als Stichprobe für die Berechnung der Profiler-Metriken verwendet werden. Standardmäßig (also wenn das Feld leer bleibt) läuft der Profiler über die gesamte Tabelle.
$$

$$section
### Stichprobenverfahrenstyp $(id="samplingMethodType")

**Dieser Parameter wirkt bei Postgres und Snowflake**

Als Stichprobenverfahren kann **BERNOULLI** oder **SYSTEM** gewählt werden. Nur Datenbanken, die diese beiden Stichprobenverfahren unterstützen, berücksichtigen diese Einstellung. Mit **BERNOULLI** werden alle Zeilen der Tabelle gelesen, auch wenn bei **Profilstichprobe** ein kleiner Wert gesetzt ist. Dafür gelten weniger Einschränkungen als bei **SYSTEM**. Weitere Informationen finden Sie in der Dokumentation des Dienstes.

Ist keine Option gewählt, gilt **BERNOULLI**.
$$

$$section
### Thread Count $(id="threadCount")
Anzahl der Threads, die für die Berechnung der Profiler-Metriken verwendet werden. Eine hohe Zahl kann die Leistung beeinträchtigen.

Wir empfehlen, den Standardwert zu verwenden, es sei denn, Sie kennen sich mit Multithreading gut aus und Ihre Datenbank kann mehrere gleichzeitige Verbindungen verarbeiten.
$$

$$section
### Timeout (Seconds) $(id="timeoutSeconds")

Legt fest, wie lange ein Profiling-Job für eine Tabelle warten soll, bevor seine Ausführung abgebrochen wird und das Profiling der nächsten Tabelle beginnt.

Beachten Sie, dass der Profiler wartet, bis die hängende Abfrage **beendet** ist, bevor er die Ausführung abbricht. Wenn Ihr Profiling-Job hängen bleiben könnte, sollten Sie zusätzlich ein Zeitlimit für Abfragen bzw. Verbindungen in Ihrer Datenbank-Engine setzen. Der Standardwert für das Zeitlimit des Profilers beträgt 12 Stunden.
$$

$$section
### Randomized Sample $(id="randomizedSample")

**Dieser Parameter wirkt, wenn „Profil-Sample-Typ“ auf „Zeilen“ steht**

Legen Sie beim Stichprobentyp „Zeilen“ fest, ob die Stichprobe zufällig gewählt wird. Eine nicht zufällige Stichprobe lässt sich schneller berechnen.

Der Standardwert ist `True`.
$$

$$section
### Metrics $(id="metrics")

Wählen Sie, welche Metriken der Profiler berechnen soll. Standardmäßig ist ein Grundsatz an Metriken ausgewählt. Bei Bedarf können Sie aufwendige Metriken wie `histogram` oder `cardinalityDistribution` hinzufügen oder nicht benötigte Metriken entfernen, um das Profiling zu beschleunigen.
$$

$$section
### Anzahl der Wiederholungen $(id="retries")

Wie oft der Workflow wiederholt wird, wenn er mit einem Fehler endet.
$$

$$section
### Fehler beim Ausführen anzeigen $(id="raiseOnError")

Den Workflow als fehlgeschlagen markieren oder das Auslösen von Ausnahmen vermeiden.
$$