## QlikCloud

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Qlik-Cloud-Konnektors.

Konfigurieren und planen Sie die Metadaten- und Profiler-Workflows für QlikCloud in der OpenMetadata-Oberfläche:


## Requirements

Die Metadaten werden über die <a href="https://qlik.dev/apis/" target="_blank">Qlik Cloud REST APIs</a> ausgelesen.

Weitere Informationen zum Qlik-Cloud-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/qlikcloud" target="_blank">Dokumentation</a>.


## Verbindungsdaten

$$section
### Qlik Cloud API Token $(id="token")

API-Token für den Zugriff auf die Qlik-Cloud-APIs. Weitere Details finden Sie in <a href="https://help.qlik.com/en-US/cloud-services/Subsystems/Hub/Content/Sense_Hub/Admin/mc-generate-api-keys.htm" target="_blank">diesem</a> Dokument.

Beispiel: `eyJhbGciOiJFU***`
$$


$$section
### Qlik Cloud Host Port $(id="hostPort")

Dieses Feld enthält die Basis-URL Ihres Qlik-Cloud-Portals. Sie wird verwendet, um die Links zu Dashboards und Diagrammen zu erzeugen.

Beispiel: `https://<TenantURL>.qlikcloud.com`
$$


$$section
### Qlik Cloud Space Types $(id="spaceTypes")

Wählen Sie die Space-Typen von Qlik Cloud aus, nach denen die erfassten Dashboards gefiltert werden sollen.

Beispiel: `Personal`, `Shared`, `Managed`, `Data`
$$