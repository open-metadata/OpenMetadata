# AlationSink

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Alation-Sink-Konnektors.

Der Konnektor überträgt Daten aus OpenMetadata nach Alation.

## Requirements
Der Konnektor schreibt die Daten mit `POST`-Anfragen nach Alation.
Daher sind Benutzer-Zugangsdaten oder ein Zugriffstoken mit der Berechtigung `Source Admin`, `Catalog Admin` oder `Server Admin` nötig.

Weitere Informationen zum Alation-Sink-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/metadata/alationsink" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")

Host und Port des Alation-Dienstes.
$$

$$section
### Authentication Type $(id="authType")

Folgende Authentifizierungsarten werden unterstützt:

1. Basic Authentication: Aus den Zugangsdaten des Benutzers wird das Zugriffstoken erzeugt, das für die Authentifizierung an den Alation-APIs nötig ist.
- username: Benutzername des Benutzers.
- password: Passwort des Benutzers.

2. Access Token Authentication: Ein Zugriffstoken, das Sie mit den <a href="https://developer.alation.com/dev/docs/authentication-into-alation-apis#create-via-ui" target="_blank">hier</a> beschriebenen Schritten erstellt haben, können Sie direkt eintragen. Es wird unmittelbar für die Authentifizierung an den Alation-APIs verwendet
- accessToken: erzeugtes Zugriffstoken
$$

$$section
### Project Name $(id="projectName")

Projektname, unter dem das refreshToken erstellt wird. Der Name ist frei wählbar.
$$


$$section
### Pagination Limit $(id="paginationLimit")

Paginierungslimit für die Paginierung der Alation-APIs
$$

$$section
### DataSource Links $(id="datasourceLinks")

Fügen Sie eine benutzerdefinierte Zuordnung zwischen Datenbanken in OpenMetadata und DataSources in Alation hinzu.
Ist diese Zuordnung vorhanden, sucht der Konnektor die DataSource nur in Alation, um darin weitere Entitäten anzulegen. Er legt die DataSource in Alation nicht an, sie muss vorher erstellt werden.

Die Zuordnung hat das Format `alation_datasource_id: openmetadata database fqn`

Ein Beispiel für die Zuordnung:
```yaml
datasourceLinks: {
    "23": "sample_data.ecommerce_db",
    "15": "mysql_prod.customers_db",
}
```
$$


$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
