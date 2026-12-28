# Timescale

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Timescale-Konnektors.

Weitere Informationen zum Timescale-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/timescale" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")

Optionen für das SQLAlchemy-Treiberschema.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu TimescaleDB. Der Benutzer sollte berechtigt sein, alle Metadaten in TimescaleDB zu lesen.
$$

$$section
### Auth Config $(id="authType")
Es gibt drei Arten der Authentifizierung:
- Basic Auth.
- IAM based Auth.
- Azure Based Auth.

Sie können sich bei der Timescale-Instanz mit `Basic Authentication` anmelden, also mit einem Passwort, **oder** mit `IAM based Authentication` für AWS-Dienste **oder** mit `Azure Based Authentication` für Azure-Dienste.
$$

## Basic Auth

$$section
### Password $(id="password")
Passwort für die Verbindung zu Timescale.
$$

## IAM Auth Config

$$note
Wenn Sie IAM-Authentifizierung verwenden, fügen Sie <br />`"ssl": {"ssl-mode": "allow"}` unter „Connection Arguments“ hinzu.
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

## Azure Auth Config

$$section
### Client ID $(id="clientId")

Eine eindeutige Kennung für das Dienstkonto. Sie finden sie als Wert des Schlüssels `client_id` in der Schlüsseldatei des Dienstkontos.
$$

$$section
### Client Secret $(id="clientSecret")
So erhalten Sie das Client-Geheimnis:

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für diese Verbindung verwenden.
4. Wählen Sie unter `Manage` den Eintrag `Certificates & secrets` aus.
5. Wählen Sie unter `Client secrets` den Eintrag `New client secret` aus.
6. Geben Sie im Pop-up-Fenster `Add a client secret` eine Beschreibung für das Anwendungsgeheimnis ein. Legen Sie fest, wann es ablaufen soll, und wählen Sie `Add` aus.
7. Kopieren Sie im Abschnitt `Client secrets` die Zeichenfolge in der Spalte `Value` des neu erstellten Anwendungsgeheimnisses.

$$

$$section
### Tenant ID $(id="tenantId")

So erhalten Sie die Mandanten-ID:

1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für Power BI verwenden.
4. Kopieren Sie im Abschnitt `Overview` die `Directory (tenant) ID`.
$$

$$section
### Storage Account Name $(id="accountName")

Kontoname Ihres Speicherkontos.
$$

$$section
### Key Vault Name $(id="vaultName")

Name des Key Vault.
$$

$$section
### Scopes $(id="scopes")

Damit OM die Trino-Auth-APIs über Ihre Azure-AD-App nutzen kann, müssen Sie den Scope hinzufügen:
1. Melden Sie sich bei <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a> an.
2. Suchen Sie nach `App registrations` und wählen Sie den Link `App registrations` aus.
3. Wählen Sie die `Azure AD`-App aus, die Sie für Trino verwenden.
4. Kopieren Sie im Abschnitt `Expose an API` den `Application ID URI`.
5. Stellen Sie sicher, dass der URI auf `/.default` endet. Falls nicht, können Sie die Endung manuell anhängen.
$$

$$section
### Host and Port $(id="hostPort")

Host und Port des TimescaleDB-Dienstes.
$$

$$section
### Database $(id="database")

Datenbank der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf eine einzige Datenbank beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Datenbanken zu durchsuchen.
$$

$$section
### Ingest all Database $(id="ingestAllDatabases")

Erfasst Daten aus allen Datenbanken in TimescaleDB. Zusätzlich können Sie databaseFilterPattern verwenden.
$$


$$section
### SSL Mode $(id="sslMode")

SSL-Modus für die Verbindung zur Timescale-Datenbank, z. B. `prefer`, `verify-ca`, `allow` usw.
$$
$$note
Wenn Sie `IAM auth` verwenden, wählen Sie `allow` (empfohlen) oder eine andere Option, die zu Ihrem Anwendungsfall passt.
$$

$$section
### SSL CA $(id="caCertificate")
Das CA-Zertifikat für die SSL-Validierung (`sslrootcert`).
$$
$$note
Timescale benötigt nur das CA-Zertifikat.
$$

$$section
### Classification Name $(id="classificationName")

Eigener OpenMetadata-Klassifizierungsname für die Richtlinien-Tags von TimescaleDB.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Query Statement Source $(id="queryStatementSource")

Vollständig qualifizierter Name der Ansicht oder Tabelle für die Abfrageprotokolle. Ohne Angabe wird `pg_stat_statements` verwendet.

Damit können Sie eine eigene Ansicht konfigurieren (z. B. `my_schema.custom_pg_stat_statements`), wenn der direkte Zugriff auf `pg_stat_statements` eingeschränkt ist. Das ist hilfreich in Umgebungen, deren Sicherheitsrichtlinien verlangen, dass der Inhalt von `pg_stat_statements` über eine eigene Ansicht bereitgestellt wird, statt direkten Zugriff zu gewähren.

Die eigene Ansicht muss dieselben Spalten wie `pg_stat_statements` haben (`query`, `dbid`, `userid` und je nach Postgres-Version `total_exec_time` oder `total_time`).
$$
