# Oracle

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Oracle-Konnektors.

## Requirements

$$note
Zum Abrufen von Metadaten aus einer Oracle-Datenbank wird die Bibliothek `python-oracledb` verwendet. Sie unterstützt die Versionen `12c`, `18c`, `19c` und `21c`.
$$

Um Metadaten aus Oracle zu erfassen, braucht der Benutzer die folgenden Berechtigungen:
- die Berechtigung `CREATE SESSION` für den Benutzer.

```sql
-- CREATE USER
CREATE USER user_name IDENTIFIED BY admin_password;

-- CREATE ROLE
CREATE ROLE new_role;

-- GRANT ROLE TO USER 
GRANT new_role TO user_name;

-- GRANT CREATE SESSION PRIVILEGE TO USER
GRANT CREATE SESSION TO new_role;

-- GRANT SELECT CATALOG ROLE PRIVILEGE TO FETCH METADATA TO ROLE / USER
GRANT SELECT_CATALOG_ROLE TO new_role;
```

- `GRANT SELECT` für den Benutzer auf die Tabellen, die in OpenMetadata erfasst werden sollen
```sql
GRANT SELECT ON table_name TO {user | role};
```

### Profiler & Data Quality
Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Außerdem sollte der Benutzer die Informationen in `all_objects` und `all_tables` für alle Objekte der Datenbank sehen dürfen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

### Usage & Lineage
Für die Workflows zu Verwendung und Lineage braucht der Benutzer die Berechtigung `SELECT`. Mehr zum Verwendungs-Workflow finden Sie <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage" target="_blank">hier</a>, zum Lineage-Workflow <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/lineage" target="_blank">hier</a>.

Weitere Informationen zum Oracle-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/oracle" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

**oracle+oracledb**: SQLAlchemy-Schema für die Verbindung zu Oracle.

**oracle+cx_oracle**: Veralteter Wert, nur noch aus Kompatibilitätsgründen vorhanden. Verbindungen verwenden python-oracledb.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Oracle. Der Benutzer sollte berechtigt sein, alle Metadaten in Oracle zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Oracle.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Oracle-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:1521` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:1521` als Wert.
$$

$$section
### Oracle Connection Type $(id="oracleConnectionType")

Verbinden Sie sich mit Oracle entweder über den Dienstnamen oder über den Namen eines Datenbankschemas.

- **Database Schema**: Wenn Sie sich mit dem Namen eines Datenbankschemas verbinden, sieht der Benutzer nur die Objekte in diesem Schema, nicht die ganze Datenbank.
- **Oracle Service Name**: Der Oracle-Dienstname ist eine eindeutige Kennung für eine Datenbankinstanz oder eine Gruppe von Instanzen, die eine bestimmte Aufgabe erfüllen.
- **Oracle TNS Connection**: Sie können die TNS-Verbindungszeichenfolge direkt verwenden, z. B. `(DESCRIPTION=(ADDRESS_LIST=(ADDRESS=(PROTOCOL=TCP)(HOST=myhost)(PORT=1530)))(CONNECT_DATA=(SID=MYSERVICENAME)))`.
$$

$$section
### Oracle Service Name $(id="oracleServiceName")

Der Oracle-Dienstname ist der TNS-Alias, den Sie bei einer Remote-Verbindung zu Ihrer Datenbank angeben. Dieser Dienstname ist in `tnsnames` hinterlegt.
$$

$$section
### Database Schema $(id="databaseSchema")

Der Name des Datenbankschemas in Oracle, mit dem Sie sich verbinden möchten.
$$

$$section
### Oracle TNS Connection $(id="oracleTNSConnection")

Die TNS-Verbindungszeichenfolge, wie Sie sie in `tnsnames.ora` eintragen würden, z. B. `(DESCRIPTION=(ADDRESS_LIST=(ADDRESS=(PROTOCOL=TCP)(HOST=myhost)(PORT=1530)))(CONNECT_DATA=(SID=MYSERVICENAME)))`.

Wenn dieses Feld ausgefüllt ist, wird die Eigenschaft `hostPort` ignoriert. Stellen Sie deshalb sicher, dass der Eintrag `HOST` hier enthalten ist.
$$

$$section
### Instant Client Directory $(id="instantClientDirectory")

Mit diesem Verzeichnis wird die Umgebungsvariable `LD_LIBRARY_PATH` gesetzt. Es ist erforderlich, wenn Sie den Thick-Modus der Verbindung aktivieren möchten. Standardmäßig liefern wir Instant Client 19 mit und verweisen auf `/instantclient`.
$$

