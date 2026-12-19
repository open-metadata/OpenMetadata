# StarRocks

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des StarRocks-Konnektors.

## Requirements

Weitere Informationen zum StarRocks-Konnektor finden Sie in der [Dokumentation](https://docs.open-metadata.org/connectors/database/starrocks).

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu StarRocks. Der Benutzer sollte berechtigt sein, alle Metadaten in StarRocks zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu StarRocks.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt den FE-Host und den FE-Query-Port der StarRocks-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:9030` setzen.


$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:

```
Database Service > Database > Schema > Table
```

Bei StarRocks gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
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
