# Databend

Mit diesem Konnektor erfassen Sie Datenbanken, Tabellen, Ansichten, Spalten und Beschreibungen aus dem Databend-Katalog `default`. Außerdem unterstützt er Profiling von Tabellen und Spalten, Stichproben und Beispieldaten, Datenqualitätstests, automatische Klassifizierung sowie Lineage auf Tabellen- und Spaltenebene.

Databend-Objekte werden in OpenMetadata so abgebildet:

- Databend-Katalog `default` → OpenMetadata-Datenbank `default`
- Databend-Datenbank → OpenMetadata-Datenbankschema
- Databend-Tabelle oder -Ansicht → OpenMetadata-Tabelle

Die Databend-Tabelle `customers` in der Datenbank `analytics` wird zum Beispiel mit dem OpenMetadata-FQN `local_databend.default.analytics.customers` erfasst.

Externe Kataloge wie Iceberg- oder Hive-Kataloge erfasst dieser Konnektor nicht. Erfassen Sie diese Tabellen mit dem OpenMetadata-Konnektor für das System, dem sie gehören.

## Requirements

Der Databend-Benutzer muss sich mit dem HTTP-Abfragedienst verbinden und die Metadaten zu Tabellen, Ansichten, Spalten und Kommentaren der zu erfassenden Datenbanken lesen können. Databend listet nur die Datenbanken und Tabellen auf, für die der Benutzer Zugriff erhalten hat.

### Profiler, Stichproben, Datenqualität und automatische Klassifizierung

Der Databend-Benutzer braucht die Berechtigung `SELECT` für jede Tabelle und Ansicht, auf der OpenMetadata Profiling, Stichproben, das Auslesen von Beispieldaten, Datenqualitätstests oder die automatische Klassifizierung ausführt. Prozentuale Stichproben nutzen die Databend-Funktion `rand()` und legen keine temporären Tabellen an.

### Lineage

Die Lineage wird aus den eigenen Lineage-Einträgen von Databend in `system_history.lineage_history` gelesen, OpenMetadata analysiert also kein SQL. Dafür ist Folgendes nötig:

- Databend v1.2.933 oder neuer.
- Eine Databend-Enterprise-Lizenz.
- In der Abfragekonfiguration aktivierte Lineage- und Verlaufstabellen: `[lineage] on = true` und `[log.history] on = true`.
- Die Berechtigung `SELECT` für `system_history.lineage_history`.

Diese Voraussetzungen gelten nur für die Erfassung der Lineage. Fehlen sie, schlägt der optionale Schritt `GetLineage` beim Verbindungstest fehl und der Lineage-Workflow meldet die fehlende Voraussetzung. Die Workflows für Metadaten, Profiler und Datenqualität funktionieren weiter.

Die Lineage von Ansichten stammt aus `CREATE VIEW`-Einträgen. Die Lineage aus Abfragen stammt aus `CREATE TABLE ... AS SELECT`- und DML-Einträgen, die innerhalb der eingestellten Dauer des Abfrageprotokolls aktualisiert wurden. Führen Sie zuerst den Metadaten-Workflow aus: Verbindungen, deren Tabellen noch nicht erfasst sind, werden übersprungen und bei einem späteren Lauf übernommen. Verbindungen, an denen ein externer Katalog beteiligt ist, werden übersprungen.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

SQLAlchemy-Treiberschema für die Verbindung zu Databend. Verwenden Sie den Standardwert `databend`, außer Sie richten einen kompatiblen eigenen Treiber ein.
$$

$$section
### Host and Port $(id="hostPort")

Host und Port des HTTP-Abfragedienstes von Databend. Selbst gehostetes Databend verwendet standardmäßig Port `8000`. Bei Databend Cloud stehen Host und Port eines Warehouse in den Verbindungsdetails.

Wenn die OpenMetadata-Erfassung in Docker läuft und Databend direkt auf dem Host, verwenden Sie `host.docker.internal:8000` statt `localhost:8000`.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Databend.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Databend.
$$

$$section
### Database Schema $(id="databaseSchema")

Optionale Databend-Datenbank, die erfasst werden soll. Die Databend-Datenbank wird als OpenMetadata-Datenbankschema abgebildet und dient außerdem als Anfangsdatenbank der Verbindung, sie muss also existieren.

Bleibt das Feld leer, startet die Verbindung in der Datenbank `default`, und der Konnektor durchsucht alle zugänglichen Databend-Datenbanken außer `information_schema`, `system` und `system_history`. Wenn Sie eine dieser Systemdatenbanken erfassen müssen, können Sie sie hier ausdrücklich eintragen.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Optionen, die an die SQLAlchemy-Verbindungs-URL für Databend angehängt werden. Verbindungen zu Databend Cloud geben meist einen Wert für `warehouse` vor.

Für einen HTTP-Endpunkt ohne TLS, etwa den selbst gehosteten Standardport `8000`, setzen Sie `sslmode` auf `disable`. Für einen TLS-/HTTPS-Endpunkt setzen Sie `sslmode` auf `enable`. Fehlt diese Option bei einem HTTP-Endpunkt, kann `databend-driver` 0.33.7 einen unklaren Anmeldefehler `InvalidContentType` melden. OpenMetadata ergänzt für diesen Fehler einen gezielten Hinweis, bis der Treiber den Protokollkonflikt selbst meldet.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Argumente, die beim Verbindungsaufbau an die SQLAlchemy-Engine für Databend übergeben werden.
$$

$$section
### Default Database Filter Pattern $(id="databaseFilterPattern")

Reguläre Ausdrücke, um Databend-Kataloge einzuschließen oder auszuschließen. Sie werden als OpenMetadata-Datenbanken abgebildet. Derzeit wird nur der Katalog `default` erfasst.
$$

$$section
### Default Schema Filter Pattern $(id="schemaFilterPattern")

Reguläre Ausdrücke, um Databend-Datenbanken einzuschließen oder auszuschließen. Weil Databend-Datenbanken als OpenMetadata-Datenbankschemata abgebildet werden, heißt dieses Feld „Schema Filter Pattern“. Standardmäßig sind `information_schema`, `system` und `system_history` ausgeschlossen.
$$

$$section
### Default Table Filter Pattern $(id="tableFilterPattern")

Reguläre Ausdrücke, um Databend-Tabellen und -Ansichten einzuschließen oder auszuschließen.
$$
