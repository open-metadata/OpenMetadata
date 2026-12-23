# Fivetran

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Fivetran-Konnektors.

## Requirements
Für den Zugriff auf die Fivetran-APIs ist ein Fivetran-Konto mit dem Tarif Standard, Enterprise oder Business Critical erforderlich.

Weitere Informationen zum Fivetran-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/fivetran" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### API Key $(id="apiKey")

So erzeugen Sie in Fivetran den API Key und das API Secret:

1. Klicken Sie in Ihrem Fivetran-Dashboard auf Ihren Benutzernamen.

2. Klicken Sie auf „API Key“.

3. Klicken Sie auf „Generate API key“. (Wenn Sie schon einen API Key haben, heißt die Schaltfläche „Generate new API key“.)

4. Notieren Sie sich Key und Secret. Sie werden nicht mehr angezeigt, sobald Sie die Seite schließen oder verlassen.

Eine ausführlichere Dokumentation finden Sie <a href="https://fivetran.com/docs/rest-api/getting-started" target="_blank">hier</a>.

$$

$$section
### Host and Port $(id="hostPort")

URI für die Verwaltung des Pipeline-Dienstes. Geben Sie sie als URI-String im Format `scheme://hostname:port` an. Standardmäßig verbindet sich OpenMetadata über `https://api.fivetran.com` mit den Fivetran-APIs.

$$

$$section
### API Secret $(id="apiSecret")

So erzeugen Sie in Fivetran den API Key und das API Secret:

1. Klicken Sie in Ihrem Fivetran-Dashboard auf Ihren Benutzernamen.
2. Klicken Sie auf `API Key`.
3. Klicken Sie auf `Generate API key`. Wenn Sie schon einen API Key haben, heißt die Schaltfläche `Generate new API key`.
4. Notieren Sie sich Key und Secret. Sie werden nicht mehr angezeigt, sobald Sie die Seite schließen oder verlassen.

Eine ausführlichere Dokumentation finden Sie <a href="https://fivetran.com/docs/rest-api/.getting-started" target="_blank">hier</a>

$$

$$section
### Limit $(id="limit")

Die maximale Anzahl an Datensätzen, die die Fivetran-API bei der Paginierung auf einer Ergebnisseite zurückgibt.
$$

$$section
### Fivetran Platform Connector Schema $(id="logSchema")

Schema im Ziel, das die Tabelle `log` des Fivetran Platform Connector enthält. Aus ihr wird der Ausführungsstatus je Phase (Extract/Process/Load) extrahiert.

Lassen Sie das Feld leer, damit der Schemaname aus der Fivetran-API gelesen wird. Er stimmt dann für jedes Ziel. Setzen Sie ihn nur, wenn die automatische Erkennung den Platform Connector nicht sieht, etwa bei einem eingeschränkten API Key oder einem Platform Connector außerhalb der Gruppe.
$$
