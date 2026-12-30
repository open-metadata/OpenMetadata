# KafkaConnect
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des KafkaConnect-Konnektors.

## Requirements

OpenMetadata ist mit kafkaconnect bis Version <a href="https://docs.kafkaconnect.io/getting-started" target="_blank">3.6.1</a> integriert und funktioniert auch mit künftigen kafkaconnect-Versionen weiter.

Das Ingestion-Framework verbindet sich über den <a href="https://libraries.io/pypi/kafka-connect-py" target="_blank">Python-Client kafkaconnect</a> mit der kafkaconnect-Instanz und führt darüber die API-Aufrufe aus.

Weitere Informationen zum kafkaconnect-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/kafkaconnect" target="_blank">Dokumentation</a>.

## Verbindungsdaten
$$section
### Host and Port $(id="hostPort")
URI für die Verwaltung des Pipeline-Dienstes. Geben Sie sie als URI-String im Format `scheme://hostname:port` an, z. B. `http://localhost:8083` oder `http://host.docker.internal:8083`.
$$

$$section
### KafkaConnect Config $(id="KafkaConnectConfig")
OpenMetadata unterstützt Basic Authentication (Benutzername/Passwort)
`Optional`.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu KafkaConnect. Dieser Benutzer muss Anfragen an die KafkaConnect-API senden dürfen.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu KafkaConnect.
$$

$$section
### Verify SSL $(id="verifySSL")
Ob bei der Authentifizierung das SSL-Zertifikat geprüft werden soll.
$$

$$section
### Kafka Service Name $(id="messagingServiceName")
Der Dienstname der erfassten [Kafka](/connectors/messaging/kafka#4.-name-and-describe-your-service)-Instanz, die zu dieser KafkaConnect-Instanz gehört.
$$
