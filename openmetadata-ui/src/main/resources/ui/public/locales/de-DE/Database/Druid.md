# Druid

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Druid-Konnektors.

## Requirements

Weitere Informationen zum Druid-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/druid" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Schema-Optionen des SQLAlchemy-Treibers. Behalten Sie den Standardwert `druid` für einen unverschlüsselten Broker bei, oder wählen Sie `druid+http`, um den unverschlüsselten Transport ausdrücklich anzugeben.

Wählen Sie `druid+https`, wenn der Druid-Broker HTTPS bereitstellt. Verwendet der Broker ein selbstsigniertes Zertifikat oder das Zertifikat einer privaten Zertifizierungsstelle, fügen Sie unter **Connection Arguments** `ssl_verify_cert` hinzu: Setzen Sie es auf den Pfad eines CA-Bundles, gegen das geprüft wird, oder auf `false`, um die Prüfung zu überspringen.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Druid. Der Benutzer sollte berechtigt sein, alle Metadaten in Druid zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Druid.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Druid-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:8000` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:8000` als Wert.
$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:

```
Database Service > Database > Schema > Table
```

Bei Druid gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
