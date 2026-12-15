# NATS

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des NATS-Konnektors.

## Requirements

Für die Verbindung zu NATS muss auf dem Server **JetStream aktiviert** sein. Starten Sie Ihren NATS-Server mit dem Flag `-js` oder setzen Sie `jetstream: enabled` in der Serverkonfiguration.

$$note
Nur **JetStream-Streams** werden als Topics in OpenMetadata erfasst. Subjects von Core NATS (ohne JetStream) lassen sich über die API nicht auflisten und werden deshalb nicht unterstützt.
$$

$$note
Die Erfassung der Schemas ist optional. Sie setzt einen **JetStream-KV-Bucket** voraus, dessen Schlüssel den Namen der Streams entsprechen und dessen Werte den Schematext enthalten (Avro-JSON, JSON Schema oder Protobuf). Zum Aktivieren konfigurieren Sie `Schema KV Bucket`.
$$

## Verbindungsdaten

$$section
### NATS Servers $(id="natsServers")

Kommagetrennte Liste der URLs der NATS-Server. Jede URL sollte Protokoll und Port enthalten.

Beispiel: `nats://host1:4222,nats://host2:4222`

Für TLS-Verbindungen verwenden Sie: `tls://host1:4222`
$$

$$section
### Authentication Type $(id="authType")

Wählen Sie die Authentifizierung per „Username and Password“, „Token“ oder „NKey Seed“. Lassen Sie dieses Feld leer, wenn der NATS-Server anonyme Verbindungen erlaubt.

Es kann immer nur eine Authentifizierungsmethode konfiguriert sein.
$$

$$section
### Username $(id="username")

Benutzername für die Basic Authentication bei NATS (`user:password`).

Zusammen mit **Password** erforderlich, wenn die Authentifizierung per „Username and Password“ gewählt ist.
$$

$$section
### Password $(id="password")

Passwort für die Basic Authentication bei NATS.

Zusammen mit **Username** erforderlich, wenn die Authentifizierung per „Username and Password“ gewählt ist.
$$

$$section
### Token $(id="token")

Token für die tokenbasierte Authentifizierung bei NATS.

Erforderlich, wenn die Authentifizierung per „Token“ gewählt ist.
$$

$$section
### NKey Seed $(id="nkeySeed")

NKey-Seed (beginnt mit `SU`) für die NKey-basierte Authentifizierung bei NATS.

NKeys ermöglichen eine kryptografische Authentifizierung, ohne Zugangsdaten über das Netz zu senden. Ein Schlüsselpaar erzeugen Sie mit dem Werkzeug [nkeys](https://github.com/nats-io/nkeys).
$$

$$section
### TLS Configuration $(id="tlsConfig")

TLS/SSL-Konfiguration für verschlüsselte Verbindungen zu NATS.

Erforderlich, wenn der Server mit TLS konfiguriert ist (URLs mit `tls://`). Geben Sie mindestens das CA-Zertifikat an. Client-Zertifikate sind nur für gegenseitiges TLS (mTLS) nötig.
$$

$$section
### CA Certificate $(id="caCertificate")

Das CA-Zertifikat (PEM-Format), mit dem das TLS-Zertifikat des NATS-Servers geprüft wird.
$$

$$section
### SSL Certificate $(id="sslCertificate")

Das Client-Zertifikat (PEM-Format) für die Authentifizierung per gegenseitigem TLS (mTLS).
$$

$$section
### SSL Key $(id="sslKey")

Der private Schlüssel (PEM-Format) zum SSL-Zertifikat des Clients.
$$

$$section
### Additional NATS Config $(id="additionalConfig")

Zusätzliche Optionen für den NATS-Client, die direkt an den Aufruf `nats.connect()` übergeben werden.

Optionen für Verbindung, Authentifizierung und TLS gehören in ihre eigenen Felder und lassen sich hier nicht überschreiben.

Die vollständige Liste der Optionen finden Sie in der <a href="https://nats-io.github.io/nats.py/" target="_blank">Dokumentation von nats.py</a>.
$$

$$section
### Schema KV Bucket $(id="schemaKvBucket")

Name des JetStream-KV-Buckets, in dem die Schemas der Streams gespeichert sind.

Jeder Schlüssel im Bucket muss genau dem Namen eines Streams entsprechen. Die Werte sollten den reinen Schematext in einem der unterstützten Formate enthalten:
- **Avro**: JSON mit `{"type": "record", ...}` auf oberster Ebene
- **JSON Schema**: JSON mit `$schema` oder `properties` auf oberster Ebene
- **Protobuf**: Text, der mit `syntax = "proto3";` oder `syntax = "proto2";` beginnt

Leer lassen, um die Erfassung der Schemas zu überspringen.
$$

$$section
### Topic Filter Pattern $(id="topicFilterPattern")

Muster als reguläre Ausdrücke, mit denen Streams in die Erfassung einbezogen oder davon ausgeschlossen werden.

- **Includes**: Nur Streams, die zu diesen Mustern passen, werden erfasst
- **Excludes**: Streams, die zu diesen Mustern passen, werden übersprungen

Leer lassen, um alle Streams zu erfassen.
$$
