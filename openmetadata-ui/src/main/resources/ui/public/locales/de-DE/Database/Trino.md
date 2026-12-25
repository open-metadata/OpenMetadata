# Trino

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Trino-Konnektors. Die vollständige Dokumentation zu Trino finden Sie <a href="https://docs.open-metadata.org/connectors/database/trino" target="_blank">hier</a>.

## Requirements
Um Metadaten zu extrahieren, braucht der Benutzer die Berechtigung `SELECT` für die folgenden Tabellen:
- `information_schema.schemata`
- `information_schema.columns`
- `information_schema.tables`
- `information_schema.views`
- `system.metadata.table_comments`

Der Zugriff auf Ressourcen richtet sich nach den Berechtigungen des Benutzers für die einzelnen Datenquellen. Mehr zu Zugriff und Sicherheit finden Sie <a href="https://trino.io/docs/current/security.html" target="_blank">hier</a> in der Dokumentation von Trino.

### Profiler & Data Quality
Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum Trino-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/trino" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Wenn Sie bei dieser Einstellung unsicher sind, können Sie den Standardwert verwenden.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Trino. Der Benutzer sollte die Berechtigung `SELECT` für `SYSTEM.METADATA` und `INFORMATION_SCHEMA` haben, Details im Abschnitt oben.
$$

$$section
### Auth Config $(id="authType")
Es gibt zwei Arten der Authentifizierung:
- Basic Auth.
- JWT Auth.

Sie können sich bei der Trino-Instanz mit `Basic Authentication` anmelden, also mit einem Passwort, **oder** mit `JWT Authentication`.
$$

## Basic Auth

$$section
### Password $(id="password")
Passwort für die Verbindung zu Trino.
$$

## JWT Auth Config

$$section
### JWT $(id="jwt")
Mit einem JWT können Sie sich bei Trino authentifizieren.
Wie Sie Trino für JWT einrichten, beschreibt die <a href="https://trino.io/docs/current/security/jwt.html" target="_blank">offizielle Dokumentation von Trino</a>.

$$

## Azure

$$section
### Client ID $(id="clientId")

So erhalten Sie die Client-ID (auch Anwendungs-ID genannt):

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für Trino verwenden.
4. Kopieren Sie im Abschnitt „Overview“ die `Application (client) ID`.

$$

$$section
### Client Secret $(id="clientSecret")
So erhalten Sie das Client-Geheimnis:

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für Trino verwenden.
4. Wählen Sie unter `Manage` den Eintrag `Certificates & secrets` aus.
5. Wählen Sie unter `Client secrets` den Eintrag `New client secret` aus.
6. Geben Sie im Pop-up-Fenster `Add a client secret` eine Beschreibung für das Anwendungsgeheimnis ein. Legen Sie fest, wann es ablaufen soll, und wählen Sie `Add` aus.
7. Kopieren Sie im Abschnitt `Client secrets` die Zeichenfolge in der Spalte `Value` des neu erstellten Anwendungsgeheimnisses.

$$

$$section
### Tenant ID $(id="tenantId")

So erhalten Sie die Mandanten-ID:

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für Trino verwenden.
4. Kopieren Sie im Abschnitt `Overview` die `Directory (tenant) ID`.
$$

$$section
### Scopes $(id="Scopes")

Damit OM die Trino-Auth-APIs über Ihre Azure-AD-App nutzen kann, müssen Sie den Scope hinzufügen:
1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für Trino verwenden.
4. Kopieren Sie im Abschnitt `Expose an API` den `Application ID URI`.
5. Stellen Sie sicher, dass der URI auf `/.default` endet. Falls nicht, können Sie die Endung manuell anhängen.
$$

$$section
### Host Port $(id="hostPort")
Dieser Parameter gibt Host und Port der Trino-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `localhost:8080` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:8080` als Wert.
$$

$$section
### Catalog $(id="catalog")
Katalog der Datenquelle. 
$$

$$section
### Database Schema $(id="databaseSchema")
Dieser Parameter ist optional. Ist er gesetzt, werden nur die Metadaten einer einzigen Datenbank gelesen (der in diesem Feld angegebenen). Bleibt er leer, durchsucht OpenMetadata alle Datenbanken.
$$

$$section
### Proxies $(id="proxies")
Proxys für die Verbindung zur Trino-Datenquelle
$$

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Query History Table $(id="queryHistoryTable")
Name der Tabelle, aus der der Abfrageverlauf gelesen wird.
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
