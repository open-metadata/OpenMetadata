# OpenMetadata

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des OpenMetadata-Konnektors.

## Requirements
<!-- to be updated -->
Weitere Informationen zum OpenMetadata-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/metadata" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Cluster Name $(id="clusterName")

Clustername zur Unterscheidung der OpenMetadata-Server-Instanz
<!-- clusterName to be updated -->
$$

$$section
### Host Port $(id="hostPort")

Konfiguration des OpenMetadata-Servers. Muss den API-Endpunkt enthalten, z. B. http://localhost:8585/api
<!-- hostPort to be updated -->
$$

$$section
### Auth Provider $(id="authProvider")

Authentifizierungsanbieter des OpenMetadata-Servers. Konfigurieren Sie dieselben Authentifizierungsanbieter wie auf dem OpenMetadata-Server.
<!-- authProvider to be updated -->
$$

$$section
### Verify SSL $(id="verifySSL")

SSL-Prüfung auf Clientseite. Ist sie aktiviert, konfigurieren Sie auch SSLConfig.
<!-- verifySSL to be updated -->
$$

$$section
### Ssl Config $(id="sslConfig")

SSL-Konfiguration des Clients
<!-- sslConfig to be updated -->
$$

$$section
### Certificate Path $(id="certificatePath")

Pfad zum CA-Zertifikat, z. B. /path/to/public.cert. Wird verwendet, wenn Verify SSL auf `validate` steht.
<!-- certificatePath to be updated -->
$$

$$section
### Security Config $(id="securityConfig")

Sicherheitskonfiguration des OpenMetadata-Clients.
<!-- securityConfig to be updated -->
$$

$$section
### Secret Key $(id="secretKey")

Geheimer Client-Schlüssel für Custom OIDC.
<!-- secretKey to be updated -->
$$

$$section
### Audience $(id="audience")

Audience-URL für Google SSO
<!-- audience to be updated -->
$$

$$section
### Security Config $(id="securityConfig")

Sicherheitskonfiguration des OpenMetadata-Clients.
<!-- securityConfig to be updated -->
$$

$$section
### Client ID $(id="clientId")

Client-ID für Custom OIDC.
<!-- clientID to be updated -->
$$

$$section
### Org URL $(id="orgURL")

Org-URL von Okta.
<!-- orgURL to be updated -->
$$

$$section
### Private Key $(id="privateKey")

Privater Schlüssel für Okta.
<!-- privateKey to be updated -->
$$

$$section
### Email $(id="email")

E-Mail-Adresse des Okta-Dienstkontos.
<!-- email to be updated -->
$$

$$section
### Scopes $(id="scopes")

Azure-Client-ID.
<!-- scopes to be updated -->
$$

$$section
### Security Config $(id="securityConfig")

Sicherheitskonfiguration des OpenMetadata-Clients.
<!-- securityConfig to be updated -->
$$

$$section
### Client ID $(id="clientId")

Client-ID für Custom OIDC.
<!-- clientID to be updated -->
$$

$$section
### Secret Key $(id="secretKey")

Geheimer Client-Schlüssel für Custom OIDC.
<!-- secretKey to be updated -->
$$

$$section
### Domain $(id="domain")

Domain von Auth0.
<!-- domain to be updated -->
$$

$$section
### Security Config $(id="securityConfig")

Sicherheitskonfiguration des OpenMetadata-Clients.
<!-- securityConfig to be updated -->
$$

$$section
### Client Secret $(id="clientSecret")

Client-Geheimnis für Azure SSO
<!-- clientSecret to be updated -->
$$

$$section
### Authority $(id="authority")

Authority für Azure SSO
<!-- authority to be updated -->
$$

$$section
### Client ID $(id="clientId")

Client-ID für Custom OIDC.
<!-- clientID to be updated -->
$$

$$section
### Scopes $(id="scopes")

Azure-Client-ID.
<!-- scopes to be updated -->
$$

$$section
### Security Config $(id="securityConfig")

Sicherheitskonfiguration des OpenMetadata-Clients.
<!-- securityConfig to be updated -->
$$

$$section
### Client ID $(id="clientId")

Client-ID für Custom OIDC.
<!-- clientID to be updated -->
$$

$$section
### Secret Key $(id="secretKey")

Geheimer Client-Schlüssel für Custom OIDC.
<!-- secretKey to be updated -->
$$

$$section
### Token Endpoint $(id="tokenEndpoint")

Token-Endpunkt für Custom OIDC.
<!-- tokenEndpoint to be updated -->
$$

$$section
### Security Config $(id="securityConfig")

Sicherheitskonfiguration des OpenMetadata-Clients.
<!-- securityConfig to be updated -->
$$

$$section
### Jwt Token $(id="jwtToken")

Von OpenMetadata erzeugtes JWT-Token.
<!-- jwtToken to be updated -->
$$

$$section
### Secrets Manager Provider $(id="secretsManagerProvider")

Secrets-Manager-Anbieter von OpenMetadata. Konfigurieren Sie dieselben Secrets-Manager-Anbieter wie auf dem OpenMetadata-Server.
<!-- secretsManagerProvider to be updated -->
$$

$$section
### Secrets Manager Credentials $(id="secretsManagerCredentials")

