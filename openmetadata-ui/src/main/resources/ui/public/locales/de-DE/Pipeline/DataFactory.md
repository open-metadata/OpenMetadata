# Data Factory
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des DataFactory-Konnektors.

## Requirements

Das Ingestion-Framework verbindet sich über die <a href="https://learn.microsoft.com/en-us/rest/api/datafactory/v2" target="_blank">Azure Data Factory APIs</a> mit der Data Factory und ruft die Metadaten ab.

Weitere Informationen zum Azure-Data-Factory-Konnektor finden Sie in der <a href="https://docs.getcollate.io/connectors/pipeline/datafactory" target="_blank">Dokumentation</a>.


## Berechtigungen

Stellen Sie sicher, dass der verwendete Dienstprinzipal bzw. die verwaltete Identität in der Data-Factory-Ressource die nötigen Berechtigungen hat (mindestens die Rolle „Reader“, „Contributor“ oder „Data Factory Contributor“).


## Verbindungsdaten
$$section
### Subscription ID $(id="subscription_id")
Die eindeutige Kennung Ihres Azure-Abonnements. Öffnen Sie im Azure-Portal „Subscriptions“ > Ihr Abonnement > „Overview“. Dort wird die Subscription ID angezeigt.
$$

$$section
### Resource Group name $(id="resource_group_name")
Der Name der Ressourcengruppe, die Ihre Data-Factory-Instanz enthält. Öffnen Sie im Azure-Portal „Resource Groups“, suchen Sie Ihre Ressourcengruppe und notieren Sie den Namen.
$$

$$section
### Azure Data Factory name $(id="factory_name")
Der Name Ihrer Data-Factory-Instanz. Öffnen Sie im Azure-Portal „Data Factories“ und suchen Sie Ihre Data Factory. Dort wird ihr Name angezeigt.
$$

$$section
### Azure Data Factory pipeline runs day filter $(id="run_filter_days")
Zeitraum in Tagen für das Filtern der Pipeline-Ausführungen. Er legt fest, wie viele Tage ab dem aktuellen Datum zurück nach Pipeline-Ausführungen gesucht wird, und filtert die Ausführungen innerhalb dieses Zeitraums. Standardwert sind `7` Tage. `Optional`
$$

$$section
### Azure Data Factory Configuration $(id="configSource")
$$

$$section
### Client ID $(id="clientId")
So erhalten Sie die Client-ID (auch Anwendungs-ID genannt):

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für diese Verbindung verwenden.
4. Kopieren Sie im Abschnitt „Overview“ die `Application (client) ID`.

$$

$$section
### Client Secret $(id="clientSecret")
So erhalten Sie das Client-Geheimnis:

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für diese Verbindung verwenden.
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
### Account Name $(id="accountName")

So finden Sie Schritt für Schritt den Kontonamen eines Azure-Data-Lake-Storage-Kontos:

1. Melden Sie sich beim Azure-Portal an und öffnen Sie die Seite `Storage accounts`.
2. Suchen Sie das Data-Lake-Storage-Konto, auf das Sie zugreifen möchten, und klicken Sie auf seinen Namen.
3. Suchen Sie auf der Übersichtsseite des Kontos das Feld `Account name`. Das ist die eindeutige Kennung des Data-Lake-Storage-Kontos.
4. Mit diesem Kontonamen können Sie auf die Ressourcen des Kontos zugreifen und sie verwalten, etwa Container und Verzeichnisse anlegen und verwalten.
$$

