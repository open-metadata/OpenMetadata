# Teradata

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Teradata-Konnektors.

## Requirements

### Profiler & Data Quality

Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

### Lineage und Verwendung

Lineage und Verwendung werden aus dem Database Query Log (DBQL) gelesen. Das Abfrageprotokoll muss mit dem vollständigen SQL-Text aktiviert sein (z. B. `BEGIN QUERY LOGGING WITH SQL ON ALL;`), und der Benutzer braucht `SELECT` auf `DBC.QryLogV` und `DBC.QryLogSQLV`. Ohne `WITH SQL` werden von jeder Abfrage nur die ersten Zeichen protokolliert, und die meisten Abfragen lassen sich nicht parsen. Mehr zum Lineage-Workflow finden Sie <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/lineage" target="_blank">hier</a>, zum Verwendungs-Workflow <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage" target="_blank">hier</a>.

Weitere Informationen zum Teradata-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/teradata" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Connection Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Teradata. Standardmäßig ist jeder gültige Benutzer berechtigt, alle Metadaten in Teradata zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Teradata.
$$

$$section
### Logon mechanism (Logmech) $(id="logmech")
Legt das Anmeldeverfahren fest. Mögliche Werte sind TD2 (Standard), JWT, LDAP, KRB5 für Kerberos oder TDNEGO.

$$

$$section
### Extra data for the chosen logon authentication method (LOGDATA) $(id="logdata")

Legt zusätzliche Daten fest, die ein Anmeldeverfahren braucht, etwa ein Sicherheitstoken, einen Distinguished Name oder einen Domänen- bzw. Realm-Namen. Die LOGDATA-Werte hängen vom jeweiligen Anmeldeverfahren ab.
$$

$$section
### Host and Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Teradata-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `example:1025` setzen.
$$

$$section
### Transaction mode $(id="tmode")

Legt den Transaktionsmodus der Verbindung fest. Mögliche Werte sind DEFAULT (Standard), ANSI oder TERA. Weitere Informationen zu diesem Parameter finden Sie <a href="https://teradata-docs.s3.amazonaws.com/doc/connectivity/jdbc/reference/current/jdbcug_chapter_2.html#TMODESEC" target="_blank">hier</a> 
$$

$$section
### Teradata Database account $(id="account")

Legt eine Account-Zeichenfolge fest, die die Standard-Account-Zeichenfolge des Datenbankbenutzers ersetzt. Die Datenbank nutzt Accounts für das Workload-Management und zur Überwachung der Ressourcennutzung.

$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
Weitere Informationen zu „Connection Arguments“ finden Sie <a href="https://pypi.org/project/teradatasql/" target="_blank">hier</a>.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
Weitere Informationen zu „Connection Options“ finden Sie <a href="https://pypi.org/project/teradatasql/" target="_blank">hier</a>.
$$


$$section
### Default Stored Procedure Filter Pattern $(id="storedProcedureFilterPattern")
Regulärer Ausdruck, um nur gespeicherte Prozeduren einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$