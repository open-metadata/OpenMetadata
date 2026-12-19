# Redpanda

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Redpanda-Konnektors.

## Requirements
Für die Verbindung zu Redpanda ist keine vorherige Konfiguration nötig.

$$note
Das Schema der Redpanda-Topics wird separat erfasst, indem Sie die **Schema Registry URL** konfigurieren. Für die grundlegenden Metadaten ist jedoch nur die Angabe **Bootstrap Servers** Pflicht.
$$
Weitere Informationen zum Redpanda-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/messaging/redpanda" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Bootstrap Servers $(id="bootstrapServers")

Liste der Broker als kommagetrennte Werte im Format `host` oder `host:port`, z. B. `host1:9092,host2:9092`
$$

$$section
### Schema Registry URL $(id="schemaRegistryURL")

URL der Schema Registry, über die die Schemas der Topics erfasst werden.

**HINWEIS**: Derzeit wird die letzte Version verwendet, die für den Schemanamen `{topic-name}-value` gefunden wird. Ein <a href="https://github.com/open-metadata/OpenMetadata/issues/10399" target="_blank">Issue</a>, das dieses Verhalten verbessern soll, ist eröffnet.
$$

$$section
### Security Protocol $(id="securityProtocol")

Sicherheitsprotokoll für den Bootstrap-Server.

Unterstützt: 
`PLAINTEXT`: nicht authentifizierter, unverschlüsselter Kanal
`SASL_PLAINTEXT`: per SASL authentifizierter, unverschlüsselter Kanal
`SASL_SSL`: per SASL authentifizierter Kanal mit SSL
`SSL`: Kanal mit SSL
$$

$$section
### SASL Username $(id="saslUsername")

SASL-Benutzername für die Mechanismen PLAIN und SASL-SCRAM.
$$

$$section
### SASL Password $(id="saslPassword")

SASL-Passwort für die Mechanismen PLAIN und SASL-SCRAM.
$$

$$section
### SASL Mechanism $(id="saslMechanism")

SASL-Mechanismus für die Authentifizierung.

Unterstützt: `GSSAPI`, `PLAIN`, `SCRAM-SHA-256`, `SCRAM-SHA-512`, `OAUTHBEARER`.

**HINWEIS**: Es darf nur ein Mechanismus konfiguriert sein.
$$

$$section
### Schema Registry Basic Auth User Info $(id="basicAuthUserInfo")

HTTP-Zugangsdaten für den Schema-Registry-Client im Format `username:password`.

Standardmäßig werden die Benutzerdaten aus der URL übernommen, sofern sie dort stehen.
$$

$$section
### Consumer Config $(id="consumerConfig")

Die zulässigen zusätzlichen Werte für die Consumer-Konfiguration finden Sie unter folgendem <a href="https://github.com/edenhill/librdkafka/blob/master/CONFIGURATION.md" target="_blank">Link</a>.
$$

$$section
### Schema Registry Config $(id="schemaRegistryConfig")

Die zulässigen zusätzlichen Werte für die Konfiguration der Schema Registry finden Sie unter folgendem <a href="https://docs.confluent.io/5.5.1/clients/confluent-kafka-python/index.html#confluent_kafka.schema_registry.SchemaRegistryClient" target="_blank">Link</a>.
$$
