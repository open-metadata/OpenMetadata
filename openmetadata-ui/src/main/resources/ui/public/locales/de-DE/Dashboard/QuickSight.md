# QuickSight

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des QuickSight-Konnektors.

## Requirements
Berechtigungen für AWS QuickSight
Damit der Metadaten- und der Verwendungs-Workflow erfolgreich laufen, braucht der IAM-Benutzer ausreichend Zugriff, um die benötigten Daten abzurufen. Die folgende Tabelle zeigt die mindestens erforderlichen Berechtigungen.

| # | Berechtigung in AWS QuickSight |
| :---------- | :---------- |
| 1 | DescribeDashboard |
| 2 | ListAnalyses |
| 3 | ListDataSources |
| 4 | ListDashboards |
| 5 | DescribeAnalysis |
| 6 | DescribeDataSet |
| 7 | ListDataSets |
| 8 | DescribeDataSource |

So fügen Sie einem IAM-Benutzer Berechtigungen hinzu:

1. Öffnen Sie in der AWS Management Console die IAM-Konsole.

2. Wählen Sie den IAM-Benutzer oder die Gruppe, der Sie die Richtlinie zuweisen möchten, und klicken Sie auf den Tab „Permissions“.

3. Klicken Sie auf die Schaltfläche „Add permissions“ und wählen Sie „Attach existing policies directly“.

4. Suchen Sie die Richtlinie über ihren Namen oder durch Filtern der verfügbaren Richtlinien und wählen Sie die Richtlinie aus, die Sie zuweisen möchten.

5. Prüfen Sie die Richtlinie und klicken Sie auf „Add permissions“, um den Vorgang abzuschließen.

```json
{
    "Version": "2012-10-17",
    "Statement": [
        {
            "Effect": "Allow",
            "Action": [
                "quicksight:DescribeDashboard",
                "quicksight:ListAnalyses",
                "quicksight:ListDataSources",
                "quicksight:ListDashboards",
                "quicksight:DescribeAnalysis",
                "quicksight:DescribeDataSet",
                "quicksight:ListDataSets",
                "quicksight:DescribeDataSource"
            ],
            "Resource": "*"
        }
    ]
}
```


Weitere Informationen zum QuickSight-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/quicksight" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### AWS Config $(id="awsConfig")

Konfiguration der AWS-Anmeldedaten.
$$

$$section
### AWS Access Key ID $(id="awsAccessKeyId")

Wenn Sie mit AWS arbeiten, geben Sie Ihre AWS-Sicherheitsanmeldedaten an. Damit weisen Sie nach, wer Sie sind und ob Sie
auf die angeforderten Ressourcen zugreifen dürfen. AWS authentifiziert und autorisiert Ihre Anfragen anhand dieser
Anmeldedaten (<a href="https://docs.aws.amazon.com/IAM/latest/UserGuide/security-creds.html" target="_blank">Dokumentation</a>).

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

Die AWS-Region ist der einzige Pflichtparameter beim Konfigurieren einer Verbindung. Bei programmatischen Verbindungen
zu den Diensten gibt es verschiedene Wege, die übrigen AWS-Einstellungen zu ermitteln und zu verwenden.
Weitere Informationen zum Konfigurieren Ihrer Anmeldedaten finden Sie <a href="https://boto3.amazonaws.com/v1/documentation/api/latest/guide/credentials.html#configuring-credentials" target="_blank">hier</a>.
$$

$$section
### AWS Session Token $(id="awsSessionToken")

Wenn Sie temporäre Anmeldedaten für den Zugriff auf Ihre Dienste verwenden, geben Sie die AWS Access Key ID
und den AWS Secret Access Key an. Dazu gehört dann auch ein AWS Session Token.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/IAM/latest/UserGuide/id_credentials_temp_use-resources.html" target="_blank">Using temporary credentials with AWS resources</a>.
$$

$$section
### Endpoint URL $(id="endPointURL")

Für eine programmatische Verbindung zu einem AWS-Dienst verwenden Sie einen Endpunkt. Ein *Endpunkt* ist die URL des
Einstiegspunkts eines AWS-Webdienstes. Die AWS SDKs und die AWS Command Line Interface (AWS CLI) verwenden automatisch den
Standardendpunkt jedes Dienstes in einer AWS-Region. Sie können aber einen anderen Endpunkt für Ihre API-Anfragen angeben.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/general/latest/gr/rande.html" target="_blank">AWS service endpoints</a>.
$$

