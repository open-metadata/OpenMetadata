# QuestDB

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des QuestDB-Konnektors.

## Requirements

QuestDB spricht das PostgreSQL-Wire-Protokoll (Standardport `8812`). OpenMetadata verbindet sich über `psycopg2` und liest die Metadaten über die `information_schema`-Ansichten von QuestDB aus.

Der Benutzer, der sich mit QuestDB verbindet, muss `information_schema.tables` und `information_schema.columns` lesen können. Der eingebaute Benutzer `admin` hat diesen Zugriff standardmäßig.

Weitere Informationen zum QuestDB-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/questdb" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema. QuestDB verwendet `postgresql+psycopg2`, weil es das PostgreSQL-Wire-Protokoll spricht.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu QuestDB. Der Standardbenutzer von QuestDB ist `admin`.
$$

$$section
### Auth Config $(id="authType")

QuestDB verwendet Basic Authentication (Benutzername und Passwort).
$$

## Basic Auth

$$section
### Password $(id="password")

Passwort für die Verbindung zu QuestDB. Das Standardpasswort des Benutzers `admin` ist `quest`.
$$

$$section
### Host and Port $(id="hostPort")

Host und Port des QuestDB-Dienstes für das PostgreSQL-Wire-Protokoll. Der Standardport ist `8812` (Hinweis: nicht zu verwechseln mit der Webkonsole von QuestDB auf Port `9000`). Beispiel: `localhost:8812`.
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
### Table Filter Pattern $(id="tableFilterPattern")

Regulärer Ausdruck, um nur Tabellen einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$
