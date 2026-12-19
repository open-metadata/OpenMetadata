# SAP ERP

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des SAP-ERP-Konnektors.

## Requirements

Um SAP-ERP-Metadaten zu extrahieren, brauchen Sie die folgenden Berechtigungen:

- **API-Zugriff**: Sie brauchen in Ihrer SAP-ERP-Instanz die Berechtigung „API Enabled“.

Weitere Informationen zum SAP-ERP-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/sap-erp" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der SAP-ERP-Instanz an. Geben Sie ihn als Zeichenfolge im Format `https://hostname.com` an.
$$

$$section
### Api Key $(id="apiKey")

API-Schlüssel für die Authentifizierung bei den APIs von SAP ERP
$$

$$section
### Database Name $(id="databaseName")
In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei SAP ERP gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Database Schema $(id="databaseSchema")
In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei SAP ERP gibt es kein Datenbankschema in diesem Sinne. Wenn Ihre Daten in einem Datenbankschema mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Pagination Limit $(id="paginationLimit")

Paginierungslimit für die Abfragen an die SAP-ERP-API, mit denen die Entitäten abgerufen werden.
$$

$$section
### Connection Options $(id="connectionOptions")

Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
