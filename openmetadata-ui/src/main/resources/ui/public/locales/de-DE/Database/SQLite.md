# SQLite

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des SQLite-Konnektors.

## Requirements

Weitere Informationen zum SQLite-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/sqlite" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu SQLite. Bei einer In-Memory-Datenbank leer lassen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu SQLite. Bei einer In-Memory-Datenbank leer lassen.
$$

$$section
### Host Port $(id="hostPort")
Dieser Parameter gibt Host und Port der SQLite-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:3306` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:3306` als Wert.

Bei In-Memory-Datenbanken leer lassen.
$$

$$section
### Database $(id="database")

Datenbank der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf eine einzige Datenbank beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Datenbanken zu durchsuchen.
$$

$$section
### Database Mode $(id="databaseMode")

Wie die SQLite-Datenbank ausgeführt wird. Standard ist :memory:.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
