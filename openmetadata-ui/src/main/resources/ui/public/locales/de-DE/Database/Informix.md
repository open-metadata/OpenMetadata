# Informix

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Informix-Konnektors.

## Requirements

Der Konnektor verbindet sich über den IBM Informix JDBC Driver mit Informix. Der Treiber ist
bereits im Ingestion-Image enthalten, eine separate Client-Installation ist nicht nötig.

Um die Metadaten zu erfassen, braucht der Benutzer die folgenden Berechtigungen:

- die Berechtigung `CONNECT` für jede Datenbank, die Sie erfassen möchten.
```sql
-- Grant access to a database, from within that database
GRANT CONNECT TO user_name;
```

Mehr ist für das Extrahieren der Metadaten nicht nötig. Anders als die meisten Datenbanken
braucht Informix keine `SELECT`-Berechtigungen auf seinem Systemkatalog: `systables`,
`syscolumns`, `sysxtdtypes` und `sysprocedures` sind in jeder Datenbank für `public`
lesbar, und Informix lehnt jeden Versuch, das zu ändern, mit
`511: Cannot modify system catalog` ab.

Ist **Ingest All Databases** aktiviert, wird zusätzlich die Liste der Datenbanken des Servers
aus `sysmaster:sysdatabases` gelesen, das ebenfalls für `public` freigegeben ist.

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/data-quality" target="_blank">hier</a>.

Informix lässt seine Typen für große Objekte (`BYTE`, `TEXT`, `CLOB` und `BLOB`) in den
meisten Aggregatausdrücken nicht zu. Der Profiler überspringt diese Spalten deshalb, statt
die Metriken der ganzen Tabelle durch eine fehlgeschlagene Anweisung zu verlieren. Alle anderen
Spalten der Tabelle werden wie gewohnt profiliert.

### Lineage und Verwendung

Verwendung und Lineage werden aus dem SQL-Trace des Servers gelesen, `sysmaster:syssqltrace`.
Das Tracing ist standardmäßig ausgeschaltet. Ein DBA schaltet es je Server ein, und zwar aus der
Datenbank `sysadmin` heraus:

```sql
-- Trace every user's statements, keeping up to 2000 of them of up to 4 KB each
EXECUTE FUNCTION task("set sql tracing on", 2000, "4k", "medium", "global");
```

`sysmaster:syssqltrace` ist für `public` lesbar, eine weitere Berechtigung ist also nicht nötig.

Der Trace ist ein Ringpuffer fester Größe: Auf einem ausgelasteten Server werden ältere Anweisungen überschrieben.
Planen Sie die Pipelines für Verwendung und Lineage deshalb so häufig ein, dass sie die Anweisungen lesen, bevor
sie ersetzt werden, und bemessen Sie den Puffer für den Verkehr zwischen zwei Läufen. Der Anweisungstext wird
bei der eingestellten Größe abgeschnitten, und eine abgeschnittene Anweisung lässt sich nicht parsen. Wählen Sie
deshalb eine Größe, in die Ihre längsten Abfragen passen.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Informix. Der Benutzer sollte berechtigt sein, alle Metadaten in Informix zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Informix.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Informix-Instanz an, als Zeichenfolge im Format `hostname:port`, zum Beispiel `localhost:9088`.

Das ist der Port des SQLI-Listeners, nicht der DRDA-Port. Wenn Sie nicht sicher sind, welchen Port Sie verwenden sollen, sehen Sie im Eintrag Ihres Servers in der Datei `sqlhosts` nach.

Wenn die OpenMetadata-Erfassung in einem Container läuft und Informix auf dem Host-Rechner, verwenden Sie `host.docker.internal:9088` statt `localhost:9088`.
$$

$$section
### Database $(id="database")

Datenbank der Datenquelle. Zu dieser Datenbank wird die Verbindung geöffnet. Um auch die anderen Datenbanken desselben Servers einzubeziehen, aktivieren Sie **Ingest All Databases**.
$$

$$section
### Server Name $(id="serverName")

Der Name des Informix-Servers, wie er in der Datei `sqlhosts` oder in der Umgebungsvariablen `INFORMIXSERVER` festgelegt ist. Das ist der Name der Datenbankserver-Instanz, nicht der Hostname.

Informix verlangt ihn bei jeder Verbindung, das Feld darf also nicht leer bleiben.

Wenn Sie Shell-Zugriff auf den Server haben, zeigt `onstat -g dis` den Namen als `Server` an, und die Datei `sqlhosts` ordnet jedem Servernamen den Port zu, auf dem er lauscht. Dieser Konnektor verwendet den Eintrag `onsoctcp`. Andernfalls fragen Sie Ihren DBA, welcher `INFORMIXSERVER`-Wert zum oben angegebenen Port gehört.
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")

Ist diese Option aktiviert, werden die Metadaten aller Datenbanken des Servers erfasst, nicht nur die der oben genannten. Die Liste wird aus `sysmaster:sysdatabases` gelesen, der Benutzer braucht daher auch `CONNECT` auf `sysmaster`.

Die eigenen Datenbanken des Servers werden übersprungen: `sysmaster`, `sysadmin`, `sysuser`, `sysutils` und die Datenbanken, die mit Enterprise Replication, Change Data Capture und dem Connection Manager hinzukommen. Zusammen enthalten sie mehrere hundert interne Tabellen, unter denen Ihre eigenen Datenbanken im Katalog sonst untergehen würden.

Mit dem Filtermuster „Datenbanken“ in der Konfiguration des Agenten können Sie das Ergebnis weiter eingrenzen.
$$

$$section
### SSL Mode $(id="sslMode")

SSL-Modus für die Verbindung zu Informix.

- `disable`: keine Verschlüsselung.
- `require`: verschlüsselt, ohne Prüfung des Serverzertifikats.
- `allow` und `prefer`: Der Informix JDBC Driver kennt keine opportunistische Aushandlung, deshalb verhalten sich diese Werte wie `require`.
- `verify-ca` und `verify-full`: verschlüsselt, und das Serverzertifikat wird gegen das CA-Zertifikat unter **SSL Config** geprüft. Ohne CA-Zertifikat wird gegen den Standard-Truststore der Java-Laufzeitumgebung geprüft. Der Treiber gleicht den Hostnamen des Servers nicht ab, `verify-full` prüft also dasselbe wie `verify-ca`.
$$

$$section
### SSL Config $(id="sslConfig")

Angaben zur SSL-Konfiguration. Geben Sie das CA-Zertifikat, mit dem das Serverzertifikat von Informix geprüft wird, im PEM-Format ein.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.

Sie werden zu Verbindungseigenschaften des Informix JDBC Driver, zum Beispiel `DB_LOCALE` für eine Datenbank, die mit einer anderen als der Standard-Locale angelegt wurde.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