$$section
### Preserve Identifier Case $(id="preserveIdentifierCase")

Legt fest, wie die Namen von Oracle-Bezeichnern (Tabellen, Spalten, Schemata) in OpenMetadata gespeichert werden.

Oracle speichert Bezeichner ohne Anführungszeichen in GROSSBUCHSTABEN (z. B. `CREATE TABLE EMPLOYEES` → `EMPLOYEES` im Data Dictionary). Bezeichner in Anführungszeichen behalten ihre ursprüngliche Schreibweise (z. B. `CREATE TABLE "employees"` → `employees`).

**Deaktiviert (Standard):** Bezeichner mit denselben Buchstaben, aber unterschiedlicher Groß- und Kleinschreibung, etwa `EMPLOYEES` ohne und `"employees"` mit Anführungszeichen, werden nicht sicher getrennt gespeichert und können unter demselben Namen zusammenfallen.

**Aktiviert:** Die Namen werden genau so gespeichert, wie Oracle sie ablegt, und `EMPLOYEES` und `"employees"` bleiben unterschieden.

**Wann aktivieren:** Wenn Ihr Schema Bezeichner enthält, die sich nur in der Groß- und Kleinschreibung unterscheiden (einer ohne Anführungszeichen in GROSSBUCHSTABEN, einer mit Anführungszeichen in Kleinbuchstaben), und Sie sie in OpenMetadata als getrennte Entitäten brauchen.

**⚠ Hinweis zur Migration:** Wenn Sie diese Einstellung aktivieren, nachdem bereits Daten mit der Standardeinstellung erfasst wurden, ändern sich die gespeicherten Namen **aller** vorhandenen Tabellen, Spalten, Schemata und Einschränkungen. Damit gehen alle daran hängenden Metadaten verloren: Tags, Beschreibungen, Lineage, Datenqualitätstests und benutzerdefinierte Eigenschaften dieser Entitäten. Wenn Sie umstellen müssen, löschen Sie alle bisher erfassten Entitäten zuerst vorläufig und erfassen Sie sie dann mit der neuen Einstellung erneut.
$$

$$section
### Use DBA Tables $(id="useDBATable")
Oracle stellt zwei Gruppen von Metadatentabellen bereit:
- `DBA_TABLES` enthält Metadaten zu allen Objekten der Datenbank, erfordert für Abfragen aber DBA-Berechtigungen.
- `ALL_TABLES` enthält Metadaten zu allen Objekten, auf die der aktuelle Benutzer Zugriff hat, und erfordert keine erweiterten Berechtigungen.

**Deaktiviert:** Der Konnektor verwendet `ALL_TABLES` und liefert nur Metadaten zu Objekten, auf die der aktuelle Benutzer zugreifen kann.
**Aktiviert (Standard):** Der Konnektor verwendet `DBA_TABLES`, um Metadaten zu allen Datenbankobjekten abzurufen. Dafür braucht der Oracle-Benutzer DBA-Berechtigungen.
$$

$$section
### Database Name $(id="databaseName")
In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei Oracle gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.

**Hinweis:** Wir empfehlen, als Datenbanknamen die SID zu verwenden. Dann sind die Ergebnisse genau, und Tabellen werden beim Profiling, bei Datenqualitätsprüfungen und im dbt-Workflow richtig zugeordnet.

$$

$$section
### Connection Options $(id="connectionOptions")

Geben Sie zusätzliche Verbindungsoptionen an, die beim Verbindungsaufbau an Oracle übergeben werden. Die Angaben müssen als Schlüssel-Wert-Paare eingetragen werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Geben Sie zusätzliche Verbindungsargumente an, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an Oracle übergeben werden. Die Angaben müssen als Schlüssel-Wert-Paare eingetragen werden.
$$

$$section
### Default Database Filter Pattern $(id="databaseFilterPattern")

Regulärer Ausdruck, um nur Datenbanken einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$

$$section
### Default Schema Filter Pattern $(id="schemaFilterPattern")

Regulärer Ausdruck, um nur Schemata einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$

$$section
### Default Table Filter Pattern $(id="tableFilterPattern")

Regulärer Ausdruck, um nur Tabellen einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$


$$section
### Default Stored Procedure Filter Pattern $(id="storedProcedureFilterPattern")
Regulärer Ausdruck, um nur gespeicherte Prozeduren einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$
