# Mode

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Mode-Konnektors.

## Requirements

OpenMetadata nutzt die API von Mode, die nur Mitgliedern eines Mode Business Workspace zur Verfügung steht. Über die API sind deshalb nur Ressourcen erreichbar, die zu einem Mode Business Workspace gehören.

Weitere Informationen zum Mode-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/mode" target="_blank">Dokumentation</a>.

## Zuordnung der Metadaten

- Reports aus Mode werden als Dashboards erfasst.
- Visualisierungen eines Reports werden als Diagramme erfasst.
- Jede Abfrage eines Reports wird als Dashboard-Datenmodell erfasst. Das Datenmodell enthält den Namen der Abfrage, den SQL-Text und einen Link zur Abfrage in Mode. Die Antwort von Mode zu einer Abfrage enthält keine Metadaten zu den Ergebnisspalten, deshalb werden die Spalten aus dem SQL der Abfrage abgeleitet. `SELECT *` wird zu den Spalten der Quelltabelle aufgelöst, die bereits in OpenMetadata erfasst ist. Spalten, die nur aus Literalen berechnet werden (zum Beispiel `SELECT 1 AS flag`), und Abfragen, die nicht aus genau einem `SELECT` bestehen (mehrere Anweisungen, `INSERT ... SELECT`, `CREATE TABLE ... AS`), erhalten keine Spalten.
- Der Ersteller eines Reports wird als Eigentümer des Dashboards erfasst, wenn **Include Owners** aktiviert ist und seine E-Mail-Adresse in Mode zu einem Benutzer in OpenMetadata passt.
- Lässt sich das SQL einer Abfrage auswerten und lassen sich ihre Quelltabellen auflösen, entsteht Lineage von den Tabellen zum Datenmodell der Abfrage und weiter zum Dashboard des Reports, einschließlich Lineage auf Spaltenebene von den Tabellenspalten zu den Spalten des Datenmodells. Ist die Erfassung von Datenmodellen deaktiviert oder wird das Datenmodell einer Abfrage herausgefiltert, entsteht die Lineage direkt von den Tabellen zum Dashboard.

Der Konnektor kann nur Spaces, Reports, Abfragen, Diagramme und Datenquellen erfassen, die für das API-Token sichtbar sind. Stellen Sie sicher, dass das Mitglied des Arbeitsbereichs, zu dem das Token gehört, Zugriff auf jeden Space und jeden Report hat, der katalogisiert werden soll. Wie sich die API der Quelle verhält, beschreiben der <a href="https://mode.com/developer/api-cookbook/management/get-all-reports/" target="_blank">Leitfaden zur Report-API</a> und die <a href="https://mode.com/developer/api-reference/analytics/queries/" target="_blank">Referenz zur Query-API</a> von Mode.

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port des Mode-Servers an. Geben Sie ihn als URI im Format `https://app.mode.com` an.
$$

$$section
### Access Token $(id="accessToken")

So erhalten Sie das Zugriffstoken:
1. Öffnen Sie die Startseite Ihrer Mode-Instanz.
2. Klicken Sie oben links auf Ihren Namen und dann auf `My Account`.
3. Klicken Sie links auf `API Tokens`.
4. Um ein neues API-Token mit Passwort zu erzeugen, geben Sie einen Namen für das Token ein und klicken Sie auf `Create token`.
5. Kopieren Sie das erzeugte Zugriffstoken und das Passwort.

Ausführliche Informationen finden Sie in der offiziellen <a href="https://mode.com/developer/api-reference/introduction/" target="_blank">Dokumentation</a>.
$$

$$section
### Access Token Password $(id="accessTokenPassword")

Kopieren Sie das Passwort des Zugriffstokens aus dem Schritt oben, in dem das neue Token erzeugt wird.

Ausführliche Informationen finden Sie in der offiziellen <a href="https://mode.com/developer/api-reference/introduction/" target="_blank">Dokumentation</a>.
$$

$$section
### Workspace Name $(id="workspaceName")

Name des Arbeitsbereichs in Mode.
$$

$$section
### Filter Query Param $(id="filterQueryParam")

Dieser Wert ist der Abfrageparameter `filter`, der beim Ermitteln der Reports an die Spaces-API von Mode übergeben wird.
Unterstützt werden die Werte `all` und `custom`. Bleibt das Feld leer, wird `all` verwendet.

$$
