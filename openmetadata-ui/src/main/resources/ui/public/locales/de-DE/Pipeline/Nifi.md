# Nifi
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Nifi-Konnektors.

## Requirements
OpenMetadata unterstützt für den Nifi-Konnektor 2 Verbindungsarten:
- **Basic Authentication**: Anmeldung bei Nifi mit Benutzername und Passwort. 
- **Client Certificate Authentication**: Anmeldung mit den Dateien für CA, Client-Zertifikat und Client-Schlüssel

Weitere Informationen zum Nifi-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/nifi" target="_blank">Dokumentation</a>.

## Verbindungsdaten
$$section
### Host and Port $(id="hostPort")
URI für die Verwaltung des Pipeline-Dienstes. Geben Sie sie als URI-String im Format `scheme://hostname:port` an, z. B. `http://localhost:8443` oder `http://host.docker.internal:8443`.
$$

$$section
### Nifi Config $(id="nifiConfig")
OpenMetadata unterstützt die Basisauthentifizierung (Benutzername und Passwort) und die Authentifizierung mit Client-Zertifikat. Mehr dazu im Abschnitt zu den Anforderungen.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Nifi. Dieser Benutzer sollte Anfragen an die Nifi-API senden und auf den Endpunkt `Resources` zugreifen dürfen.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu Nifi.
$$

$$section
### Verify SSL $(id="verifySSL")
Ob bei der Authentifizierung das SSL-Zertifikat geprüft werden soll.
$$

$$section
### Certificate Authority Path $(id="certificateAuthorityPath")
Pfad zur Datei der Zertifizierungsstelle (CA). Mit diesem Zertifikat wird Ihr digitales Zertifikat gespeichert und ausgestellt. Dieser Parameter ist optional. Fehlt er, wird die SSL-Prüfung übersprungen; das kann ein schwerwiegendes Sicherheitsproblem sein.

**Wichtig:** Diese Datei muss dort erreichbar sein, wo der Erfassungsworkflow läuft. Wenn Sie zum Beispiel den Docker-Container von OpenMetadata Ingestion verwenden, muss die Datei in diesem Container liegen.
$$

$$section
### Client Certificate Path $(id="clientCertificatePath")
Pfad zur Datei mit dem Client-Zertifikat.

**Wichtig:** Diese Datei muss dort erreichbar sein, wo der Erfassungsworkflow läuft. Wenn Sie zum Beispiel den Docker-Container von OpenMetadata Ingestion verwenden, muss die Datei in diesem Container liegen.
$$

$$section
### Client Key Path $(id="clientkeyPath")
Pfad zur Datei mit dem Client-Schlüssel.

**Wichtig:** Diese Datei muss dort erreichbar sein, wo der Erfassungsworkflow läuft. Wenn Sie zum Beispiel den Docker-Container von OpenMetadata Ingestion verwenden, muss die Datei in diesem Container liegen.
$$
