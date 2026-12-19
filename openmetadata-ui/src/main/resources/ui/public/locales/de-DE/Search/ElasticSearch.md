# ElasticSearch

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des ElasticSearch-Konnektors. Die vollständige Dokumentation zu ElasticSearch finden Sie <a href="https://docs.open-metadata.org/connectors/search/elasticsearch" target="_blank">hier</a>.

## Requirements

Die Metadaten von ElasticSearch werden über die <a href="https://www.elastic.co/guide/en/elasticsearch/reference/current/rest-apis.html" target="_blank">API</a> ausgelesen. Für diese Erfassung brauchen Sie nur einen Benutzer mit Berechtigungen für die ElasticSearch-Instanz.

Weitere Informationen zum ElasticSearch-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/search/elasticsearch" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Dieser Parameter gibt Host und Port der ElasticSearch-Instanz an. Geben Sie ihn als Zeichenfolge im Format `http://hostname:port` an. Sie können hostPort zum Beispiel auf `http://localhost:9200` oder `https://localhost:9200` setzen.

Wenn Sie die Erfassung von OpenMetadata in Docker ausführen und Ihre Dienste unter `localhost` laufen, verwenden Sie `http://host.docker.internal:9200` als Wert.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu ElasticSearch. Erforderlich, wenn in ElasticSearch die Basic Authentication aktiviert ist.
$$

$$section
### Password $(id="password")
Passwort des Benutzerkontos für die Verbindung zu ElasticSearch.
$$


$$section
### API Key $(id="apiKey")
API-Schlüssel für die Verbindung zu ElasticSearch. Erforderlich, wenn in ElasticSearch die Authentifizierung per API-Schlüssel aktiviert ist.
$$

$$section
### API Key ID $(id="apiKeyId")
Geben Sie bei der Authentifizierung per API-Schlüssel die API Key ID an, falls dem API-Schlüssel eine zugeordnet ist. Andernfalls kann dieses Feld leer bleiben.
$$


$$section
### SSL Certificates $(id="certificates")
Wenn für Ihre ElasticSearch-Instanz SSL/TLS aktiviert ist, müssen Sie die passenden SSL-Zertifikate übergeben, damit die Kommunikation mit der ElasticSearch-Instanz funktioniert. Sie können entweder angeben, wo diese Zertifikate gespeichert sind, oder die Werte der Zertifikate direkt übergeben.
$$

$$section
### CA Certificate Path $(id="caCertPath")
Dieses Feld gibt den Pfad des CA-Zertifikats an, das für die Authentifizierung nötig ist. 
$$

$$section
### Client Certificate Path $(id="clientCertPath")
Dieses Feld gibt den Pfad des Client-Zertifikats an, das für die Authentifizierung nötig ist. 
$$


$$section
### Private Key Path $(id="privateKeyPath")
Dieses Feld gibt den Pfad des Client-Schlüssels (privaten Schlüssels) an, der für die Authentifizierung nötig ist. 
$$


$$section
### CA Certificate Value $(id="caCertValue")

Dieses Feld gibt den Wert des CA-Zertifikats an, das für die Authentifizierung nötig ist.


Achten Sie darauf, den Wert des Zertifikats im richtigen Format zu übergeben. Wenn Ihr Zertifikat so aussieht:

```
-----BEGIN CERTIFICATE-----
MII..
MBQ...
CgU..
8Lt..
...
h+4=
-----END CERTIFICATE-----
```

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der Wert, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN CERTIFICATE-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END CERTIFICATE-----\n
```
$$

$$section
### Client Certificate Value $(id="clientCertValue")

Dieses Feld gibt den Wert des Client-Zertifikats an, das für die Authentifizierung nötig ist.


Achten Sie darauf, den Wert im richtigen Format zu übergeben. Wenn Ihr Zertifikat so aussieht:

```
-----BEGIN CERTIFICATE-----
MII..
MBQ...
CgU..
8Lt..
...
h+4=
-----END CERTIFICATE-----
```

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der Wert, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN CERTIFICATE-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END CERTIFICATE-----\n
```
$$


$$section
### Private Key Value $(id="privateKeyValue")

Dieses Feld gibt den Wert des privaten Schlüssels an, der für die Authentifizierung nötig ist.


Achten Sie darauf, den Schlüssel im richtigen Format zu übergeben. Wenn Ihr Zertifikat so aussieht:

```
-----BEGIN RSA PRIVATE KEY-----
MII..
MBQ...
CgU..
8Lt..
...
h+4=
-----END RSA PRIVATE KEY-----
```

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der private Schlüssel, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN CERTIFICATE-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END CERTIFICATE-----\n
```
$$


$$section
### Staging Directory Path $(id="stagingDir")

Dieses Feld enthält den Pfad zu einem temporären Staging-Verzeichnis. Dort werden die Zertifikate während der Erfassung zwischengespeichert und nach Abschluss des Erfassungs-Jobs gelöscht. 
$$