# OpenLineage

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des OpenLineage-Konnektors. Die vollständige Dokumentation finden Sie <a href="https://docs.open-metadata.org/connectors/pipeline/openlineage" target="_blank">hier</a>.

## Requirements

Wir erfassen OpenLineage-Metadaten, indem wir OpenLineage-Ereignisse aus einem Kafka-Topic oder einem AWS Kinesis Data Stream lesen. Wählen Sie den Broker-Typ und füllen Sie die zugehörigen Felder unten aus.

## Verbindungsdaten

$$section
### Kafka brokers list $(id="brokersUrl")

Um OpenLineage-Ereignisse zu erreichen, verbindet sich OpenMetadata mit Kafka-Brokern.

Geben Sie die Broker als kommagetrennte Liste im Format `broker:port` an, z. B. `kafkabroker1:9092,kafkabroker2:9092`.


$$

$$section
### Kafka Topic name $(id="topicName")

OpenMetadata liest die OpenLineage-Ereignisse aus einem bestimmten Kafka-Topic. 

Geben Sie den Namen des Topics als String an, z. B. `openlineage-events`.
$$

$$section
### Kafka consumer group name $(id="consumerGroupName")

Name der Kafka Consumer Group, die der Kafka-Consumer von OpenLineage verwendet.

Geben Sie den Namen der Consumer Group als String an, z. B. `openmetadata-openlineage-consumer`.
$$

$$section
### Initial consumer offsets $(id="consumerOffsets")
Der Offset, ab dem Ereignisse gelesen werden, wenn noch kein festgeschriebener Offset existiert.

Für **Kafka** geben Sie `earliest` oder `latest` an.

Für **Kinesis** geben Sie `TRIM_HORIZON` (ab dem ältesten verfügbaren Datensatz) oder `LATEST` (nur neue Datensätze) an.
$$
$$section
### Single poll timeout $(id="poolTimeout")
Diese Einstellung gibt an, wie lange der Konnektor bei einem einzelnen Poll-Aufruf (Kafka) oder zwischen Leseaufrufen (Kinesis) auf neue Nachrichten wartet.

Geben Sie die Anzahl der Sekunden als Dezimalzahl an, z. B. `1.0`.
$$

$$section
### Session timeout  $(id="sessionTimeout")
Diese Einstellung gibt an, wie lange der Konnektor auf neue Nachrichten wartet, bevor er annimmt, dass keine weiteren zu verarbeiten sind, und die Erfassung erfolgreich beendet.

Geben Sie die Anzahl der Sekunden als ganze Zahl an, z. B. `30`.
$$
$$section
### Kafka securityProtocol $(id="securityProtocol")
Konfiguration des Sicherheitsprotokolls für Kafka.

Mögliche Werte sind `PLAINTEXT`, `SASL_PLAINTEXT`, `SSL` und `SASL_SSL`.
$$

$$section
### Kafka SASL mechanism $(id="saslMechanism")
Steht das Sicherheitsprotokoll von Kafka auf `SASL_PLAINTEXT` oder `SASL_SSL`, wird der SASL-Mechanismus benötigt.
$$

$$section
### Kafka SASL username $(id="saslUsername")
Steht das Sicherheitsprotokoll von Kafka auf `SASL_PLAINTEXT` oder `SASL_SSL`, wird der SASL-Benutzername benötigt.

Geben Sie einen Benutzernamen oder API Key als String an.
$$

$$section
### Kafka SASL password $(id="saslPassword")
Steht das Sicherheitsprotokoll von Kafka auf `SASL_PLAINTEXT` oder `SASL_SSL`, wird das SASL-Passwort benötigt.

Geben Sie ein Passwort oder API Secret als String an.
$$

$$section
### Kafka SSL certificate location $(id="SSLCertificateLocation")
Steht das Sicherheitsprotokoll von Kafka auf `SSL` oder `SASL_SSL`, wird der Pfad zum SSL-Zertifikat benötigt.
Das Zertifikat muss im PEM-Format vorliegen.  

Geben Sie den Pfad zur PEM-Datei an, z. B. `/path/to/kafka/certificate.pem`.
$$

