# Tableau Pipeline

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Tableau-Pipeline-Konnektors. Er erfasst Flows aus Tableau Prep als Pipelines, ihre Flow-Ausführungen als Pipeline-Status und ihre Lineage. Außerdem erfasst er die Extrakt-Aktualisierungen veröffentlichter Datenquellen und Workbooks als Pipelines, mit ihren Aktualisierungsjobs als Pipeline-Status.

## Requirements

Der Benutzer aus der Konfiguration **muss** mindestens die Rolle `Site Role: Viewer` und die Berechtigung „View“ für die Projekte haben, in denen die zu erfassenden Flows liegen. Benutzer, die keine Site- oder Server-Administratoren sind, sehen nur die Ausführungen der Flows, die sie ansehen dürfen.

Flows lassen sich auf jeder Tableau-Site manuell ausführen, geplante Flow-Ausführungen erfordern aber <a href="https://help.tableau.com/current/prep/en-us/prep_conductor_overview.htm" target="_blank">Tableau Prep Conductor</a> (Data Management).

Um die Lineage zu erfassen, also die Tabellen und veröffentlichten Datenquellen, die ein Flow liest und schreibt, und die Flows, die seine Ausgabe verwenden, aktivieren Sie die Tableau Metadata API auf dem Tableau-Server. In Tableau Cloud ist sie immer aktiviert. Weitere Informationen finden Sie <a href="https://help.tableau.com/current/api/metadata_api/en-us/docs/meta_api_start.html" target="_blank">hier</a>.

Der Verlauf der Extrakt-Aktualisierungen wird aus den Hintergrundjobs von Tableau gelesen, und die zeigt Tableau nur Site-Administratoren an. Mit einem Konto ohne Administratorrechte werden die Pipelines der Extrakt-Aktualisierungen ohne Status erfasst.

Die Lineage zu veröffentlichten Datenquellen verweist auf die Datenmodelle, die der Tableau-Dashboard-Konnektor anlegt. Führen Sie diesen Konnektor deshalb zuerst aus.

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

Tableau Server braucht Version 2025.3 oder neuer, denn erst dort hat Tableau die Scopes für verbundene Apps um Flows und Flow-Ausführungen ergänzt. Bei älteren Versionen verwenden Sie ein Personal Access Token.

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
### Host and Port $(id="hostPort")

URL Ihres Tableau-Servers oder Ihres Tableau-Cloud-Pods.

Zum Beispiel: `https://my-prod-env.online.tableau.com/`.
$$

$$section
### Site Name $(id="siteName")

Entspricht dem Attribut `contentUrl` in der Tableau REST API. Der `site_name` ist der Teil der URL, der auf `/site/` folgt.

In der URL `MyServer/#/site/MarketingTeam/projects` ist zum Beispiel `MarketingTeam` der `site_name`.

Bleibt das Feld leer, wird die Standard-Site von Tableau verwendet.
$$

$$section
### API Version $(id="apiVersion")

Die zu verwendende Version der REST API. Bleibt das Feld leer, wird die Version verwendet, die der Tableau-Server meldet.

<a href="https://help.tableau.com/current/api/rest_api/en-us/REST/rest_api_concepts_versions.htm" target="_blank">Hier</a> finden Sie eine Liste der Tableau-Server-Versionen und der zugehörigen REST-API-Versionen.
$$

$$section
### Verify SSL $(id="verifySSL")

SSL-Prüfung auf Client-Seite. Ist sie aktiviert, konfigurieren Sie auch die SSL Config.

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

$$section
### Pipeline Filter Pattern $(id="pipelineFilterPattern")

Regulärer Ausdruck, um Pipelines nach ihrem Namen einzuschließen oder auszuschließen: einen Prep-Flow nach seinem Namen, eine Extrakt-Aktualisierung als `<data source or workbook name> extract refresh`.
$$

$$section
### Number of Status $(id="numberOfStatus")

Anzahl der vergangenen Ausführungen, die pro Flow oder Extrakt-Aktualisierung erfasst werden, zwischen 1 und 100. Standardmäßig werden die letzten 10 Ausführungen übernommen.
$$

$$section
### Include Extract Refreshes $(id="includeExtractRefreshes")

Erfasst die Aufgaben zur Extrakt-Aktualisierung veröffentlichter Datenquellen und Workbooks als Pipelines, mit ihren Aktualisierungsjobs als Pipeline-Status. Für den Verlauf der Aktualisierungsjobs sind Rechte als Site-Administrator nötig. Standardmäßig aktiviert.
$$
