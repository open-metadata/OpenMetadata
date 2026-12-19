# Salesforce Data 360 Pipeline

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für Salesforce Data 360 Pipeline.

Dieser Konnektor extrahiert **DataStreams**, **Calculated Insights** und **DataTransforms** aus Ihrer Salesforce-Data-360-Org als Pipeline-Entitäten, mit voller Unterstützung für Metadaten, Lineage und den Status der Ausführungen.

## Requirements

- Eine Salesforce Connected App mit aktiviertem OAuth-2.0-Flow „Client Credentials“.
- Die Connected App braucht die OAuth-Scopes `cdp_query_api` und `cdp_profile_api` von Data 360.
- Für die Lineage muss zuerst ein Datenbankdienst für Data 360 erfasst sein. Setzen Sie `data360DbServiceName` auf dessen Dienstnamen.

Lineage und Ausführungsstatus extrahiert der Metadaten-Agent. Für diesen Dienst gibt es keine eigenen Agenten für Lineage oder Verwendung.

## Verbindungsdaten

$$section
### Consumer Key $(id="consumerKey")

Der Consumer Key (Client-ID) Ihrer Salesforce Connected App.
$$

$$section
### Consumer Secret $(id="consumerSecret")

Das Consumer Secret (Client Secret) Ihrer Salesforce Connected App.
$$

$$section
### Salesforce API Version $(id="salesforceApiVersion")

Die Version der Salesforce REST API, die verwendet werden soll. Standardwert ist `63.0`.
$$

$$section
### Salesforce Domain $(id="salesforceDomain")

Die **My Domain** Ihrer Org, ohne `.salesforce.com` (z. B. `mycompany.my` für `mycompany.my.salesforce.com`). Der Client-Credentials-Flow funktioniert nur mit My Domain: Salesforce lehnt `login` und `test` mit `invalid_grant: request not supported on this domain` ab.
$$

$$section
### Data 360 Database Service Name $(id="data360DbServiceName")

Der Dienstname des zugehörigen **Datenbankdienstes** für Data 360 in OpenMetadata. Er wird gebraucht, um die Lineage zwischen den Pipeline-Entitäten (DataStreams, Calculated Insights, DataTransforms) und ihren Quell- und Zieltabellen (DLOs, DMOs, CIOs) aufzulösen.
$$

$$section
### Service Mapping $(id="serviceMapping")

Ein JSON-Objekt, das den Namen des Konnektors oder der Datenquelle eines Data Stream dem OpenMetadata-Dienst zuordnet, der seine Quelle enthält, zum Beispiel `{"SalesforceDotCom_Home": "my_salesforce"}`. Data Streams, deren Quelle nicht zugeordnet ist, erhalten keine vorgelagerte Lineage-Verbindung.
$$

$$section
### Include Bulk Lineage $(id="includeBulkLineage")

Ergänzt für jeden Dataspace die Lineage von Data Lake Object → Data Model Object. Dafür werden alle Data Model Objects im Datenbankdienst für Data 360 gelesen, deshalb ist die Option standardmäßig ausgeschaltet.
$$

$$section
### Pagination Limit $(id="paginationLimit")

Anzahl der Datensätze, die pro API-Seite abgerufen werden. Standardwert ist `10`. Zulässig sind Werte von `1–200`.
$$
