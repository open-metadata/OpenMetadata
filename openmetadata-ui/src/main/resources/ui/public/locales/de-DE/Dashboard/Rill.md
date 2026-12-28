# Rill

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Rill-Konnektors.

## Metadaten

Der Konnektor erfasst Explores und Canvases aus Rill als Dashboards, die
Komponenten eines Canvas als Diagramme und Models und Metrics Views aus Rill als
Dashboard-Datenmodelle. Ist die Erfassung von Datenmodellen aktiviert, meldet er
außerdem die Abhängigkeiten der Models und die Lineage von Metrics Views zu Dashboards.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Die URL der Rill-Runtime, auf der das zu erfassende Projekt läuft. Für Rill Cloud
verwenden Sie den Endpunkt des Projekts:
`https://api.rilldata.com/v1/orgs/<organization>/projects/<project>`.

Für ein lokales Projekt in Rill Developer ist das in der Regel
`http://localhost:9009`.

Projekt-URLs auf Branch-Ebene (mit `/branch/<branch>` am Ende) werden noch nicht
unterstützt; verwenden Sie den Endpunkt des Projekts ohne Branch-Teil.
$$

$$section
### API Token $(id="token")

Ein Bearer-Token, mit dem Anfragen an die Rill-Runtime authentifiziert werden. Dieses
Token ist **erforderlich**, wenn Sie sich mit einem Projekt in Rill Cloud verbinden.
Lassen Sie es leer, wenn Sie sich mit einer lokalen Runtime von Rill Developer verbinden,
die keine Authentifizierung verlangt.
$$

$$section
### Verify SSL $(id="verifySSL")

Ob das SSL-Zertifikat der Rill-Runtime geprüft wird. Standardmäßig aktiviert;
deaktivieren Sie die Prüfung nur für eine lokale Runtime mit selbstsigniertem Zertifikat.
$$
