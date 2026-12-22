# Vertica

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Vertica-Konnektors.

## Requirements

Für die Metadatenerfassung braucht der Benutzer die Berechtigung `SELECT` für die Schemata, die Sie erfassen möchten, und für das Schema `V_CATALOG`. Für die Schemata in Ihrer Datenbank vergeben Sie sie so:

```sql
CREATE USER openmetadata IDENTIFIED BY 'password';
GRANT SELECT ON ALL TABLES IN SCHEMA PUBLIC TO openmetadata;
GRANT SELECT ON ALL TABLES IN SCHEMA V_CATALOG TO openmetadata;
```

Diese `GRANT`s gelten nicht für Tabellen, die danach im Schema neu angelegt werden, es sei denn, das Schema hat <a href="https://www.vertica.com/docs/8.1.x/HTML/index.htm#Authoring/AdministratorsGuide/Security/DBUsersAndPrivileges/GrantInheritedPrivileges.htm" target="_blank">Inherited Privileges</a>.

```sql
ALTER SCHEMA s1 DEFAULT INCLUDE PRIVILEGES;
-- If using the PUBLIC schema
ALTER SCHEMA "<db>.public" DEFAULT INCLUDE PRIVILEGES;
```

### Usage & Lineage

Wenn Sie auch die Workflows für Lineage und Verwendung ausführen möchten, braucht der Benutzer Berechtigungen für das Schema `V_MONITOR`:

```sql
GRANT SELECT ON ALL TABLES IN SCHEMA V_MONITOR TO openmetadata;
```

Diese Einstellung macht möglicherweise nur die Abfragen sichtbar, die dieser Benutzer ausgeführt hat. 
Vollständiger ist es, dem Benutzer `openmetadata` die Rolle `SYSMONITOR` zu geben:

```sql
GRANT SYSMONITOR TO openmetadata;
ALTER USER openmetadata DEFAULT ROLE SYSMONITOR;
```

### Profiler & Data Quality

Für den Profiler reicht die Berechtigung `USAGE` für das Schema nicht aus, weil die Tabellen darin per `SELECT` gelesen werden müssen. Vergeben Sie deshalb `SELECT` für alle Tabellen der Schemata:

```sql
GRANT SELECT ON ALL TABLES IN SCHEMA <schema> TO openmetadata;
```

Weitere Informationen zum Vertica-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/vertica" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Treiber für die Verbindung zu Vertica.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Vertica. Mit den Schritten oben können Sie einen Benutzer mit allen nötigen Berechtigungen anlegen.

$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Vertica.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Vertica-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:5433` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:5433` als Wert.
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
