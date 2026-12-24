# ADLS

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des ADLS-Konnektors.

Standardmäßig erfasst der ADLS-Konnektor nur die Container der obersten Ebene (Buckets). Wenn Sie Informationen aus ihrem Inhalt und ihre Datenmodelle extrahieren möchten, folgen Sie der <a href="https://docs.open-metadata.org/connectors/storage" target="_blank">Dokumentation</a>.

## Requirements

Folgende Berechtigungen werden in AWS benötigt:

### Berechtigungen für ADLS

Für die Extraktion der Metadaten aus Azure ADLS (Storage Account – StorageV2) brauchen Sie eine **App Registration** mit folgenden Berechtigungen auf dem Storage Account:
- Storage Blob Data Contributor
- Storage Queue Data Contributor

Weitere Informationen zum ADLS-Konnektor finden Sie in der <a href="https://docs.getcollate.io/connectors/storage/adls" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Client ID $(id="clientId")

Eine eindeutige Kennung für das Dienstkonto. Sie finden sie als Wert des Schlüssels `client_id` in der Schlüsseldatei des Dienstkontos.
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

$$section
### Key Vault Name $(id="vaultName")

Azure Key Vault dient als zentraler Secrets Manager, der vertrauliche Informationen wie Verbindungszeichenfolgen und kryptografische Schlüssel sicher speichert und verwaltet.

$$

