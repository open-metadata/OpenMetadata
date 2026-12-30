# PowerBI

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des PowerBI-Konnektors.

## Requirements

Um auf die PowerBI-APIs zuzugreifen und Dashboards, Diagramme und Datasets aus PowerBI in OpenMetadata zu importieren, ist eine **PowerBI Pro**-Lizenz erforderlich.

## PowerBI-Konto einrichten und Berechtigungen vergeben

### Schritt 1: Azure-AD-App anlegen und die PowerBI-Verwaltungskonsole konfigurieren

Folgen Sie den <a href="https://docs.microsoft.com/en-us/power-bi/developer/embedded/embed-service-principal" target="_blank">hier</a> beschriebenen Schritten, um den Dienstprinzipal der Azure-AD-Anwendung einzurichten und die PowerBI-Administratoreinstellungen zu konfigurieren.

Melden Sie sich als Administrator bei <a href="https://app.powerbi.com/" target="_blank">Power BI</a> an und erlauben Sie in den `Tenant`-Einstellungen folgende Berechtigungen:
- „Allow service principles to use Power BI APIs“,
- „Allow service principals to use read-only Power BI admin APIs“,
- „Enhance admin APIs responses with detailed metadata“,
- „Service principals can call Fabric public APIs“ (optional). Nur nötig für die Tabellen-Lineage von Dataflow-Gen2-Elementen, die mit CI/CD angelegt wurden (Git-Integration, Bereitstellungspipelines und Public-API-Szenarien): Ihre Definition wird über die Fabric API gelesen, und dafür braucht der Dienstprinzipal zusätzlich die Rolle **Contributor** in den Arbeitsbereichen, die sie enthalten. Ohne diese Einstellung werden die Dataflows und ihre Lineage zu semantischen Modellen trotzdem erfasst.

### Schritt 2: Der App die nötigen API-Berechtigungen geben

Öffnen Sie die Seite `Azure Ad app registrations`, wählen Sie Ihre App aus, fügen Sie ihr die Dashboard-Berechtigungen für den PowerBI-Dienst hinzu und erteilen Sie dafür die Administratorzustimmung:

Erforderliche Berechtigungen:
- `Dashboard.Read.All`

Optionale Berechtigungen (ohne sie lassen sich die Dataset-Informationen nicht abrufen, und Lineage und Datenmodelle werden übersprungen):
- `Dataset.Read.All`

$$note
Achten Sie darauf, dass der App im Abschnitt mit den API-Berechtigungen keine Berechtigungen für den **Tenant** erteilt werden.
Eine ausführliche Erklärung finden Sie <a href="https://stackoverflow.com/questions/71001110/power-bi-rest-api-requests-not-authorizing-as-expected" target="_blank">hier</a>.
$$

### Schritt 3: Neuen PowerBI-Arbeitsbereich anlegen

Der Dienstprinzipal funktioniert nur mit <a href="https://docs.microsoft.com/en-us/power-bi/collaborate-share/service-create-the-new-workspaces" target="_blank">neuen Arbeitsbereichen</a> (<a href="https://community.powerbi.com/t5/Service/Error-while-executing-Get-dataset-call-quot-API-is-not/m-p/912360#M85711" target="_blank">Quelle</a>).

Weitere Informationen zum PowerBI-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/powerbi" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Client ID $(id="clientId")

So erhalten Sie die Client-ID (auch Anwendungs-ID genannt):

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, mit der Sie Ihre Power-BI-Inhalte einbetten.
4. Kopieren Sie im Abschnitt `Overview` die `Application (client) ID`.
$$

$$section
### Client Secret $(id="clientSecret")

So erhalten Sie das Client-Geheimnis:

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, mit der Sie Ihre Power-BI-Inhalte einbetten.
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
3. Wählen Sie die `Azure AD`-App aus, die Sie für Power BI verwenden.
4. Kopieren Sie im Abschnitt `Overview` die `Directory (tenant) ID`.
$$