$$section
### Kafka SSL key location $(id="SSLKeyLocation")
Steht das Sicherheitsprotokoll von Kafka auf `SSL` oder `SASL_SSL`, wird der Pfad zum SSL-Schlüssel benötigt.
Der Schlüssel muss im PEM-Format vorliegen.  

Geben Sie den Pfad zur PEM-Datei an, z. B. `/path/to/kafka/key.pem`.
$$

$$section
### Kafka SSL CA location $(id="SSLCALocation")
Steht das Sicherheitsprotokoll von Kafka auf `SSL` oder `SASL_SSL`, wird der Pfad zur SSL-CA benötigt.
Die CA muss im PEM-Format vorliegen.  

Geben Sie den Pfad zur PEM-Datei an, z. B. `/path/to/kafka/CA.pem`.
$$

## Kinesis-Verbindungsdaten

Diese Felder gelten, wenn der Broker-Typ auf **Kinesis** steht. OpenMetadata liest die OpenLineage-Ereignisse dann aus einem AWS Kinesis Data Stream.

$$section
### Stream Name $(id="streamName")
Der Stream, in den die OpenLineage-Ereignisse veröffentlicht werden.

**Kinesis**: der Name des AWS Kinesis Data Stream als String, z. B. `openlineage-events`.

**NATS**: der JetStream-Stream, der die Ereignisse enthält. Den Stream legt an und konfiguriert, wer den NATS-Server betreibt; dieser Konnektor liest nur daraus. Seine Aufbewahrung (`max-age`, `max-bytes`) bestimmt, wie lange nicht abgerufene Ereignisse erhalten bleiben.
$$

