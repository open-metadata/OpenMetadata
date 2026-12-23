# Looker

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Looker-Konnektors.

## Requirements

Aus Looker werden zwei Arten von Metadaten erfasst:
- Dashboards und Diagramme
- LookML-Modelle

Für die Berechtigungen wird ein Benutzer mit Zugriff auf die Dashboards und LookML-Explores benötigt, die erfasst werden sollen. Ihre API-Anmeldedaten können Sie nach dieser <a href="https://cloud.google.com/looker/docs/api-auth" target="_blank">Dokumentation</a> erstellen.

LookML-Views sind im Looker SDK allerdings nicht enthalten. Diese Informationen müssen stattdessen direkt aus dem GitHub-Repository mit den `.lkml`-Quelldateien ausgelesen werden. Dafür ist ein GitHub-Token mit Lesezugriff auf das Repository erforderlich. Folgen Sie dazu den Schritten in der <a href="https://docs.github.com/en/enterprise-server@3.4/authentication/keeping-your-account-and-data-secure/creating-a-personal-access-token" target="_blank">Dokumentation</a> von GitHub.

$$note

Die GitHub-Anmeldedaten sind vollständig optional. Beachten Sie nur, dass ohne sie keine Metadaten aus LookML-Views erfasst werden können, auch nicht deren Lineage zu den Quelldatenbanken.

$$

Weitere Informationen zum Looker-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/looker" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Client ID $(id="clientId")

Client-ID des Benutzers für die Authentifizierung beim SDK. Der Benutzer sollte berechtigt sein, alle Metadaten in Looker zu lesen.

$$

$$section
### Client Secret $(id="clientSecret")

Client-Geheimnis des Benutzers zur angegebenen Client-ID.

$$

$$section
### Host Port $(id="hostPort")

URL der Looker-Instanz, z. B. `https://my-company.region.looker.com`

$$

### GitHub Credentials

Wenn Sie GitHub-Anmeldedaten angeben, um LookML-Views zu erfassen:

$$section
#### Repository Owner $(id="repositoryOwner")

Der Eigentümer (Benutzer oder Organisation) eines GitHub-Repositorys. In https://github.com/open-metadata/OpenMetadata ist der Eigentümer zum Beispiel `open-metadata`.

$$

$$section
#### Repository Name $(id="repositoryName")

Der Name eines GitHub-Repositorys. In https://github.com/open-metadata/OpenMetadata ist der Name zum Beispiel `OpenMetadata`.

$$

$$section
#### API Token $(id="token")

Token für die Nutzung der API. Es ist für private Repositorys erforderlich und stellt sicher, dass keine API-Limits erreicht werden.

Folgen Sie diesen <a href="https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/creating-a-personal-access-token#creating-a-fine-grained-personal-access-token" target="_blank">Schritten</a>, um ein Fine-grained Personal Access Token zu erstellen.

Wählen Sie bei der Konfiguration für den Repository-Zugriff `Only select repositories` und das Repository mit Ihren LookML-Dateien. Unter `Repository Permissions` reicht dann für `Contents` die Berechtigung `Read-only`.

$$note

**Wichtig für Organisationen mit SAML SSO:**

Wenn in Ihrer GitHub-Organisation SAML Single Sign-On (SSO) aktiviert ist, müssen Sie Ihr Personal Access Token nach dem Erstellen für den SSO-Zugriff autorisieren. Ohne diese Autorisierung erhalten Sie beim Klonen des Repositorys einen 403-Fehler.

Folgen Sie diesen <a href="https://docs.github.com/en/enterprise-cloud@latest/authentication/authenticating-with-single-sign-on/authorizing-a-personal-access-token-for-use-with-single-sign-on" target="_blank">Schritten</a>, um Ihr Token für die Verwendung mit SAML SSO zu autorisieren.

$$

$$
