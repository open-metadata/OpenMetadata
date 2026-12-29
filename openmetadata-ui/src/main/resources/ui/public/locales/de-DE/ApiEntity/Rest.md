# REST API Service
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für OpenAPI-(REST-)Dienste.

Weitere Informationen zum REST-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/api/rest" target="_blank">Dokumentation</a>.

## Verbindungsdaten
$$section
### Open API Schema URL $(id="openAPISchemaURL")

Eine OpenAPI-Schema-URL ist in der Regel die URL, unter der das Dokument der OpenAPI Specification (OAS) eines Webdienstes bereitgestellt wird. Das Dokument beschreibt die API des Dienstes, darunter die verfügbaren Endpunkte, die Formate von Anfragen und Antworten und die Authentifizierungsmethoden. Es liegt meist im JSON-Format vor, z. B. `https://petstore3.swagger.io/api/v3/openapi.json`
$$

$$section
### Token $(id="token")

Ein Authentifizierungstoken für die Verbindung zur OpenAPI-Schema-URL. Es wird nur benötigt, wenn das API-Schema geschützt ist.
$$