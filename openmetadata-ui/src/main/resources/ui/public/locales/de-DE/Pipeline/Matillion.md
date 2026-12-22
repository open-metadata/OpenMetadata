# Matillion 

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Matillion-Konnektors.

## Requirements:

Um Metadaten aus Matillion zu extrahieren, brauchen Sie einen Benutzer mit den folgenden Berechtigungen:

- Berechtigung `API` (beim Anlegen des Benutzers unter „Admin“ -> „User“)

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")
Dieser Parameter gibt an, unter welcher Netzwerkadresse Ihre Matillion-ETL-Instanz erreichbar ist, bestehend aus dem Hostnamen.
Geben Sie ihn als URI an, je nach Sicherheitsanforderungen im Format `http://hostname` oder `https://hostname`.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Matillion. Damit Metadaten extrahiert werden können, sollte dieser Benutzer Zugriff auf die APIs haben. Andere Workflows können andere Berechtigungen erfordern, mehr dazu im Abschnitt oben.
$$

$$section
### Password $(id="password")
Passwort des Benutzerkontos für die Verbindung zu Matillion.
$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung.
$$
