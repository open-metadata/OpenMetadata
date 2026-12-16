# Athena

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Athena-Konnektors.

## Requirements

Der Athena-Konnektor erfasst die Metadaten über JDBC-Verbindungen.

$$note
Laut der offiziellen <a href="https://docs.aws.amazon.com/athena/latest/ug/policy-actions.html" target="_blank">Dokumentation</a> von AWS: 

*Wenn Sie den JDBC- oder ODBC-Treiber verwenden, stellen Sie sicher, dass die 
IAM-Berechtigungsrichtlinie alle Aktionen enthält, die unter <a href="https://docs.aws.amazon.com/athena/latest/ug/managed-policies.html#awsquicksightathenaaccess-managed-policy" target="_blank">AWS managed policy: AWSQuicksightAthenaAccess</a> aufgeführt sind.*
$$

Diese Richtlinie fasst die folgenden Berechtigungen zusammen:

- `athena` – Erlaubt dem Principal, Abfragen auf Athena-Ressourcen auszuführen.
- `glue` – Erlaubt Principals den Zugriff auf Datenbanken, Tabellen und Partitionen in AWS Glue. Das ist nötig, damit der Principal den AWS Glue Data Catalog mit Athena verwenden kann.
- `lakeformation` – Erlaubt Principals, temporäre Anmeldedaten anzufordern, um auf Daten an einem Data-Lake-Speicherort zuzugreifen, der bei Lake Formation registriert ist.

Definiert ist sie so:

```json
{
    "Version": "2012-10-17",
    "Statement": [
        {
            "Effect": "Allow",
            "Action": [
                "athena:GetTableMetadata",
                "athena:ListDatabases",
                "athena:ListTableMetadata",
                "athena:GetQueryExecution",
                "athena:StartQueryExecution",
                "athena:GetQueryResults",
                "glue:GetDatabases",
                "glue:GetTables",
                "glue:GetTable",
                "lakeformation:GetDataAccess"
            ],
            "Resource": [
                "*"
            ]
        }
    ]
}
```


$$note
Wenn Sie neben Glue weitere externe Dienste verwenden und Berechtigungsfehler auftreten, ergänzen Sie die Berechtigungen in der Liste oben.
$$


Weitere Informationen zum Athena-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/athena" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Treiber für die Verbindung zu Athena.

$$

$$section
### AWS Access Key ID $(id="awsAccessKeyId")

Wenn Sie mit AWS arbeiten, geben Sie Ihre AWS-Sicherheitsanmeldedaten an. Damit weisen Sie nach, wer Sie sind und ob Sie auf die angeforderten Ressourcen zugreifen dürfen. AWS authentifiziert und autorisiert Ihre Anfragen anhand dieser Anmeldedaten (<a href="https://docs.aws.amazon.com/IAM/latest/UserGuide/security-creds.html" target="_blank">Dokumentation</a>).

Zugriffsschlüssel bestehen aus zwei Teilen:
1. einer Zugriffsschlüssel-ID (zum Beispiel `AKIAIOSFODNN7EXAMPLE`),
2. und einem geheimen Zugriffsschlüssel (zum Beispiel `wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY`).

Um Ihre Anfragen zu authentifizieren, müssen Sie die Zugriffsschlüssel-ID und den geheimen Zugriffsschlüssel immer zusammen verwenden.

Weitere Informationen zur Verwaltung Ihrer Zugriffsschlüssel finden Sie <a href="https://docs.aws.amazon.com/IAM/latest/UserGuide/id_credentials_access-keys.html" target="_blank">hier</a>.
$$

$$section
### AWS Secret Access Key $(id="awsSecretAccessKey")

Geheimer Zugriffsschlüssel (zum Beispiel `wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY`).
$$

$$section
### AWS Region $(id="awsRegion")

Jede AWS-Region ist ein eigenes geografisches Gebiet, in dem AWS Rechenzentren bündelt (<a href="https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.RegionsAndAvailabilityZones.html" target="_blank">Dokumentation</a>).

