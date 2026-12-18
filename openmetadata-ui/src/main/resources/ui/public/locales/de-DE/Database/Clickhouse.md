# ClickHouse

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des ClickHouse-Konnektors.

## Requirements

Damit die Metadaten von Tabellen und Ansichten abgerufen werden können, muss der ClickHouse-Benutzer die Berechtigung `SELECT` auf `system.*` und auf die Schemata bzw. Tabellen erhalten.

* Legen Sie einen neuen Benutzer an. Weitere Details finden Sie <a href="https://clickhouse.com/docs/en/sql-reference/statements/create/user" target="_blank">hier</a>.

```sql
CREATE USER <username> IDENTIFIED WITH sha256_password BY <password>
```

* Vergeben Sie die Berechtigungen. Weitere Details zu Berechtigungen finden Sie <a href="https://clickhouse.com/docs/en/sql-reference/statements/grant" target="_blank">hier</a>.

```sql
-- Grant SELECT and SHOW to that user
GRANT SELECT, SHOW ON system.* to <username>;
GRANT SELECT ON <schema_name>.* to <username>;
```

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Außerdem sollte der Benutzer die Informationen in `tables` für alle Objekte der Datenbank sehen dürfen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

### Usage & Lineage

Für die Workflows zu Verwendung und Lineage braucht der Benutzer die Berechtigung `SELECT`. Mehr zum Verwendungs-Workflow finden Sie <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage" target="_blank">hier</a>, zum Lineage-Workflow <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/lineage" target="_blank">hier</a>.

Weitere Informationen zum ClickHouse-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/clickhouse" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Es stehen zwei Schemata zur Auswahl:

- **clickhouse+http**: Verwendet die HTTP-Schnittstelle von ClickHouse für die Kommunikation. Wird breit unterstützt, ist aber langsamer als die native Verbindung.
- **clickhouse+native**: Verwendet das native TCP-Protokoll von ClickHouse für die Kommunikation. Schneller als HTTP, erfordert aber unter Umständen zusätzliche Konfiguration auf dem Server. Empfohlen für Anwendungen, bei denen die Leistung entscheidend ist.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu ClickHouse. Der Benutzer sollte berechtigt sein, alle Metadaten in ClickHouse zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu ClickHouse.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der ClickHouse-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:3000` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:3000` als Wert.
$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei ClickHouse gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Database Schema $(id="databaseSchema")

Schema der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf ein einziges Schema beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Schemata zu durchsuchen.
$$

$$section
### Duration $(id="duration")

Wie lange eine SQL-Verbindung in ClickHouse besteht, hängt von der Konfiguration der Verbindung und von der verarbeiteten Last ab.

Verbindungen bleiben so lange offen, wie es zum Abschließen einer Abfrage nötig ist, können aber auch nach der eingestellten Dauer geschlossen werden.
$$

$$section
### Use HTTPS Protocol $(id="https")

Aktivieren Sie diese Option, wenn die ClickHouse-Instanz über das HTTPS-Protokoll erreichbar ist. Sie ist nützlich, wenn Sie das Verbindungsschema `clickhouse+http` verwenden.
$$

$$section
### Secure $(id="secure")

Stellt eine sichere Verbindung zu ClickHouse her.

ClickHouse unterstützt sichere Kommunikation über SSL/TLS, um Daten bei der Übertragung zu schützen. Ist diese Option aktiviert, wird eine sichere Verbindung zu ClickHouse aufgebaut. Sie ist nützlich, wenn Sie das Verbindungsschema `clickhouse+native` verwenden.
$$

$$section
### Keyfile $(id="keyfile")

Der Pfad zur Schlüsseldatei gibt an, wo ClickHouse nach der Datei mit dem privaten Schlüssel sucht, der für sichere Kommunikation über SSL/TLS nötig ist.

Standardmäßig sucht ClickHouse die Schlüsseldatei in `/etc/clickhouse-server directory` unter dem Dateinamen `server.key`. Das lässt sich in der ClickHouse-Konfigurationsdatei (`config.xml`) anpassen.
$$

$$section
### Connection Options $(id="connectionOptions")

Geben Sie zusätzliche Verbindungsoptionen an, die beim Verbindungsaufbau an ClickHouse übergeben werden. Die Angaben müssen als Schlüssel-Wert-Paare eingetragen werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Geben Sie zusätzliche Verbindungsargumente an, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an ClickHouse übergeben werden. Die Angaben müssen als Schlüssel-Wert-Paare eingetragen werden.

Wenn Sie Single Sign-On (SSO) zur Authentifizierung verwenden, tragen Sie die Angaben zu `authenticator` unter „Connection Arguments“ als Schlüssel-Wert-Paar ein: `"authenticator" : "sso_login_url"`

$$
