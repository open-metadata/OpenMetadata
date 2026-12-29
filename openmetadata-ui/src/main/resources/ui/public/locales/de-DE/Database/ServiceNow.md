# ServiceNow

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des ServiceNow-Konnektors.

## Requirements

Um Metadaten aus ServiceNow zu extrahieren, brauchen Sie:

- **API-Zugriff**: In Ihrer ServiceNow-Instanz muss der Zugriff über die REST API aktiviert sein.
- **Benutzerberechtigungen**: Das angegebene Benutzerkonto braucht Lesezugriff auf die folgenden ServiceNow-Tabellen:
  - `sys_db_object` - zum Lesen der Tabellen-Metadaten
  - `sys_dictionary` - zum Lesen der Spalten- bzw. Feld-Metadaten
- **Erreichbarkeit der Instanz**: Die URL der ServiceNow-Instanz muss vom OpenMetadata-Server aus erreichbar sein.

$$note
Stellen Sie sicher, dass Ihr Benutzerkonto ausreichende Berechtigungen hat, um die Metadaten-Tabellen abzufragen. Wenn Sie sich bei Ihren Berechtigungen nicht sicher sind, lassen Sie sich von Ihrem ServiceNow-Administrator bestätigen, dass Ihr Konto über die REST API auf die Tabellen `sys_db_object` und `sys_dictionary` zugreifen kann.
$$

## Verbindungsdaten

$$section
### ServiceNow Instance URL $(id="hostPort")

URL der ServiceNow-Instanz (z. B. `https://your-instance.service-now.com`). 

Geben Sie die vollständige URL Ihrer ServiceNow-Instanz an. OpenMetadata verbindet sich mit dieser Instanz, um die Metadaten Ihrer ServiceNow-Tabellen und -Schemata zu extrahieren.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu ServiceNow. Damit die Metadaten extrahiert werden können, braucht der Benutzer Lesezugriff auf die Tabellen `sys_db_object` und `sys_dictionary`.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu ServiceNow.
$$

$$section
### Include Scopes as Schemas $(id="includeScopes")

Ist die Option aktiviert, werden die Application Scopes von ServiceNow als Datenbankschemata importiert. So können Sie Ihre Tabellen nach ihrem Application Scope ordnen.

Ist sie deaktiviert, werden alle Tabellen unter einem einzigen Standardschema importiert.

Standardwert: `false`
$$

$$section
### Include System Tables $(id="includeSystemTables")

Ist die Option aktiviert, werden beim Extrahieren der Metadaten sowohl Admin- als auch Systemtabellen (Tabellen, die mit `sys_*` beginnen) abgerufen.

Ist sie deaktiviert, werden nur Admin-Tabellen abgerufen, ohne die Systemtabellen.

Standardwert: `false`
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$