Da AWS Instanzen in mehreren Regionen haben kann, müssen wir wissen, zu welcher Region der Dienst gehört, den Sie erreichen möchten.

Die AWS-Region ist der einzige Pflichtparameter beim Konfigurieren einer Verbindung. Bei programmatischen Verbindungen zu den Diensten gibt es verschiedene Wege, die übrigen AWS-Einstellungen zu ermitteln und zu verwenden. Weitere Informationen zum Konfigurieren Ihrer Anmeldedaten finden Sie <a href="https://boto3.amazonaws.com/v1/documentation/api/latest/guide/credentials.html#configuring-credentials" target="_blank">hier</a>.
$$

$$section
### AWS Session Token $(id="awsSessionToken")

Wenn Sie temporäre Anmeldedaten für den Zugriff auf Ihre Dienste verwenden, geben Sie die AWS Access Key ID und den AWS Secret Access Key an. Dazu gehört dann auch ein AWS Session Token.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/IAM/latest/UserGuide/id_credentials_temp_use-resources.html" target="_blank">Using temporary credentials with AWS resources</a>.
$$

$$section
### Endpoint URL $(id="endPointURL")

Für eine programmatische Verbindung zu einem AWS-Dienst verwenden Sie einen Endpunkt. Ein *Endpunkt* ist die URL des Einstiegspunkts eines AWS-Webdienstes. Die AWS SDKs und die AWS Command Line Interface (AWS CLI) verwenden automatisch den Standardendpunkt jedes Dienstes in einer AWS-Region. Sie können aber einen anderen Endpunkt für Ihre API-Anfragen angeben.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/general/latest/gr/rande.html" target="_blank">AWS service endpoints</a>.
$$

$$section
### Profile Name $(id="profileName")

Ein benanntes Profil ist eine Sammlung von Einstellungen und Anmeldedaten, die Sie auf einen AWS-CLI-Befehl anwenden können. Wenn Sie beim Ausführen eines Befehls ein Profil angeben, werden dessen Einstellungen und Anmeldedaten verwendet. In den Konfigurations- und Anmeldedatendateien können mehrere benannte Profile gespeichert sein.

Füllen Sie dieses Feld aus, wenn Sie ein anderes Profil als `default` verwenden möchten.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/cli/latest/userguide/cli-configure-profiles.html" target="_blank">Named profiles for the AWS CLI</a>.
$$

$$section
### Assume Role ARN $(id="assumeRoleArn")

`AssumeRole` verwenden Sie in der Regel innerhalb Ihres Kontos oder für kontoübergreifenden Zugriff. In diesem Feld geben Sie den `ARN` (Amazon Resource Name) der Richtlinie des anderen Kontos an.

Ein Benutzer, der auf eine Rolle in einem anderen Konto zugreifen möchte, braucht außerdem Berechtigungen, die der Administrator dieses Kontos delegiert hat. Der Administrator muss eine Richtlinie zuweisen, die dem Benutzer erlaubt, `AssumeRole` für den `ARN` der Rolle im anderen Konto aufzurufen.

Dieses Feld ist erforderlich, wenn Sie `AssumeRole` verwenden möchten.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html" target="_blank">AssumeRole</a>.
$$

$$section
### Assume Role Session Name $(id="assumeRoleSessionName")

Eine Kennung für die Sitzung der übernommenen Rolle. Mit diesem Sitzungsnamen unterscheiden Sie Sitzungen eindeutig, wenn dieselbe Rolle von verschiedenen Prinzipalen oder aus verschiedenen Gründen übernommen wird.

Standardmäßig verwenden wir den Namen `OpenMetadataSession`.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html#:~:text=An%20identifier%20for%20the%20assumed%20role%20session." target="_blank">Role Session Name</a>.
$$

$$section
### Assume Role Source Identity $(id="assumeRoleSourceIdentity")

