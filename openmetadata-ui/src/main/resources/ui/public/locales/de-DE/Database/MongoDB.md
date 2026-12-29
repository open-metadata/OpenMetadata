# MongoDB
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des MongoDB-Konnektors. Die vollständige Dokumentation zu MongoDB finden Sie <a href="https://docs.open-metadata.org/connectors/database/mongodb" target="_blank">hier</a>.

## Requirements
Um Metadaten zu extrahieren, muss der Benutzer der Verbindung in MongoDB die Operation `find` auf Collections und die Operation `listCollection` auf den verfügbaren Datenbanken ausführen dürfen.

Weitere Informationen zum MongoDB-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/mongodb" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Mongodb. Der Benutzer muss in MongoDB die Operation `find` auf Collections und die Operation `listCollection` auf den verfügbaren Datenbanken ausführen dürfen.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu MongoDB.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der MongoDB-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:27017` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:27017` als Wert.
$$

$$section
### Database Name $(id="databaseName")
In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei MongoDB gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Database Schema $(id="databaseSchema")
Dieser Parameter ist optional. Ist er gesetzt, werden nur die Metadaten einer einzigen Datenbank gelesen (der in diesem Feld angegebenen). Bleibt er leer, durchsucht OpenMetadata alle Datenbanken.
$$

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden. Der Parameter connectionOptions hängt von der verwendeten Verbindungsmethode ab. Wenn Sie zum Beispiel SSL-Verschlüsselung verwenden, können Sie connectionOptions auf {'ssl': 'true', 'sslTrustStore': '/path/to/truststore'} setzen.
$$
