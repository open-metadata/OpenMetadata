# Cockroach

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Cockroach-Konnektors.

## Requirements

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum Cockroach-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/cockroach" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Connection Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Cockroach. Der Benutzer sollte berechtigt sein, alle Metadaten in Cockroach zu lesen.
$$


$$section
### Auth Config $(id="authType")
Es gibt eine Art der Authentifizierung:
- Basic Auth.

Sie können sich bei der Cockroach-Instanz mit `Basic Authentication` anmelden, also mit einem Passwort
$$

## Basic Auth
$$section
### Password $(id="password")

Passwort für die Verbindung zu Cockroach.
$$

$$section
### Host and Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Cockroach-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:26257` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:26257` als Wert.
$$

$$section
### Database $(id="database")

Cockroach-Datenbank, mit der zuerst verbunden wird. Wenn Sie alle Datenbanken erfassen möchten, setzen Sie `ingestAllDatabases` auf true.
$$

$$section
### Ingest All Databases $(id="ingestAllDatabases")

Wenn aktiviert, erfasst der Workflow alle Datenbanken im Cluster. Wenn nicht aktiviert, erfasst der Workflow nur Tabellen aus der oben angegebenen Datenbank.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
