# Amundsen

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Amundsen-Konnektors.

## Requirements

Für die Verbindung zu Amundsen müssen Host und Port mit einem Präfix übergeben werden, etwa:
1. `bolt` (empfohlen)
2. `neo4j`
3. `neo4j+ssc`

Weitere Informationen zum Amundsen-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/metadata/amundsen" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Username $(id="username")

Benutzername für die Neo4j-Verbindung von Amundsen.
$$

$$section
### Password $(id="password")

Passwort für die Neo4j-Verbindung von Amundsen.
$$

$$section
### Host Port $(id="hostPort")

Host und Port der Neo4j-Verbindung von Amundsen. Erwartet wird ein URI-Format wie `bolt://localhost:7687`.
$$

$$section
### Max Connection Life Time $(id="maxConnectionLifeTime")

Maximale Lebensdauer einer Verbindung für die Neo4j-Verbindung von Amundsen.
$$

$$section
### Validate SSL $(id="validateSSL")

Aktiviert die SSL-Prüfung für die Neo4j-Verbindung von Amundsen.
$$

$$section
### Encrypted $(id="encrypted")

Aktiviert die Verschlüsselung für die Neo4j-Verbindung von Amundsen.
$$