Die Quellidentität, die der Prinzipal angibt, der die Operation `AssumeRole` aufruft. Anhand der Quellidentität in den AWS-CloudTrail-Protokollen können Sie feststellen, wer mit einer Rolle Aktionen ausgeführt hat.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html#:~:text=Required%3A%20No-,SourceIdentity,-The%20source%20identity" target="_blank">Source Identity</a>.
$$

$$section
### S3Staging Dir $(id="s3StagingDir")

Amazon Athena speichert Abfrageergebnisse und Metadaten zu jeder ausgeführten Abfrage automatisch an einem Speicherort für Abfrageergebnisse,
den Sie in Amazon S3 festlegen können.

Wie Sie einen Speicherort für Abfrageergebnisse in Amazon S3 erstmals einrichten, lesen Sie unter <a href="https://docs.aws.amazon.com/athena/latest/ug/querying.html#query-results-specify-location-console" target="_blank">Specifying a query result location using the Athena console</a>.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/athena/latest/ug/querying.html" target="_blank">Working with query results, recent queries, and output files</a>.
$$

$$section
### Workgroup $(id="workgroup")

Arbeitsgruppen (Workgroups) trennen Benutzer, Teams, Anwendungen oder Workloads voneinander.

Wählen Sie hier die Arbeitsgruppe, die der Erfassungsworkflow verwenden soll. Die Workflows für Verwendung und Lineage lesen nur den Abfrageverlauf dieser Arbeitsgruppe.

Lassen Sie das Feld leer, um die Abfragen der Erfassung in der Standardarbeitsgruppe (`primary`) auszuführen und den Abfrageverlauf aller aktivierten Arbeitsgruppen zu lesen. Um alle Arbeitsgruppen zu lesen, braucht es die Berechtigung `athena:ListWorkGroups`. Ohne sie wird nur der Verlauf der Standardarbeitsgruppe gelesen.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/athena/latest/ug/user-created-workgroups.html" target="_blank">How workgroups work</a>.
$$

$$section
### Catalog ID $(id="catalogId")

Die Katalog-ID für Athena. Sie ist nötig, wenn Metadaten aus folgenden Quellen erfasst werden:
- **S3 Tables**: Verwenden Sie das Format `s3tablescatalog/<bucket-name>` (z. B. `s3tablescatalog/my-table-bucket`)
- **Kontoübergreifende Kataloge**: Verwenden Sie die AWS-Konto-ID des Kontos, dem der Glue Data Catalog gehört

Ohne Angabe wird das AWS-Konto des Aufrufers verwendet.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/AmazonS3/latest/userguide/s3-tables.html" target="_blank">S3 Tables</a> und <a href="https://docs.aws.amazon.com/glue/latest/dg/cross-account-access.html" target="_blank">Cross-account access in AWS Glue</a>.
$$

$$section
### Database Name $(id="databaseName")

In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:

```
Database Service > Database > Schema > Table
```

Bei Athena gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Bucket Name $(id="bucketName")

Ein Bucket-Name in einem Data Lake ist eine eindeutige Kennung, mit der Datenobjekte organisiert und gespeichert werden.

Er ähnelt einem Ordnernamen, wird aber für Objektspeicher statt für Dateispeicher verwendet.
$$

$$section
### Prefix $(id="prefix")

Das Präfix einer Datenquelle ist der erste Teil des Datenpfads, der die Quelle oder den Ursprung der Daten kennzeichnet.

Es dient dazu, Daten im Container zu organisieren und zu kategorisieren, und hilft Benutzern, die benötigten Daten schnell zu finden.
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
### Default Database Filter Pattern $(id="databaseFilterPattern")
Regulärer Ausdruck, um nur Datenbanken einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$

$$section
### Default Schema Filter Pattern $(id="schemaFilterPattern")
Regulärer Ausdruck, um nur Schemata einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$

$$section
### Default Table Filter Pattern $(id="tableFilterPattern")
Regulärer Ausdruck, um nur Tabellen einzuschließen oder auszuschließen, die dem Muster entsprechen.
$$
