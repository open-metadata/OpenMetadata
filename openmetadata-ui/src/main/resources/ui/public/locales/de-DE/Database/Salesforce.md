
# Salesforce

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Salesforce-Konnektors.

## Requirements

Um Salesforce-Metadaten zu extrahieren, brauchen Sie die folgenden Berechtigungen:

- **API-Zugriff**: Sie brauchen in Ihrer Salesforce-Organisation die Berechtigung „API Enabled“.
- **Objektberechtigungen**: Sie brauchen Lesezugriff auf die Salesforce-Objekte, die Sie erfassen möchten.

Weitere Informationen zum Salesforce-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/salesforce" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Salesforce. Der Benutzer braucht die Zugriffsrechte, die unter den Anforderungen beschrieben sind.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Salesforce.
$$

$$section
### Security Token $(id="securityToken")

Das Salesforce Security Token ist nötig, um über die APIs auf die Metadaten zuzugreifen. Wie Sie das Security Token erhalten, beschreibt <a href="https://help.salesforce.com/s/articleView?id=sf.user_security_token.htm&type=5" target="_blank">diese Anleitung</a>.
$$

$$section
### Consumer Key $(id="consumerKey")

Consumer Key von Salesforce für die Authentifizierung mit OAuth 2.0. Sie erhalten ihn aus der Konfiguration Ihrer Salesforce Connected App.
$$

$$section
### Consumer Secret $(id="consumerSecret")

Consumer Secret von Salesforce für die Authentifizierung mit OAuth 2.0. Sie erhalten es aus der Konfiguration Ihrer Salesforce Connected App.
$$

$$section
### Organization ID $(id="organizationId")

Die Salesforce Organization ID ist die eindeutige Kennung Ihrer Salesforce-Identität. Wie Sie Ihre Salesforce Organization ID finden, beschreibt <a href="https://help.salesforce.com/s/articleView?id=000385215&type=1" target="_blank">diese Anleitung</a>.

**Hinweis**: Geben Sie hier die `15`-stellige Organization ID an, z. B. `00DIB000004nDEq`. Sie finden sie mit den Schritten aus der oben genannten Anleitung (`Salesforce dashboard->Setup->Company Profile->Company Information->Salesforce.com Organization Id`).

**Hinweis**: Wenn Sie ohne Token (nur mit der Organization ID) auf die Salesforce-Metadaten zugreifen möchten, müssen Sie Ihre IP-Adresse in die vertrauenswürdigen IP-Bereiche eintragen. Das konfigurieren Sie unter (`Salesforce dashboard->Setup->Security->Network Access->Trusted IP Ranges`). Wie Sie Ihre IP-Adresse in die vertrauenswürdigen IP-Bereiche eintragen, beschreibt die Seite <a href="https://help.salesforce.com/s/articleView?id=sf.security_networkaccess.htm&type=5" target="_blank">hier</a>.
$$

$$section
### Object Names $(id="sobjectNames")

Geben Sie eine Liste der Namen von Salesforce-Objekten an, die erfasst werden sollen. Verwenden Sie das, wenn Sie Metadaten bestimmter Objekte erfassen möchten (z. B. Contact, Account, Lead, Opportunity).

Ist die Liste gefüllt, werden nur diese Objekte erfasst. Lassen Sie sie leer, um alle Objekte zu erfassen (die Sie dann mit dem Filtermuster „Tabellen“ eingrenzen können).
$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:

```
Database Service > Database > Schema > Table
```

Bei Salesforce gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Salesforce API Version $(id="salesforceApiVersion")

Die Version der Salesforce API, die verwendet werden soll.

Wie Sie die API-Version ermitteln, beschreiben die <a href="https://help.salesforce.com/s/articleView?id=000386929&type=1" target="_blank">hier</a> genannten Schritte.
Geben Sie den Zahlenwert in das Feld ein, zum Beispiel `42.0`.

$$

$$section
### Salesforce Domain $(id="salesforceDomain")

Beim Verbinden mit Salesforce können Sie die Domain angeben, über die auf die Plattform zugegriffen wird. Üblich sind `login` und `test`, Sie können aber auch Salesforce My Domain verwenden.
Standardmäßig wird die Domain `login` verwendet.

$$


$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung bei der Verbindung zu Salesforce.
$$

$$section
### SSL Certificate $(id="sslCertificate")
Geben Sie den Pfad zur Datei mit dem SSL-Client-Zertifikat an (`ssl_cert`)
$$

$$section
### SSL Key $(id="sslKey")
Geben Sie den Pfad zur SSL-Schlüsseldatei an (`ssl_key`)
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
