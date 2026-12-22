# SAP Hana

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des SAP-Hana-Konnektors.

## Requirements

Der Konnektor ist mit HANA und HANA Express ab HANA SPS 2 kompatibel.

Um Metadaten zu extrahieren, braucht der Benutzer der Verbindung Zugriff auf das Schema `SYS`.

So legen Sie einen neuen Benutzer für die Erfassung an:

```SQL
CREATE USER openmetadata PASSWORD Password123;
```

Wenn Passwortrichtlinien Benutzer zwingen, ihr Passwort zurückzusetzen, können Sie diese Richtlinie für den technischen Benutzer so deaktivieren:

```SQL
ALTER USER openmetadata DISABLE PASSWORD LIFETIME;
```

### Lineage

Lineage wird aus drei Quellen gelesen, und jede braucht einen eigenen Zugriff. Führen Sie die Metadatenerfassung vor dem Lineage-Workflow aus, denn Lineage wird gegen die bereits erfassten Tabellen und Ansichten aufgelöst.

Wurde ein Dienst vor einem Upgrade erfasst, führen Sie die Metadatenerfassung vor dem Lineage-Workflow erneut aus. Die Lineage auf Spaltenebene für Ansichten wird aus der Ansichtsdefinition abgeleitet, die bei der Erfassung gespeichert wurde. Ansichten aus einem früheren Lauf liefern deshalb nur Lineage auf Tabellenebene, bis sie erneut erfasst werden.

| Lineage | Gelesen aus | Benötigte Berechtigung |
|---|---|---|
| Lineage von Ansichten, auch auf Spaltenebene | Ansichtsdefinitionen aus der Metadatenerfassung | `SELECT` auf `SYS`, oben schon gefordert |
| Tabelle zu Tabelle, aus `INSERT INTO ... SELECT` und ähnlichen Anweisungen | `SYS.M_SQL_PLAN_CACHE` | `CATALOG READ` |
| Lineage von Calculation, Analytic und Attribute Views | `_SYS_REPO.ACTIVE_OBJECT` | `SELECT` auf dieses Objekt |

```SQL
-- Table-to-table lineage. Without this the ingestion user sees only the statements it
-- ran itself, so the workflow finds nothing to parse. This is a system privilege: it
-- lifts row filtering from the monitoring and system views the user can reach, not just
-- SYS.M_SQL_PLAN_CACHE. Grant it deliberately.
GRANT CATALOG READ TO openmetadata;

-- Calculation, Analytic and Attribute Views. On-premise and HANA Express only, and
-- granted on the single object the connector reads rather than the whole schema.
GRANT SELECT ON _SYS_REPO.ACTIVE_OBJECT TO openmetadata;
```

In SAP HANA Cloud gibt es das klassische Repository `_SYS_REPO` nicht. Diese Berechtigung entfällt dort, und der Workflow protokolliert eine Info-Meldung, dass das Schema fehlt. Die Lineage von Ansichten und von Tabelle zu Tabelle ist davon nicht betroffen.

`CREATE TABLE ... AS SELECT` wird nicht erfasst. SAP HANA speichert die für Lineage relevanten Anweisungen im Plan-Cache. Der enthält Ausführungspläne und deshalb nie DDL. Wenn Sie eine Tabelle stattdessen mit `INSERT INTO ... SELECT` befüllen, wird die Beziehung sichtbar.

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Außerdem sollte der Benutzer die Informationen in `tables` für alle Objekte der Datenbank sehen dürfen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum SAP-Hana-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/sap-hana" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Unterstützt wird nur `hana`, das auf `hdbcli` basiert.
$$

$$section
### Connection $(id="connection")
Es gibt zwei mögliche Verbindungsarten:
1. **SQL Connection**, bei der Sie Benutzername, Passwort und Host angeben.
2. **HDB User Store**-<a href="https://help.sap.com/docs/SAP_HANA_PLATFORM/b3ee5778bc2e4a089d3299b82ec762a7/dd95ac9dbb571014a7d7f0234d762fdb.html?version=2.0.05&locale=en-US" target="_blank">Verbindung</a>. Der HDB Store muss lokal auf der Instanz verfügbar sein, auf der die Erfassung läuft. Wenn Sie bei dieser Einstellung unsicher sind, können Sie die Erfassung mit den üblichen SQL-Verbindungsdaten ausführen.
$$

## SQL Connection

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der SAP-Hana-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:39041` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:39041` als Wert.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu SAP Hana. Der Benutzer braucht Zugriff auf das Schema `SYS`, um Metadaten zu extrahieren. Andere Workflows können andere Berechtigungen erfordern. Mehr dazu finden Sie im Abschnitt oben.
$$

$$section
### Password $(id="password")
Passwort für den angegebenen Benutzer.
$$


$$section
### Database $(id="database")
Datenbank, mit der Sie sich verbinden möchten. Ohne Angabe wird die Standarddatenbank des Benutzers verwendet.
$$

$$section
### Database Schema $(id="databaseSchema")
Dieser Parameter ist optional. Ist er gesetzt, werden nur die Metadaten eines einzigen Schemas gelesen (des in diesem Feld angegebenen). Bleibt er leer, durchsucht OpenMetadata alle Schemata.
$$

## HDB User Store

$$section
### User Key $(id="userKey")
HDB-Store-Benutzerschlüssel, erzeugt mit dem Befehl `hdbuserstore SET <KEY> <host:port> <USERNAME> <PASSWORD>`.
$$

---

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
