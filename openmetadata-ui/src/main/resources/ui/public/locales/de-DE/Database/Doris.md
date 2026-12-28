# Doris

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Doris-Konnektors.

## Requirements

Weitere Informationen zum Doris-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/doris" target="_blank">Dokumentation</a>.

### Verwendung

Der Verwendungs-Workflow liest die Abfragen, die Doris ab Version 4.1 in `__internal_schema.audit_log` protokolliert. Die Tabelle enthält den SQL-Text der Abfragen aller Benutzer. Gewähren Sie dem Benutzer darauf `SELECT_PRIV`:

```sql
GRANT SELECT_PRIV ON internal.__internal_schema.audit_log TO '<username>'@'%';
```

Doris protokolliert Abfragen, solange `enable_audit_plugin` auf `true` steht, dem Standard seit 3.1.2. Ein Cluster, der von einer älteren Version aktualisiert wurde, behält `false`. Schalten Sie die Protokollierung mit `SET GLOBAL enable_audit_plugin = true` ein. Mehr zum Verwendungs-Workflow finden Sie <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage" target="_blank">hier</a>.

### Profiler & Data Quality

Bei Tabellen liest der Profiler `rowCount` aus `information_schema.tables.TABLE_ROWS`, statt `SELECT COUNT(*)` auszuführen. Beachten Sie dabei zwei Einschränkungen von Doris:

- Bei Tabellen mit `UNIQUE`- und `AGGREGATE`-Schlüssel enthält `TABLE_ROWS` auch Zeilen, die die Compaction im Hintergrund noch nicht zusammengeführt hat. `rowCount` kann deshalb vorübergehend größer sein als `SELECT COUNT(*)`.
- Neu geladene Tabellen können bis zu etwa 60 Sekunden nach Abschluss des Ladevorgangs `0` in `TABLE_ROWS` melden.

Bei Ansichten meldet Doris `-1` in `TABLE_ROWS`, der Profiler weicht dann automatisch auf `SELECT COUNT(*)` aus.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Doris. Der Benutzer sollte berechtigt sein, alle Metadaten in Doris zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Doris.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt den FE-Host und den FE-Abfrageport der Doris-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:9030` setzen.


$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:

```
Database Service > Database > Schema > Table
```

Bei Doris gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Database Schema $(id="databaseSchema")
Dieser Parameter ist optional. Ist er gesetzt, werden nur die Metadaten einer einzigen Datenbank gelesen (der in diesem Feld angegebenen). Bleibt er leer, durchsucht OpenMetadata alle Datenbanken.
$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung (`ssl_ca`)
$$

$$section
### SSL Certificate $(id="sslCertificate")
Das SSL-Zertifikat für die Client-Authentifizierung (`ssl_cert`)
$$

$$section
### SSL Key $(id="sslKey")
Der private Schlüssel zum SSL-Zertifikat (`ssl_key`)
$$

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
