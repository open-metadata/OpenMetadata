# Presto

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Presto-Konnektors.

## Requirements

Um Metadaten zu extrahieren, muss der Benutzer für die Kataloge und Tabellen, aus denen Metadaten extrahiert werden sollen, `SHOW CATALOGS`, `SHOW TABLES` und `SHOW COLUMNS FROM` ausführen dürfen und die Berechtigung `SELECT` für das `INFORMATION_SCHEMA` haben. Der Zugriff auf Ressourcen hängt vom verwendeten Konnektor ab. Mehr dazu finden Sie <a href="https://prestodb.io/docs/current/connector.html" target="_blank">hier</a> auf der Dokumentationswebsite von Presto. Mehr zur systemweiten Zugriffssteuerung in Presto finden Sie <a href="https://prestodb.io/docs/current/security/built-in-system-access-control.html" target="_blank">hier</a>.

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum Presto-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/presto" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Wenn Sie bei dieser Einstellung unsicher sind, können Sie den Standardwert verwenden.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Presto. Der Benutzer sollte `SHOW CATALOGS`, `SHOW TABLES` und `SHOW COLUMNS FROM` ausführen dürfen und die Berechtigung `SELECT` für das `INFORMATION_SCHEMA` haben.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu Presto.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Presto-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:8080` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:8080` als Wert.
$$

$$section
### Database Schema $(id="databaseSchema")
Dieser Parameter ist optional. Ist er gesetzt, werden nur die Metadaten einer einzigen Datenbank gelesen (der in diesem Feld angegebenen). Bleibt er leer, durchsucht OpenMetadata alle Datenbanken.
$$

$$section
### Catalog $(id="catalog")
Name des Presto-Katalogs.
$$

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
