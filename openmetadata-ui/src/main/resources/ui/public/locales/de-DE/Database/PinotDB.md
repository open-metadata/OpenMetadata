# PinotDB

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des PinotDB-Konnektors.

## Requirements

Weitere Informationen zum PinotDB-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/pinotdb" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu PinotDB. Der Benutzer sollte berechtigt sein, alle Metadaten in PinotDB zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu PinotDB.
$$

$$section
### Pinot Broker Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der PinotDB-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:8099` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:8099` als Wert.
$$

$$section
### Pinot Controller Host $(id="pinotControllerHost")

Host und Port des Pinot Controllers der Datenquelle. Anders als beim Broker-Host muss dem Controller-Host das Präfix http:// oder https:// vorangestellt werden. Sie können ihn zum Beispiel auf `http://localhost:9000` setzen
$$

$$section
### Database $(id="database")

Datenbank der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf eine einzige Datenbank beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Datenbanken zu durchsuchen.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
