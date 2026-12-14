# AWS Kinesis Firehose

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für AWS Kinesis Firehose.

## Requirements

Um Metadaten aus AWS Kinesis Firehose zu extrahieren, müssen Sie AWS-Anmeldedaten mit passenden Berechtigungen konfigurieren:
- **AWS-Anmeldedaten**: gültige AWS-Anmeldedaten (Access Key ID und Secret Access Key) oder eine IAM-Rolle mit Berechtigungen für den Zugriff auf Kinesis Firehose
- **Erforderliche Berechtigungen**:
  - `firehose:DescribeDeliveryStream` – zum Abrufen der Details eines Delivery Stream
  - `firehose:ListDeliveryStreams` – zum Auflisten aller Delivery Streams

## Verbindungsdaten

$$section
### AWS Access Key ID $(id="awsAccessKeyId")
Die AWS Access Key ID ist eine eindeutige Kennung für Ihr AWS-Konto. Zusammen mit dem Secret Access Key authentifiziert sie API-Anfragen an AWS-Dienste. Wenn Sie sich über IAM-Rollen oder AWS-Profile authentifizieren, ist dieses Feld optional.
$$

$$section
### AWS Secret Access Key $(id="awsSecretAccessKey")
Der AWS Secret Access Key ist ein geheimer Schlüssel, mit dem API-Anfragen an AWS-Dienste zusammen mit der Access Key ID kryptografisch signiert werden. Bewahren Sie diesen Wert sicher auf und geben Sie ihn nie weiter. Wenn Sie sich über IAM-Rollen oder AWS-Profile authentifizieren, ist dieses Feld optional.
$$

$$section
### AWS Region $(id="awsRegion")
Die AWS-Region, in der Ihre Delivery Streams von Kinesis Firehose bereitgestellt sind. Dieses Feld ist erforderlich. Beispiele:
- `us-east-1` (USA Ost – Nord-Virginia)
- `us-west-2` (USA West – Oregon)
- `eu-west-1` (Europa – Irland)
- `ap-southeast-1` (Asien-Pazifik – Singapur)

Die vollständige Liste der AWS-Regionen finden Sie in der [AWS-Dokumentation](https://docs.aws.amazon.com/general/latest/gr/rande.html).
$$

$$section
### AWS Session Token $(id="awsSessionToken")
Das AWS Session Token ist eine temporäre Anmeldeinformation, die Sie brauchen, wenn Sie temporäre Sicherheitsanmeldedaten verwenden (etwa aus AWS STS). Typische Einsatzfälle sind:
- Zugriff föderierter Benutzer
- Kontoübergreifender Zugriff
- Temporäre Anmeldedaten aus AssumeRole-Operationen von AWS STS

Dieses Feld ist optional und wird nur bei temporären Anmeldedaten gebraucht.
$$

$$section
### Endpoint URL $(id="endPointURL")
Eigene Endpunkt-URL für AWS-Dienste. Das ist nützlich, wenn Sie:
- sich über einen VPC-Endpunkt mit AWS-Diensten verbinden
- AWS-kompatible Dienste nutzen (etwa MinIO als S3-kompatiblen Speicher)
- sich mit AWS GovCloud oder anderen speziellen AWS-Regionen verbinden

Lassen Sie dieses Feld leer, um die Standardendpunkte von AWS zu verwenden. Beispielformat: `https://firehose.us-east-1.amazonaws.com`
$$

$$section
### Profile Name $(id="profileName")
Der Name eines AWS-Profils aus Ihrer AWS-Anmeldedatendatei (`~/.aws/credentials`). Ist er angegeben, verwendet der Konnektor die Anmeldedaten dieses Profils. Das ist nützlich, wenn Sie lokal mehrere AWS-Konten oder verschiedene Berechtigungssätze konfiguriert haben.

Beispiele für Profilnamen:
- `default`
- `production`
- `development`
$$

$$section
### Assume Role ARN $(id="assumeRoleArn")
Der Amazon Resource Name (ARN) einer IAM-Rolle, die für den Zugriff auf Ressourcen von Kinesis Firehose übernommen wird. Das ist nützlich für kontoübergreifenden Zugriff, wenn die Delivery Streams von Kinesis Firehose in einem anderen AWS-Konto liegen.

Format: `arn:aws:iam::ACCOUNT_ID:role/ROLE_NAME`

Beispiel: `arn:aws:iam::123456789012:role/KinesisFirehoseReadOnlyRole`

Wenn Sie Assume Role verwenden, stellen Sie sicher, dass:
1. die Rolle eine Vertrauensstellung zu dem Konto hat, das die Anfrage stellt
2. die Rolle die nötigen Berechtigungen für den Zugriff auf Kinesis Firehose hat
$$

$$section
### Assume Role Session Name $(id="assumeRoleSessionName")
Eine eindeutige Kennung für die Sitzung der übernommenen Rolle. Damit lassen sich Sitzungen unterscheiden, wenn dieselbe Rolle von verschiedenen Benutzern oder Diensten übernommen wird. AWS schreibt diesen Wert in die CloudTrail-Protokolle, das erleichtert die Prüfung.

Standardwert: `OpenMetadataSession`

Sie können ihn anpassen und zum Beispiel diese Angaben aufnehmen:
- Benutzername oder Dienstname
- Umgebung (dev, staging, prod)
- Zeitstempel oder eindeutige Kennung
$$

$$section
### Assume Role Source Identity $(id="assumeRoleSourceIdentity")
Die Quellidentität, die der Sitzung der übernommenen Rolle zugeordnet wird. Dieses optionale Feld gibt zusätzlich an, wer oder was die Rolle übernimmt. Die Quellidentität erscheint in den AWS-CloudTrail-Protokollen und kann für Prüfung und Compliance nützlich sein.

Beispiel: `openmetadata-ingestion-service`
$$

$$section
### Messaging Service Name $(id="messagingServiceName")
Der Name des erfassten Kafka-Messaging-Dienstes, der als vorgelagerte Quelle zu diesem Firehose-Pipeline-Dienst gehört.

Beispiel: `local_kafka`
$$

$$section
### Pipeline Filter Pattern $(id="pipelineFilterPattern")
Ein regulärer Ausdruck, der festlegt, welche Delivery Streams von Kinesis Firehose bei der Metadatenextraktion ein- oder ausgeschlossen werden. Damit steuern Sie, welche Pipelines in OpenMetadata erfasst werden.

**Beispiele für Einschlussfilter:**
- `.*prod.*` – nur Delivery Streams einschließen, deren Name „prod“ enthält
- `^analytics-.*` – nur Delivery Streams einschließen, deren Name mit „analytics-“ beginnt
- `.*-data-stream$` – nur Delivery Streams einschließen, deren Name auf „-data-stream“ endet

**Beispiele für Ausschlussfilter:**
- `.*test.*` – Delivery Streams ausschließen, deren Name „test“ enthält
- `^temp-.*` – Delivery Streams ausschließen, deren Name mit „temp-“ beginnt

Lassen Sie das Feld leer, um alle Delivery Streams einzuschließen.
$$