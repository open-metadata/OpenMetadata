# Solr

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für Apache Solr. Die vollständige Dokumentation zu Solr finden Sie <a href="https://solr.apache.org/guide/solr/latest/" target="_blank">hier</a>.

## Requirements

Die Metadaten von Solr werden über die <a href="https://solr.apache.org/guide/solr/latest/configuration-guide/collections-api.html" target="_blank">HTTP-APIs</a> ausgelesen. Für diese Erfassung brauchen Sie nur einen Benutzer, der in der Solr-Instanz die Collections und ihr Schema lesen darf. Derselbe Konnektor funktioniert für ein eigenständiges Solr und für SolrCloud. Geben Sie als Host einen beliebigen Knoten des Clusters an.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Basis-URL der Solr-Instanz im Format `http://hostname:port/solr`, z. B. `http://localhost:8983/solr` oder `https://localhost:8983/solr`.

Wenn Sie die Erfassung von OpenMetadata in Docker ausführen und Ihre Dienste unter `localhost` laufen, verwenden Sie `http://host.docker.internal:8983/solr` als Wert.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Solr. Nur erforderlich, wenn in Solr die Basic Authentication aktiviert ist.
$$

$$section
### Password $(id="password")
Passwort des Benutzerkontos für die Verbindung zu Solr. Nur erforderlich, wenn in Solr die Basic Authentication aktiviert ist.
$$

$$section
### Verify SSL $(id="verifySSL")
Richtlinie für die SSL-Prüfung auf Clientseite bei Verbindungen über HTTPS. Mit `validate` wird das Serverzertifikat gegen ein CA-Zertifikat geprüft (konfigurieren Sie dazu „SSL Config“ weiter unten), mit `ignore` wird die Prüfung übersprungen, und `no-ssl` verwenden Sie bei Verbindungen über reines HTTP.
$$

$$section
### SSL Config $(id="sslConfig")
SSL-Konfiguration des Clients, die verwendet wird, wenn `Verify SSL` auf `validate` steht. Geben Sie das CA-Zertifikat an, mit dem das Zertifikat des Solr-Servers geprüft wird.
$$

$$section
### CA Certificate $(id="caCertificate")
Das CA-Zertifikat für die SSL-Prüfung (`__root.pem`).
$$

$$section
### Connection Timeout in Seconds $(id="connectionTimeoutSecs")
Die maximale Zeit in Sekunden, die beim Aufbau einer Verbindung zur Solr-Instanz gewartet wird. Standardwert: 30 Sekunden.
$$