$$section
### API URL $(id="apiURL")

API-URL für die Aufrufe der PowerBI-REST-APIs, mit denen die Metadaten ausgelesen werden.

Geben Sie keine URL für die REST-APIs an, wird der Standardwert `https://api.powerbi.com` verwendet.
$$

$$section
### Authority URI $(id="authorityURI")

Um eine Token-Autorität festzulegen, können Sie eine URL angeben, die auf diese Autorität verweist.

Geben Sie keine URL für die Token-Autorität an, wird der Standardwert `https://login.microsoftonline.com/` verwendet.
$$

$$section
### Host Port $(id="hostPort")

Für die Verbindung zu Ihrer Power-BI-Instanz geben Sie die Host-URL an. Bei einer On-Premises-Installation von Power BI ist das der Domänenname Ihrer Instanz.

Geben Sie keine Host-URL an, wird für die Verbindung zu Ihrer Power-BI-Instanz der Standardwert `https://app.powerbi.com` verwendet.
$$

$$section
### Scope $(id="scope")

Damit OM die Power-BI-APIs über Ihre Azure-AD-App nutzen kann, müssen Sie folgende Bereiche (Scopes) hinzufügen:
- `https://analysis.windows.net/powerbi/api/.default`

Eine Anleitung, wie Sie diese Bereiche Ihrer App hinzufügen, finden Sie unter diesem Link: https://analysis.windows.net/powerbi/api/.default.
$$

$$section
### Pagination Entity Per Page $(id="pagination_entity_per_page")

Mit diesem Parameter legen Sie das Paginierungslimit für die Power-BI-APIs fest. Das Limit bestimmt, wie viele Datensätze pro Seite angezeigt werden.

Standardmäßig liegt das Paginierungslimit bei 100 Datensätzen. Das ist zugleich der höchste zulässige Wert.
$$

$$section
### Use Admin APIs $(id="useAdminApis")

Option für die Verwendung der PowerBI-Admin-APIs:
- `Enabled` (PowerBI-Admin-APIs verwenden)
Mit den Admin-APIs werden die Metadaten zu Dashboards und Diagrammen aus allen Arbeitsbereichen der PowerBI-Instanz abgerufen.
Für die Datasets, die für die Lineage-Informationen abgerufen werden, gibt es keine Einschränkungen.

- `Disabled` (PowerBI-APIs ohne Admin-Rechte verwenden)
Ohne Admin-APIs werden die Metadaten zu Dashboards und Diagrammen nur aus den Arbeitsbereichen abgerufen, denen die Sicherheitsgruppe des Dienstprinzipals zugewiesen ist.
Lineage-Informationen lassen sich dann außerdem nur erzeugen, wenn das Dataset ein <a href="https://learn.microsoft.com/en-us/rest/api/power-bi/push-datasets" target="_blank">Push-Dataset</a> ist.
Weitere Informationen finden Sie <a href="https://learn.microsoft.com/en-us/rest/api/power-bi/push-datasets/datasets-get-tables#limitations" target="_blank">hier</a> in der offiziellen PowerBI-Dokumentation.

$$

$$section
### Include Hidden Fields $(id="includeHiddenFields")

Option für das Erfassen der Tabellen, Spalten und Measures, die in Power BI als ausgeblendet markiert sind:
- `Enabled` (Standard)
Ausgeblendete Tabellen, Spalten und Measures werden mit dem Datenmodell des Dashboards erfasst. Ausgeblendete Measures behalten den Datentyp `MEASURE_HIDDEN`.

- `Disabled`
Ausgeblendete Tabellen, Spalten und Measures werden übersprungen. Bereits erfasste ausgeblendete Felder werden bei der nächsten Erfassung entfernt, zusammen mit ihren Tags und Beschreibungen. Metriken, die schon für Measures ausgeblendeter Tabellen angelegt wurden, werden nicht entfernt.
$$
