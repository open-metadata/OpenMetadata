# SingleStore

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des SingleStore-Konnektors. Die vollständige Dokumentation zu SingleStore finden Sie <a href="https://docs.open-metadata.org/connectors/database/singlestore" target="_blank">hier</a>.

## Requirements
Um Metadaten zu extrahieren, braucht der Benutzer der Verbindung Zugriff auf das `INFORMATION_SCHEMA`. Standardmäßig sieht ein Benutzer im `INFORMATION_SCHEMA` nur die Zeilen zu Objekten, für die er die nötigen Zugriffsrechte hat.

```SQL
-- Create user.
-- More details <a href="https://docs.singlestore.com/managed-service/en/reference/sql-reference/security-management-commands/create-user.html" target="_blank">https://docs.singlestore.com/managed-service/en/reference/sql-reference/security-management-commands/create-user.html</a>
CREATE USER <username>[@<hostName>] IDENTIFIED BY '<password>';

-- Grant select on a database
GRANT SELECT ON world.* TO '<username>';

-- Grant select on a database
GRANT SELECT ON world.* TO '<username>';

-- Grant select on a specific object
GRANT SELECT ON world.hello TO '<username>';
```

### Profiler & Data Quality
Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum SingleStore-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/singlestore" target="_blank">Dokumentation</a>.

## Verbindungsdaten
$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Wenn Sie bei dieser Einstellung unsicher sind, können Sie den Standardwert verwenden.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu SingleStore. Damit Metadaten extrahiert werden können, sollte dieser Benutzer Zugriff auf das `INFORMATION_SCHEMA` haben. Andere Workflows können andere Berechtigungen erfordern, mehr dazu im Abschnitt oben.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu SingleStore.
$$

$$section
### Host Port $(id="hostPort")
Dieser Parameter gibt Host und Port der SingleStore-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:3306` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:3306` als Wert.
$$

$$section
### Database Name $(id="databaseName")
In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei SingleStore gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Database Schema $(id="databaseSchema")
Dieser Parameter ist optional. Ist er gesetzt, werden nur die Metadaten einer einzigen Datenbank gelesen (der in diesem Feld angegebenen). Bleibt er leer, durchsucht OpenMetadata alle Datenbanken.
$$

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
