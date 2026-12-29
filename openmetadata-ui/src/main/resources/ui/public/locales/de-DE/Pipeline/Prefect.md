# Prefect
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Prefect-Konnektors.

## Requirements

Das Ingestion-Framework verbindet sich über die <a href="https://docs.prefect.io/latest/api-ref/rest-api/" target="_blank">Prefect REST API</a> mit Prefect Cloud oder einem selbst gehosteten Prefect Server und ruft Flows, Deployments, den Ausführungsverlauf und die Lineage ab.

Weitere Informationen zum Prefect-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/prefect" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")
Basis-URL der Prefect-API. Verwenden Sie `https://api.prefect.cloud` für Prefect Cloud oder die URL Ihres selbst gehosteten Servers, z. B. `http://localhost:4200`.
$$

$$section
### Authentication $(id="authType")
Entscheiden Sie zwischen Prefect Cloud und einem selbst gehosteten Prefect Server. Wählen Sie dazu eine der beiden Optionen aus der Liste, danach erscheinen die passenden Felder.
$$

## Prefect Cloud

$$section
### Prefect API Key $(id="apiKey")
API-Schlüssel von Prefect Cloud für die Authentifizierung. Sie können ihn in den <a href="https://docs.prefect.io/latest/cloud/users/api-keys" target="_blank">Kontoeinstellungen von Prefect Cloud</a> erzeugen.
$$

$$section
### Account ID $(id="accountId")
ID des Kontos in Prefect Cloud. Sie steht in der URL: `app.prefect.cloud/account/{accountId}`.
$$

$$section
### Workspace ID $(id="workspaceId")
ID des Arbeitsbereichs in Prefect Cloud. Sie steht in der URL nach `/workspaces/{workspaceId}`.
$$

## Prefect Server

$$section
### Basic Auth String $(id="authString")
Basic-Auth-Zugangsdaten eines selbst gehosteten Prefect Servers (`PREFECT_SERVER_API_AUTH_STRING`), Format `user:password`. Lassen Sie das Feld leer, wenn auf dem Server keine Authentifizierung aktiviert ist.
$$

$$section
### Number of Status $(id="numberOfStatus")
Anzahl der vergangenen Status von Flow-Ausführungen, die pro Flow erfasst werden. Standardmäßig werden die letzten 10 Ausführungen abgerufen.
$$

$$section
### Verify SSL $(id="verifySSL")
Prüfung des SSL-Zertifikats durch den Client. Wenn Sie sie aktivieren, konfigurieren Sie auch die SSL Config.
$$

$$section
### SSL Config $(id="sslConfig")
SSL-Konfiguration des Clients. Geben Sie ein CA-Zertifikat an, wenn die Prefect-Instanz hinter einer internen Zertifizierungsstelle liegt.
$$