$$section
### AWS Access Key ID $(id="awsAccessKeyId")
Wenn Sie mit AWS arbeiten, geben Sie Ihre AWS-Sicherheitsanmeldedaten an. Damit weisen Sie nach, wer Sie sind und ob Sie auf die angeforderten Ressourcen zugreifen dürfen. AWS authentifiziert und autorisiert Ihre Anfragen anhand dieser Anmeldedaten ([Dokumentation](https://docs.aws.amazon.com/IAM/latest/UserGuide/security-creds.html)).

Zugriffsschlüssel bestehen aus zwei Teilen:
- einer Zugriffsschlüssel-ID (zum Beispiel `AKIAIOSFODNN7EXAMPLE`)
- einem geheimen Zugriffsschlüssel (zum Beispiel `wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY`)

Um Ihre Anfragen zu authentifizieren, müssen Sie beide zusammen verwenden. Geben Sie hier die Zugriffsschlüssel-ID ein.
$$

$$section
### AWS Secret Access Key $(id="awsSecretAccessKey")
Der geheime Zugriffsschlüssel, der zur obigen Zugriffsschlüssel-ID gehört. Behandeln Sie ihn als Geheimnis und geben Sie ihn nicht weiter.
$$

$$section
### AWS Region $(id="awsRegion")
Jede AWS-Region ist ein eigenes geografisches Gebiet, in dem AWS Rechenzentren bündelt ([Dokumentation](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.RegionsAndAvailabilityZones.html)).

Das ist die Region, in der Ihr Kinesis Data Stream liegt, z. B. `us-east-2`.

Für Kinesis ist dieses Feld **erforderlich**, auch wenn die übrigen Anmeldedaten aus der Umgebung kommen.
$$

$$section
### AWS Session Token $(id="awsSessionToken")
Wenn Sie temporäre Anmeldedaten (STS) verwenden, geben Sie das Session Token an, das zur Zugriffsschlüssel-ID und zum geheimen Zugriffsschlüssel gehört. Bei dauerhaften Anmeldedaten lassen Sie das Feld leer. Siehe die AWS-Dokumentation zu [temporären Sicherheitsanmeldedaten](https://docs.aws.amazon.com/IAM/latest/UserGuide/id_credentials_temp_use-resources.html).
$$

$$section
### Endpoint URL $(id="endPointURL")
Die URL des AWS-Endpunkts, mit dem sich der Konnektor verbindet. Lassen Sie sie leer, um den Standardendpunkt von Kinesis für die gewählte Region zu verwenden. Setzen Sie sie nur für einen eigenen oder einen VPC-Endpunkt.
$$

$$section
### Profile Name $(id="profileName")
Der Name eines Profils aus Ihrer lokalen AWS-Konfiguration, das für die boto-Sitzung verwendet wird. Lassen Sie das Feld leer, um die Standardkette der Anmeldedaten zu verwenden.
$$

$$section
### Assume Role ARN $(id="assumeRoleArn")
Der Amazon Resource Name (ARN) der Rolle, die übernommen werden soll. Geben Sie ihn an, um den Stream über eine übernommene IAM-Rolle zu lesen, z. B. `arn:aws:iam::123456789012:role/openlineage-reader`.
$$

$$section
### Assume Role Session Name $(id="assumeRoleSessionName")
Eine Kennung für die Sitzung der übernommenen Rolle. Mit diesem Sitzungsnamen unterscheiden Sie Sitzungen eindeutig, wenn dieselbe Rolle von verschiedenen Prinzipalen oder aus verschiedenen Gründen übernommen wird. Wird nur verwendet, wenn **Assume Role ARN** gesetzt ist.
$$

$$section
### Assume Role Source Identity $(id="assumeRoleSourceIdentity")
Die Quellidentität, die beim Übernehmen der Rolle gesetzt wird. Damit lässt sich der Zugriff der Sitzung mit der übernommenen Rolle überwachen und steuern. Wird nur verwendet, wenn **Assume Role ARN** gesetzt ist.
$$
$$section
### NATS Servers $(id="natsServers")
URLs der NATS-Server als kommagetrennte Werte, zum Beispiel `nats://host1:4222,nats://host2:4222`.
$$

$$section
### Subject Filter $(id="subject")
Das Subject, das aus dem Stream gelesen wird, zum Beispiel `openlineage.events`. Lassen Sie das Feld leer, um alle Subjects zu lesen, die der Stream aufnimmt.
$$

$$section
### Durable Consumer Name $(id="durableConsumerName")
Name des dauerhaften JetStream-Consumers. Wird derselbe Name wiederverwendet, setzt die Erfassung dort fort, wo der vorige Lauf aufgehört hat. So wird jedes Ereignis einmal verarbeitet.
$$

$$section
### Fetch Batch Size $(id="batchSize")
Wie viele Ereignisse pro Anfrage vom Server abgerufen werden.
$$

$$section
### Acknowledgement Wait $(id="ackWait")
Wie lange JetStream in Sekunden auf eine Bestätigung wartet, bevor es ein Ereignis erneut zustellt. Erhöhen Sie den Wert, wenn die Erfassung eines Stapels von Ereignissen regelmäßig länger dauert.
$$

$$section
### Additional NATS Config $(id="additionalConfig")
Zusätzliche Optionen für den NATS-Client, wie sie für [nats-py](https://nats-io.github.io/nats.py/) dokumentiert sind. Optionen, die diese Verbindung schon selbst setzt (Server, Anmeldedaten und TLS), lassen sich hier nicht überschreiben.
$$

$$section
### Max Delivery Attempts $(id="maxDeliver")
Wie oft JetStream ein Ereignis, das die Erfassung nie bestätigt, erneut zustellt, bevor es aufgibt.

Ein Ereignis gilt als bestätigt, sobald dieser Konnektor es an die Erfassungspipeline übergeben hat. Bricht ein Lauf mitten in einem Stapel ab, erhält der nächste Lauf die übrigen Ereignisse erneut. Eine erneute Verarbeitung ist unbedenklich: Pipelines und Lineage werden über den vollqualifizierten Namen geschrieben, das Ergebnis ist also dasselbe.

Fehler innerhalb der Erfassungspipeline werden im Ausführungsstatus gemeldet und nicht an den Broker zurückgegeben. Ein Ereignis, das die Pipeline abgelehnt hat, wird deshalb nicht erneut zugestellt. Dieses Limit gilt für Ereignisse, die ein abgebrochener Lauf nicht bestätigt hat, und verhindert, dass sie endlos wiederkommen.
$$