Client-Zugangsdaten für den Secrets Manager von OpenMetadata
<!-- secretsManagerCredentials to be updated -->
$$

$$section
### AWS Access Key ID $(id="awsAccessKeyId")

AWS Access Key ID.
<!-- awsAccessKeyID to be updated -->
$$

$$section
### AWS Secret Access Key $(id="awsSecretAccessKey")

AWS Secret Access Key.
<!-- awsSecretAccessKey to be updated -->
$$

$$section
### AWS Region $(id="awsRegion")

AWS-Region
<!-- awsRegion to be updated -->
$$

$$section
### AWS Session Token $(id="awsSessionToken")

AWS Session Token.
<!-- awsSessionToken to be updated -->
$$

$$section
### Endpoint URL $(id="endPointURL")

Endpunkt-URL für AWS
<!-- endPointURL to be updated -->
$$

$$section
### Profile Name $(id="profileName")

Der Name eines Profils, das für die boto-Sitzung verwendet wird.
<!-- profileName to be updated -->
$$

$$section
### Assume Role ARN $(id="assumeRoleArn")

Der Amazon Resource Name (ARN) der zu übernehmenden Rolle. Pflichtfeld bei Assume Role
<!-- assumeRoleARN to be updated -->
$$

$$section
### Assume Role Session Name $(id="assumeRoleSessionName")

Eine Kennung für die Sitzung der übernommenen Rolle. Mit diesem Sitzungsnamen unterscheiden Sie Sitzungen eindeutig, wenn dieselbe Rolle von verschiedenen Prinzipalen oder aus verschiedenen Gründen übernommen wird. Pflichtfeld bei Assume Role
<!-- assumeRoleSessionName to be updated -->
$$

$$section
### Assume Role Source Identity $(id="assumeRoleSourceIdentity")

Der Amazon Resource Name (ARN) der zu übernehmenden Rolle. Optionales Feld bei Assume Role
<!-- assumeRoleSourceIdentity to be updated -->
$$

$$section
### Api Version $(id="apiVersion")

Zu verwendende API-Version des OpenMetadata-Servers.
<!-- apiVersion to be updated -->
$$

$$section
### Include Topics $(id="includeTopics")

Topics in die Indizierung einbeziehen
<!-- includeTopics to be updated -->
$$

$$section
### Include Tables $(id="includeTables")

Tabellen in die Indizierung einbeziehen
<!-- includeTables to be updated -->
$$

$$section
### Include Dashboards $(id="includeDashboards")

Dashboards in die Indizierung einbeziehen
<!-- includeDashboards to be updated -->
$$

$$section
### Include Pipelines $(id="includePipelines")

Pipelines in die Indizierung einbeziehen
<!-- includePipelines to be updated -->
$$

$$section
### Include Ml Models $(id="includeMlModels")

ML-Modelle in die Indizierung einbeziehen
<!-- includeMlModels to be updated -->
$$

$$section
### Include Users $(id="includeUsers")

Benutzer in die Indizierung einbeziehen
<!-- includeUsers to be updated -->
$$

$$section
### Include Teams $(id="includeTeams")

Teams in die Indizierung einbeziehen
<!-- includeTeams to be updated -->
$$

$$section
### Include Glossary Terms $(id="includeGlossaryTerms")

Glossarbegriffe in die Indizierung einbeziehen
<!-- includeGlossaryTerms to be updated -->
$$

$$section
### Include Tags $(id="includeTags")

Tags in die Indizierung einbeziehen
<!-- includeTags to be updated -->
$$

$$section
### Include Policy $(id="includePolicy")

Tags für Richtlinien einbeziehen
<!-- includePolicy to be updated -->
$$

$$section
### Include Messaging Services $(id="includeMessagingServices")

Messaging-Dienste in die Indizierung einbeziehen
<!-- includeMessagingServices to be updated -->
$$

$$section
### Enable Version Validation $(id="enableVersionValidation")

Versionen von OpenMetadata-Server und -Client prüfen.
<!-- enableVersionValidation to be updated -->
$$

$$section
### Include Database Services $(id="includeDatabaseServices")

Datenbankdienste in die Indizierung einbeziehen
<!-- includeDatabaseServices to be updated -->
$$

$$section
### Include Pipeline Services $(id="includePipelineServices")

Pipeline-Dienste in die Indizierung einbeziehen
<!-- includePipelineServices to be updated -->
$$

$$section
### Limit Records $(id="limitRecords")

Begrenzt die Anzahl der Datensätze für die Indizierung.
<!-- limitRecords to be updated -->
$$

$$section
### Force Entity Overwriting $(id="forceEntityOverwriting")

Erzwingt bei der Erfassung das Überschreiben aller Entitäten.
<!-- forceEntityOverwriting to be updated -->
$$

$$section
### Elastics Search $(id="elasticsSearch")

Konfiguration der Sink-Komponente im Ingestion-Framework von OpenMetadata.
<!-- elasticsSearch to be updated -->
$$

$$section
### Config $(id="config")

Schlüssel-Wert-Paare, die an die Workflow-Komponente übergeben werden.
<!-- config to be updated -->
$$

$$section
### Extra Headers $(id="extraHeaders")

extraHeaders
<!-- extraHeaders to be updated -->
$$