$$section
### Profile Name $(id="profileName")

Ein benanntes Profil ist eine Sammlung von Einstellungen und Anmeldedaten, die Sie auf einen AWS-CLI-Befehl anwenden können.
Wenn Sie beim Ausführen eines Befehls ein Profil angeben, werden dessen Einstellungen und Anmeldedaten verwendet.
In den Konfigurations- und Anmeldedatendateien können mehrere benannte Profile gespeichert sein.

Füllen Sie dieses Feld aus, wenn Sie ein anderes Profil als `default` verwenden möchten.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/cli/latest/userguide/cli-configure-profiles.html" target="_blank">Named profiles for the AWS CLI</a>.
$$

$$section
### Assume Role ARN $(id="assumeRoleArn")

`AssumeRole` verwenden Sie in der Regel innerhalb Ihres Kontos oder für kontoübergreifenden Zugriff. In diesem Feld geben Sie
den `ARN` (Amazon Resource Name) der Richtlinie des anderen Kontos an.

Ein Benutzer, der auf eine Rolle in einem anderen Konto zugreifen möchte, braucht außerdem Berechtigungen, die der Administrator dieses Kontos delegiert hat.

Der Administrator muss eine Richtlinie zuweisen, die dem Benutzer erlaubt, `AssumeRole` für den `ARN` der Rolle im anderen Konto aufzurufen.

Dieses Feld ist erforderlich, wenn Sie `AssumeRole` verwenden möchten.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html" target="_blank">AssumeRole</a>.
$$

$$section
### Assume Role Session Name $(id="assumeRoleSessionName")

Eine Kennung für die Sitzung der übernommenen Rolle. Mit diesem Sitzungsnamen unterscheiden Sie Sitzungen eindeutig,
wenn dieselbe Rolle von verschiedenen Prinzipalen oder aus verschiedenen Gründen übernommen wird.

Standardmäßig verwenden wir den Namen `OpenMetadataSession`.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html#:~:text=An%20identifier%20for%20the%20assumed%20role%20session." target="_blank">Role Session Name</a>.
$$

$$section
### Assume Role Source Identity $(id="assumeRoleSourceIdentity")

Die Quellidentität, die der Prinzipal angibt, der die Operation `AssumeRole` aufruft. Anhand der Quellidentität
in den AWS-CloudTrail-Protokollen können Sie feststellen, wer mit einer Rolle Aktionen ausgeführt hat.

Weitere Informationen finden Sie unter <a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_AssumeRole.html#:~:text=Required%3A%20No-,SourceIdentity,-The%20source%20identity" target="_blank">Source Identity</a>.
$$

$$section
### AWS Account ID $(id="awsAccountId")

Die QuickSight-Konto-ID wird benötigt, um QuickSight-Benutzer, Datenquellen und Berichte zu verwalten.

So ermitteln Sie die QuickSight-Konto-ID:

1. Melden Sie sich an der QuickSight-Konsole an und klicken Sie oben rechts auf Ihren Benutzernamen.

2. Wählen Sie im Dropdown-Menü „Manage QuickSight“ und klicken Sie auf den Tab „Account settings“.

3. Die QuickSight-Konto-ID steht rechts auf der Seite unter „Account ID“.

4. Sie können Ihre QuickSight-Konto-ID auch mit dem AWS-CLI-Befehl „aws quicksight describe-account“ abrufen.

$$

$$section
### Identity Type $(id="identityType")

Die Authentifizierungsmethode, mit der sich der Benutzer anmeldet.
Es gibt 3 Identitätstypen:

**IAM** (Identity and Access Management) bietet sicheren Zugriff auf AWS-Ressourcen, indem Benutzer, Gruppen und Berechtigungen angelegt und verwaltet werden.

Die Identität **QuickSight** dient zur Verwaltung von QuickSight-Benutzern, Datenquellen und Berichten innerhalb eines QuickSight-Kontos.

Die Identität **Anonymous** erlaubt nicht authentifizierten Zugriff auf öffentliche Datensätze und Dashboards, ohne dass sich Benutzer bei QuickSight anmelden müssen.
$$

$$section
### Namespace $(id="namespace")

Der Amazon-QuickSight-Namespace, der die Dashboard-IDs in dieser Anfrage enthält (anzugeben, wenn identityType `ANONYMOUS` ist)
$$
