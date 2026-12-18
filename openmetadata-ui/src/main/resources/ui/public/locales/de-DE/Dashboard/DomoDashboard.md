# Domo

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für Domo Dashboard.

## Requirements

Für die Erfassung der Metadaten muss die angegebene Client-ID mindestens den Bereich (Scope) `dashboard` haben. Fragen zu den Bereichen beantwortet die Seite <a href="https://developer.domo.com/portal/1845fc11bbe5d-api-authentication" target="_blank">hier</a>.

Weitere Informationen zum Konnektor für Domo Dashboard finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/domo-dashboard" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Client ID $(id="clientId")

Client-ID für Domo. Weitere Informationen finden Sie <a href="https://docs.open-metadata.org/connectors/database/domo-database/troubleshoot#how-to-find-clientid" target="_blank">hier</a>.

Sie wird zusammen mit dem `Secret Token` angegeben und dient dazu, Metadaten über die offizielle API von Domo auszulesen.
$$

$$section
### Secret Token $(id="secretToken")

Secret Token für die Verbindung zu Domo.
$$

$$section
### Access Token $(id="accessToken")

Zugriffstoken für die Verbindung zu Domo. Weitere Informationen finden Sie <a href="https://docs.open-metadata.org/connectors/database/domo-database/troubleshoot#where-to-find-accesstoken" target="_blank">hier</a>.

Es wird benötigt, um Metadaten für Endpunkte, die die API nicht unterstützt, etwa Cards oder Pipeline Runs, automatisch direkt aus der Instanz auszulesen.
$$

$$section
### API Host $(id="apiHost")

API-Host für die Verbindung zu Ihrer Domo-Instanz. Standardwert: `api.domo.com`.
$$

$$section
### Instance Domain $(id="instanceDomain")

URL der Oberfläche Ihrer Domo-Instanz, zum Beispiel `https://<your>.domo.com`.
$$
