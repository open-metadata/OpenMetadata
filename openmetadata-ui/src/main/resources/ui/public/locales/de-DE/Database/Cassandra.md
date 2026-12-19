# Cassandra
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Cassandra-Konnektors. Die vollständige Dokumentation zu Cassandra finden Sie <a href="https://docs.open-metadata.org/connectors/database/cassandra" target="_blank">hier</a>.

## Requirements
Um Metadaten mit dem Cassandra-Konnektor zu extrahieren, stellen Sie sicher, dass der Benutzer der Verbindung die folgenden Berechtigungen hat:
- Leseberechtigungen: Tabellen abfragen und Daten extrahieren.
- Schema-Operationen: Keyspaces und Tabellen auflisten und beschreiben.
Weitere Informationen zum Cassandra-Konnektor finden Sie <a href="https://docs.open-metadata.org/connectors/database/cassandra" target="_blank">hier</a>.

## Verbindungsdaten

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Cassandra. Der Benutzer braucht die nötigen Berechtigungen, um Metadaten zu extrahieren und Tabellen abzufragen.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu Cassandra.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Cassandra-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:9042` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:9042` als Wert.
$$

$$section
### Cloud Config $(id="cloudConfig")
Einstellungen für die Verbindung zu DataStax Astra DB in der Cloud. Mit ihnen wird eine sichere Verbindung zu Ihrer in der Cloud gehosteten Cassandra-Datenbank aufgebaut und gehalten.
$$

$$section
### Connect Timeout $(id="connectTimeout")
Zeitlimit in Sekunden für den Aufbau neuer Verbindungen zu Cassandra. Die Einstellung legt fest, wie lange das System beim Aufbau einer neuen Verbindung wartet, bevor es abbricht.
$$

$$section
### Request Timeout $(id="requestTimeout")
Zeitlimit in Sekunden für einzelne Anfragen an Cassandra. Die Einstellung legt fest, wie lange jede Abfrage oder Operation auf eine Antwort wartet, bevor sie abbricht.
$$

$$section
### Token $(id="token")
Das Authentifizierungstoken für die Verbindung zu DataStax Astra DB. Das Token dient als Anmeldeinformation für den Zugriff auf Ihre Cloud-Datenbankinstanz.
$$

$$section
### Secure Connect Bundle $(id="secureConnectBundle")
Der Dateipfad zur Datei mit dem Secure Connect Bundle (.zip). Das Bundle enthält die Zertifikate und Konfigurationsdateien, die für eine sichere Verbindung zu Ihrer DataStax-Astra-DB-Instanz nötig sind.
$$

$$section
### Database Name $(id="databaseName")
In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei Cassandra gibt es keinen Keyspace bzw. keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, die beim Verbindungsaufbau an den Dienst übergeben werden können.
$$

$$section
### SSL Mode $(id="sslMode")
SSL-Modus für die Verbindung zur Cassandra-Instanz. Standardmäßig ist SSL deaktiviert.
$$

$$section
### SSL Configuration $(id="sslConfig")
SSL-Konfiguration für die Verbindung zu Cassandra. Sie ist erforderlich, wenn der SSL-Modus aktiviert ist.
- `CA Certificate`: Pfad zur Datei mit dem CA-Zertifikat.
- `SSL Certificate`: Pfad zur Datei mit dem Clientzertifikat.
- `SSL Key`: Pfad zur Datei mit dem privaten Schlüssel des Clients.
$$