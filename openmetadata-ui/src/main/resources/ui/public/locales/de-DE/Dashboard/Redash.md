# Redash

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Redash-Konnektors.

## Requirements

Die Verbindung zu Redash läuft über den Endpunkt der <a href="https://redash.io/help/user-guide/integrations-and-api/api" target="_blank">API</a>. Der Benutzer, mit dem in der Konfiguration Daten erfasst werden, braucht deshalb ausreichende Berechtigungen, um alle Daten zu sehen. Mehr zu den Berechtigungen finden Sie in der Redash-Dokumentation <a href="https://redash.io/help/user-guide/users/permissions-groups" target="_blank">hier</a>.

Weitere Informationen zum Redash-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/redash" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Username $(id="username")

Geben Sie den Benutzer für die Verbindung zu Redash an. Er braucht ausreichende Rechte, um alle Metadaten zu lesen.
$$

$$section
### Host Port $(id="hostPort")

URL der Redash-Instanz.
$$

$$section
### API Key $(id="apiKey")

API-Schlüssel der Redash-Instanz, auf die zugegriffen wird. Er hat dieselben Berechtigungen wie der Benutzer, dem er gehört, und steht auf der Profilseite des Benutzers.
$$

$$section
### Redash Version $(id="redashVersion")

Version Ihrer Redash-Instanz. Geben Sie den Zahlenwert von der Seite <a href="https://github.com/getredash/redash/releases" target="_blank">Redash Releases</a> ein.

Die Standardversion ist `10.0.0`.
$$
