# IOMETE

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des IOMETE-Konnektors.

## Requirements

Der IOMETE-Benutzer braucht Zugriff auf den Lakehouse-Cluster und ausreichende Berechtigungen, um Metadaten zu lesen.

Weitere Informationen zum IOMETE-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/iomete" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Host des IOMETE-Dienstes. Optional können Sie den Port im Format `host:port` angeben (z. B. `dev.iomete.cloud:443`). Ist kein Port angegeben, wird standardmäßig Port `443` verwendet.
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu IOMETE. Der Benutzer sollte berechtigt sein, alle Metadaten in IOMETE zu lesen.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu IOMETE.
$$

$$section
### Cluster $(id="cluster")

Name des Lakehouse-Clusters in IOMETE, mit dem verbunden wird. Er wird als Abfrageparameter `cluster` in der Verbindungs-URL übergeben.
$$

$$section
### Data Plane $(id="dataPlane")

Name der Data Plane in IOMETE. Er wird als Abfrageparameter `data_plane` in der Verbindungs-URL übergeben (z. B. `default`).
$$

$$section
### Catalog $(id="catalog")

Katalog der Datenquelle (z. B. `spark_catalog`). Dieser Parameter ist optional: Ist er angegeben, wird die Erfassung der Metadaten auf diesen Katalog beschränkt. Bleibt er leer, durchsucht OpenMetadata den Standardkatalog.
$$

$$section
### Database Schema $(id="databaseSchema")

Datenbank (Schema) in IOMETE, auf die die Erfassung der Metadaten beschränkt wird (z. B. `default`, `finance_db`). Dieser Parameter ist optional: Bleibt er leer, versucht OpenMetadata, alle Schemata im Katalog zu durchsuchen.
$$
