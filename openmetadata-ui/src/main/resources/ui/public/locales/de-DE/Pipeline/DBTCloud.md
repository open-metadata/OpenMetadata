# DBTCloud
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des DBTCloud-Konnektors.

## Requirements

OpenMetadata ist mit dbt Cloud bis Version <a href="https://docs.getdbt.com/docs/get-started-dbt" target="_blank">1.8</a> integriert und funktioniert auch mit künftigen Versionen von dbt Cloud weiter.

Das Ingestion-Framework verbindet sich über die <a href="https://docs.getdbt.com/dbt-cloud/api-v2#/" target="_blank">APIs von dbt Cloud</a> mit dbt Cloud und ruft die Metadaten ab.

Weitere Informationen zum dbt-Cloud-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/dbtcloud" target="_blank">Dokumentation</a>.

## Verbindungsdaten
$$section
### Host $(id="host")
Access URL von dbt Cloud, z. B. `https://abc12.us1.dbt.com`. Öffnen Sie die Kontoeinstellungen von dbt Cloud und dort den Abschnitt „Access URLs“. Dort stehen verschiedene URLs, als Host brauchen wir die `Access URL` aus diesem Abschnitt. Weitere Informationen finden Sie <a href="https://docs.getdbt.com/docs/cloud/about-cloud/access-regions-ip-addresses#api-access-urls" target="_blank">hier</a>.
$$

$$section
### Discovery API URL $(id="discoveryAPI")
Discovery API URL von dbt Cloud, z. B. `https://abc12.metadata.us1.dbt.com/graphql`. Öffnen Sie die Kontoeinstellungen von dbt Cloud, in denen Sie auch die Access URL gefunden haben. Scrollen Sie dort nach unten zur `Discovery API URL`. Endet Ihre `Discovery API URL` nicht auf `/graphql`, ergänzen Sie es. Achten Sie darauf, dass Ihre URL auf `/graphql` endet. Beachten Sie, dass sich die `Semantic Layer GraphQL API URL` von der `Discovery API URL` unterscheidet.
$$

$$section
### Account Id $(id="accountId")
Die Account ID Ihres dbt-Cloud-Projekts. Öffnen Sie die Kontoeinstellungen von dbt Cloud, unter `Account information` finden Sie die `Account ID`. Sie ist eine Zahl, OpenMetadata verarbeitet sie aber als Zeichenfolge.
$$

$$section
### Job Ids $(id="jobIds")
Job-IDs der Jobs in Ihrem dbt-Cloud-Projekt, deren Metadaten abgerufen werden sollen. Die ID steht in der URL nach dem Segment "jobs". In einer URL wie `https://cloud.getdbt.com/accounts/123/projects/87477/jobs/73659994` ist die Job-ID zum Beispiel `73659994`. Sie ist eine Zahl, OpenMetadata verarbeitet sie aber als Zeichenfolge. Ohne Angabe werden alle Jobs unter der Account ID erfasst. `Optional`
$$

$$section
### Project Ids $(id="projectIds")
Projekt-IDs Ihres dbt-Cloud-Kontos, deren Metadaten abgerufen werden sollen. Die ID steht in der URL nach dem Segment "projects". In einer URL wie `https://cloud.getdbt.com/accounts/123/projects/87477/jobs/73659994` ist die Projekt-ID zum Beispiel `87477`. Sie ist eine Zahl, OpenMetadata verarbeitet sie aber als Zeichenfolge. Ohne Angabe werden alle Projekte unter der Account ID erfasst. `Optional`

Hinweis: Sind `Job Ids` angegeben, haben sie Vorrang, und der Filter `Project Ids` wird ignoriert. `Project Ids` lässt sich mit `Environment Ids` kombinieren, um nach Jobs zu filtern, die beide Kriterien erfüllen.
$$

$$section
### Environment Ids $(id="environmentIds")
Umgebungs-IDs Ihres dbt-Cloud-Kontos, deren Metadaten abgerufen werden sollen. Die Umgebungs-ID steht in der URL, wenn Sie in dbt Cloud eine Umgebung ansehen. In einer URL wie `https://cloud.getdbt.com/accounts/123/projects/87477/environments/45678` ist die Umgebungs-ID zum Beispiel `45678`. Sie ist eine Zahl, OpenMetadata verarbeitet sie aber als Zeichenfolge. Ohne Angabe werden alle Umgebungen unter der Account ID erfasst. `Optional`

Hinweis: Sind `Job Ids` angegeben, haben sie Vorrang, und der Filter `Environment Ids` wird ignoriert. `Environment Ids` lässt sich mit `Project Ids` kombinieren, um nach Jobs zu filtern, die beide Kriterien erfüllen.
$$

$$section
### Token $(id="token")
Das Authentifizierungstoken Ihres API-Kontos bei dbt Cloud. Wie Sie Ihr Zugriffstoken erhalten, steht in der Dokumentation <a href="https://docs.getdbt.com/docs/dbt-cloud-apis/authentication" target="_blank">hier</a>.
Achten Sie darauf, dass das Token die nötigen Berechtigungen hat, um GraphQL-Abfragen auszuführen und Details zu Jobs und Ausführungen abzurufen. 
$$
