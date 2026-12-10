# Tableau

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Tableau-Konnektors.

## Requirements

Um Metadaten aus Tableau zu erfassen, **muss** der Benutzer aus der Konfiguration mindestens folgende Rolle haben: `Site Role: Viewer`.

Um über die Abfragen aus der Tableau Metadata API eine Lineage zwischen Tableau-Dashboards und beliebigen Datenbankdiensten herzustellen, aktivieren Sie bitte die Tableau Metadata API für Ihren Tableau-Server. Wie Sie die Tableau Metadata API aktivieren, steht <a href="https://help.tableau.com/current/api/metadata_api/en-us/docs/meta_api_start.html" target="_blank">hier</a>.

Weitere Informationen zum Tableau-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/tableau" target="_blank">Dokumentation</a>.


## Authentication Type

### 1. Basic Authentication

$$section
### Username $(id="username")

Der Name des Benutzers, mit dessen Anmeldedaten die Anmeldung erfolgt.

Bei der Connected App Authentication ist das der Tableau-Benutzer, als der sich OpenMetadata anmeldet, und die Erfassung läuft mit dessen Berechtigungen. Geben Sie bei Tableau Cloud die E-Mail-Adresse des Benutzers ein. Für Tableau Server verlangt die Tableau-Dokumentation den Benutzernamen.
$$

$$section
### Password $(id="password")

Das Passwort des Benutzers.
$$

### 2. Access Token Authentication

$$section
### Personal Access Token Name $(id="personalAccessTokenName")

Der Name des persönlichen Zugriffstokens.

Wie Sie ein persönliches Zugriffstoken (Personal Access Token) erhalten, steht in der offiziellen <a href="https://help.tableau.com/current/server/en-us/security_personal_access_tokens.htm" target="_blank">Dokumentation</a>.
$$

$$section
### Personal Access Token Secret $(id="personalAccessTokenSecret")

Der Wert des persönlichen Zugriffstokens.

Wie Sie ein persönliches Zugriffstoken (Personal Access Token) erhalten, steht in der offiziellen <a href="https://help.tableau.com/current/server/en-us/security_personal_access_tokens.htm" target="_blank">Dokumentation</a>.
$$

### 3. Connected App Authentication

OpenMetadata signiert ein kurzlebiges JSON Web Token (JWT) mit dem Geheimnis einer Tableau Connected App mit direkter Vertrauensstellung (Direct Trust) und meldet sich als der Benutzer aus „Username“ an.

Ein Site-Administrator richtet sie so ein:

1. Unter **Settings > Connected Apps > New Connected App > Direct Trust** eine Connected App anlegen und die Projekte auswählen, auf die sie zugreifen darf.
2. Die App aktivieren. Laut Tableau-Dokumentation ist eine neue Connected App auf Tableau Server zunächst deaktiviert.
3. Ein Geheimnis erzeugen und Client ID, Secret ID und Secret Value kopieren.

OpenMetadata fordert diese Bereiche (Scopes) an: `tableau:content:read`, `tableau:users:read`, `tableau:server:read`, `tableau:flows:read`, `tableau:flow_runs:read`, `tableau:jobs:read`, `tableau:tasks:read` und, damit die Reverse Metadata von Collate Beschreibungen, Eigentümer und Tags von Workbooks sowie Tags von Ansichten schreiben kann, `tableau:workbooks:update`, `tableau:workbook_tags:update`, `tableau:workbook_tags:delete`, `tableau:view_tags:update`, `tableau:view_tags:delete`. Das Token ist 5 Minuten gültig, die Uhr des Hosts, auf dem die Erfassung läuft, muss also richtig gehen.

Tableau Server braucht Version 2025.3 oder neuer. Erst dort hat Tableau den Connected-App-Bereich zum Lesen von Workbook-Ansichten (Diagrammen) eingeführt. Verwenden Sie bei älteren Versionen ein Personal Access Token.

Weitere Informationen finden Sie in der offiziellen <a href="https://help.tableau.com/current/online/en-us/connected_apps_direct.htm" target="_blank">Dokumentation</a>.

$$section
### Client ID $(id="clientId")

Die Client ID der Connected App, zu sehen auf der Seite der Connected App.
$$

$$section
### Secret ID $(id="secretId")

Die ID des Geheimnisses der Connected App.
$$

$$section
### Secret Value $(id="secretValue")

Der Wert des Geheimnisses der Connected App.
$$

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")

URL oder IP-Adresse Ihrer Tableau-Server-Installation. 

Zum Beispiel: `https://my-prod-env.online.tableau.com/`.
$$

$$section
### API Version $(id="apiVersion")

Bei jeder Anfrage wird die Versionsnummer der API mitgeschickt, wie in diesem Beispiel: `https://{hostPort}/api/{api_version}/auth/signin`

<a href="https://help.tableau.com/current/api/rest_api/en-us/REST/rest_api_concepts_versions.htm" target="_blank">Hier</a> finden Sie eine Liste der Tableau-Server-Versionen und der zugehörigen REST-API-Versionen.
$$

$$section
### Site Name $(id="siteName")

Entspricht dem Attribut `contentUrl` in der Tableau REST API. Der `site_name` ist der Teil der URL, der auf `/site/` folgt. 

In der URL `MyServer/#/site/MarketingTeam/projects` ist zum Beispiel `MarketingTeam` der `site_name`. 

Bleibt das Feld leer, wird die Standard-Site von Tableau verwendet.
$$

$$section
### Site URL $(id="siteUrl")

Bleibt das Feld leer, wird der Name der Standard-Site von Tableau verwendet.
$$

$$section
### Environment $(id="env")

Das Konfigurationsobjekt kann mehrere Umgebungen enthalten. Die Standardumgebung ist `tableau_prod`. Bei Bedarf können Sie sie mit dem Parameter `env` ändern.
$$

$$section
### Pagination Limit $(id="paginationLimit")

Das Paginierungslimit gilt für die Abfragen an den GraphQL-Endpunkt von Tableau, mit denen die Informationen zu den Datenquellen abgerufen werden.
$$

$$section
### Verify SSL $(id="verifySSL")

SSL-Prüfung auf Client-Seite. Ist sie aktiviert, konfigurieren Sie auch die SSLConfig.

Mögliche Werte:
- `validate`: Das Zertifikat wird mit dem öffentlichen Zertifikat geprüft (empfohlen).
- `ignore`: Die Zertifikatsprüfung wird übersprungen (für den Produktivbetrieb nicht empfohlen).
- `no-ssl`: Keine SSL-Prüfung nötig.
$$

$$section
### SSL Config $(id="sslConfig")

Client-SSL-Konfiguration, falls die Verbindung zu einem Host mit aktiviertem SSL geht.
$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung.
$$

$$section
### SSL Certificate $(id="sslCertificate")
Das SSL-Zertifikat für die Client-Authentifizierung.
$$

$$section
### SSL Key $(id="sslKey")
Der private Schlüssel zum SSL-Zertifikat.
$$
