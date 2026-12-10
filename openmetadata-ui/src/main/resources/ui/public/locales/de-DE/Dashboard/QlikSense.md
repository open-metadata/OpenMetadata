# QlikSense

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Metabase-Konnektors.

## Requirements

Die Metadaten werden über die <a href="https://help.qlik.com/en-US/sense-developer/May2023/Subsystems/EngineAPI/Content/Sense_EngineAPI/introducing-engine-API.htm" target="_blank">Qlik Sense Engine JSON API</a> ausgelesen.

Weitere Informationen zum Qlik-Sense-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/qliksense" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Qlik Sense Base URL $(id="displayUrl")

Dieses Feld enthält die Basis-URL Ihres Qlik-Sense-Portals. Sie wird verwendet, um die Links zu Dashboards und Diagrammen zu erzeugen. 

Beispiel: `https://server.domain.com` oder `https://server.domain.com/<virtual-proxy-path>`
$$

$$section
### Qlik Engine JSON API Websocket URL $(id="hostPort")

Geben Sie die WebSocket-URL der Qlik Sense Engine JSON API ein. Weitere Details finden Sie in <a href="https://help.qlik.com/en-US/sense-developer/May2023/Subsystems/EngineAPI/Content/Sense_EngineAPI/GettingStarted/connecting-to-engine-api.htm" target="_blank">diesem</a> Dokument.

Beispiel: `wss://server.domain.com:4747` oder `wss://server.domain.com[/virtual proxy]`

**Hinweis:** Geben Sie hier die WebSocket-URL an. Sie beginnt mit `wss://` oder `ws://`.
$$

$$section
### Client Certificate Value $(id="clientCertificateData")

Dieses Feld enthält den Inhalt des Zertifikats `client.pem`, das für die Authentifizierung erforderlich ist.


Achten Sie darauf, den Schlüssel im richtigen Format zu übergeben. Wenn Ihr Zertifikat so aussieht:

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

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der private Schlüssel, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN CERTIFICATE-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END CERTIFICATE-----\n
```
$$


$$section
### Client Key Certificate Value $(id="clientKeyCertificateData")

Dieses Feld enthält den Inhalt des Zertifikats `client_key.pem`, das für die Authentifizierung erforderlich ist.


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
### Root Certificate Value $(id="rootCertificateData")

Dieses Feld enthält den Inhalt des Zertifikats `root.pem`, das für die Authentifizierung erforderlich ist.


Achten Sie darauf, den Schlüssel im richtigen Format zu übergeben. Wenn Ihr Zertifikat so aussieht:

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

Ersetzen Sie die Zeilenumbrüche durch `\n`. Der private Schlüssel, den Sie übergeben, sollte dann so aussehen:

```
-----BEGIN CERTIFICATE-----\nMII..\nMBQ...\nCgU..\n8Lt..\n...\nh+4=\n-----END CERTIFICATE-----\n
```
$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung.
$$

$$section
### SSL Certificate $(id="sslCertificate")
Das SSL-Zertifikat für die Client-Authentifizierung.
$$

$$section
### SSL Key $(id="sslKey")
Der private Schlüssel zum SSL-Zertifikat.
$$

$$section
### Staging Directory Path $(id="stagingDir")

Dieses Feld enthält den Pfad zu einem temporären Staging-Verzeichnis. Dort werden die Zertifikate während der Erfassung zwischengespeichert und nach Abschluss des Erfassungs-Jobs gelöscht. 
$$

$$section
### Client Certificate Path $(id="clientCertificate")

Dieses Feld enthält den Pfad des Zertifikats `client.pem`, das für die Authentifizierung erforderlich ist. 

Beispiel: `/path/to/client.pem`
$$


$$section
### Client Key Certificate Path $(id="clientKeyCertificate")

Dieses Feld enthält den Pfad des Zertifikats `client_key.pem`, das für die Authentifizierung erforderlich ist. 

Beispiel: `/path/to/client_key.pem`
$$


$$section
### Root Certificate Path $(id="rootCertificate")

Dieses Feld enthält den Pfad des Zertifikats `root.pem`, das für die Authentifizierung erforderlich ist. 

Beispiel: `/path/to/root.pem`
$$

$$section
### User Directory $(id="userDirectory")

Dieses Feld enthält das Benutzerverzeichnis des Benutzers.
$$



$$section
### User ID $(id="userId")

Dieses Feld enthält die Benutzer-ID des Benutzers.
$$


$$section
### Validate Host Name $(id="validateHostName")

Aktivieren oder deaktivieren Sie dieses Feld, um den Hostnamen gegen die angegebenen Zertifikate zu prüfen.
$$