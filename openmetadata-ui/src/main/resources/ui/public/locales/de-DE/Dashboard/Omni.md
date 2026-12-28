# Omni

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Omni-Konnektors.

## Requirements

OpenMetadata nutzt die REST API von Omni. Mehr dazu erfahren Sie in der <a href="https://docs.omni.co/api" target="_blank">Omni-API-Dokumentation</a>. Sie benötigen einen Organization API Key oder ein Personal Access Token (PAT) mit Zugriff auf Ihre Modelle und Dokumente. Der Konnektor erfasst Omni-Modelle und -Topics als Datenmodelle, Dokumente bzw. Workbooks als Dashboards (mit ihren Kacheln als Diagramme) und erstellt die Lineage von den Tabellen Ihres Data Warehouse über die Topics bis zu den Dashboards.

Weitere Informationen zum Omni-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/omni" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")

Die Basis-URL der API Ihrer Omni-Instanz im Format `https://<your-org>.omniapp.co/api`. Das ist Ihre Omni-Anmelde-URL mit angehängtem `/api`.
$$

$$section
### API Token $(id="token")

Das API-Token für die Authentifizierung bei Omni. Es wird als `Bearer`-Token im Header `Authorization` gesendet. Sie können einen Organization API Key (von einem Organization Admin erstellt) oder ein Personal Access Token verwenden. Siehe die <a href="https://docs.omni.co/api/authentication" target="_blank">Dokumentation zur Authentifizierung</a>.
$$

$$section
### Verify SSL $(id="verifySSL")

Prüfung des SSL-Zertifikats durch den Client. Wenn Sie diese Option aktivieren, konfigurieren Sie auch die SSLConfig.
$$

$$section
### SSL Config $(id="sslConfig")

SSL-Konfiguration des Clients. Geben Sie ein CA-Zertifikat an, wenn Sie sich mit einer Omni-Instanz hinter einer internen Zertifizierungsstelle verbinden.
$$
