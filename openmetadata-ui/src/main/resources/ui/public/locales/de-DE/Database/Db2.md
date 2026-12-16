# DB2

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des DB2-Konnektors.

## Requirements

Wie Sie einen neuen DB2-Benutzer anlegen, ist <a href="https://www.ibm.com/docs/ko/samfess/8.2.0?topic=schema-creating-users-manually" target="_blank">hier</a> beschrieben

Um die Metadaten zu erfassen, braucht der Benutzer die folgenden Berechtigungen:

- Berechtigung `SELECT` für `SYSCAT.SCHEMATA`, um die Metadaten der Schemata abzurufen.
```sql
-- Grant SELECT on tables for schema metadata
GRANT SELECT ON SYSCAT.SCHEMATA TO USER_NAME;
```

- Berechtigung `SELECT` für `SYSCAT.TABLES`, um die Metadaten der Tabellen abzurufen.
```sql
-- Grant SELECT on tables for table metadata
GRANT SELECT ON SYSCAT.TABLES TO USER_NAME;
```

- Berechtigung `SELECT` für `SYSCAT.VIEWS`, um die Metadaten der Ansichten abzurufen.
```sql
-- Grant SELECT on tables for view metadata
GRANT SELECT ON SYSCAT.VIEWS TO USER_NAME;
```

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum DB2-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/db2" target="_blank">Dokumentation</a>.

## Verbindungsdaten


$$section
### Scheme $(id="scheme")

Schema-Optionen des SQLAlchemy-Treibers.

Hinweis: Wenn Sie Db2 for IBM i verwenden, können Sie im Bereich „Erweiterte Konfiguration“ das Schema `ibmi` wählen.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu DB2. Der Benutzer sollte berechtigt sein, alle Metadaten in DB2 zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu DB2.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Db2-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:8000` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:8000` als Wert.
$$

$$section
### Database $(id="database")

Name der DB2-Datenbank, zu der die Verbindung aufgebaut wird.
$$


$$section
### License File Name $(id="licenseFileName")

Name der Lizenzdatei, falls für die Verbindung eine Lizenz nötig ist.
$$


$$section
### License $(id="license")

Inhalt Ihrer Lizenzdatei, falls zutreffend. Ersetzen Sie Zeilenumbrüche durch `\n`, bevor Sie ihn hier einfügen.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
