# SFTP

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des SFTP-Konnektors.

## Requirements

Um Metadaten von einem SFTP-Server zu extrahieren, braucht der Benutzer Lesezugriff auf die Verzeichnisse und Dateien, die katalogisiert werden sollen.

Weitere Informationen zum SFTP-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/drive/sftp" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host $(id="host")
Hostname oder IP-Adresse des SFTP-Servers (z. B. `sftp.example.com` oder `192.168.1.100`).
$$

$$section
### Port $(id="port")
Portnummer des SFTP-Servers. Standardwert ist `22`.
$$

$$section
### Authentication Type $(id="authType")
Authentifizierungsmethode für die Verbindung zum SFTP-Server. Zur Auswahl stehen:
- **Username/Password**: Authentifizierung mit Benutzername und Passwort.
- **Private Key**: Authentifizierung mit einem privaten SSH-Schlüssel im PEM-Format. Unterstützt werden RSA-, Ed25519-, ECDSA- und DSS-Schlüssel.
$$

$$section
### Username $(id="username")
Benutzername für die Authentifizierung am SFTP-Server.
$$

$$section
### Password $(id="password")
Passwort für die Authentifizierung mit Benutzername und Passwort.
$$

$$section
### Private Key $(id="privateKey")
Inhalt des privaten SSH-Schlüssels im PEM-Format für die schlüsselbasierte Authentifizierung. Unterstützt werden RSA-, Ed25519-, ECDSA- und DSS-Schlüssel.
$$

$$section
### Private Key Passphrase $(id="privateKeyPassphrase")
Passphrase zum Entschlüsseln des privaten Schlüssels, falls der Schlüssel verschlüsselt ist. Lassen Sie das Feld leer, wenn der Schlüssel keine Passphrase hat.
$$

$$section
### Root Directories $(id="rootDirectories")
Liste der Stammverzeichnisse, in denen nach Dateien und Unterverzeichnissen gesucht wird. Standardwert ist `/` (das Home-Verzeichnis des Benutzers). Sie können mehrere Verzeichnisse angeben, um die Erfassung auf bestimmte Pfade auf dem Server zu beschränken.
$$

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Directory Filter Pattern $(id="directoryFilterPattern")
Regulärer Ausdruck, um nur Verzeichnisse einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$

$$section
### File Filter Pattern $(id="fileFilterPattern")
Regulärer Ausdruck, um nur Dateien einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$

$$section
### Structured Data Files Only $(id="structuredDataFilesOnly")
Ist die Option aktiviert, werden nur strukturierte Datendateien (CSV, TSV) katalogisiert, aus denen sich ein Schema extrahieren lässt. Unstrukturierte Dateien wie Bilder, PDFs und Videos werden übersprungen. Standardwert ist `false`.
$$

$$section
### Extract Sample Data $(id="extractSampleData")
Ist die Option aktiviert, werden Beispieldaten aus strukturierten Dateien (CSV, TSV) extrahiert. Standardmäßig deaktiviert, um zusätzliche Last zu vermeiden.
$$
