# Salesforce Data 360

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für Salesforce Data 360.

Salesforce Data 360 (früher DataCloud) ist eine Datenplattform, die die Kundendaten Ihrer gesamten Organisation zusammenführt. Dieser Konnektor erfasst Dataspaces als Datenbanken und Data Lake Objects (DLO), Data Model Objects (DMO) und Calculated Insights (CIO) als Schemata und Tabellen.

## Requirements

- Eine Salesforce Connected App mit aktiviertem OAuth-2.0-Flow „Client Credentials“.
- Die Connected App braucht die OAuth-Scopes `cdp_query_api` und `cdp_profile_api` von Data 360.
- Der Integrationsbenutzer braucht den Berechtigungssatz **Data Cloud Admin** oder einen gleichwertigen.

Weitere Informationen zum Konnektor für Salesforce Data 360 finden Sie in der <a href="https://docs.getcollate.io/connectors/database/data360" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Consumer Key $(id="consumerKey")

Der Consumer Key (Client-ID) Ihrer Salesforce Connected App. Sie finden ihn unter **Setup → App Manager → Ihre App → Manage Consumer Details**.
$$

$$section
### Consumer Secret $(id="consumerSecret")

Das Consumer Secret (Client Secret) Ihrer Salesforce Connected App. Sie finden es an derselben Stelle wie den Consumer Key.
$$

$$section
### Salesforce API Version $(id="salesforceApiVersion")

Die Version der Salesforce REST API, die verwendet werden soll (z. B. `63.0`). Standardwert ist `63.0`. Verwenden Sie die neueste stabile Version, die in Ihrer Org verfügbar ist.
$$

$$section
### Salesforce Domain $(id="salesforceDomain")

Die **My Domain** Ihrer Org, ohne `.salesforce.com` (z. B. `mycompany.my` für `mycompany.my.salesforce.com`). Der Client-Credentials-Flow funktioniert nur mit My Domain: Salesforce lehnt `login` und `test` mit `invalid_grant: request not supported on this domain` ab.
$$

$$section
### Pagination Limit $(id="paginationLimit")

Anzahl der Datensätze, die pro API-Seite abgerufen werden. Standardwert ist `10`. Zulässig sind Werte von `1–100`. Erhöhen Sie den Wert bei großen Katalogen, verringern Sie ihn, wenn Sie an API-Ratenlimits stoßen.
$$
