# DatabricksPipeline

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Databricks-Pipeline-Konnektors. Die vollständige Dokumentation zu DatabricksPipeline finden Sie <a href="https://docs.open-metadata.org/connectors/pipeline/databricks-pipeline" target="_blank">hier</a>.

## Requirements

Mehr zu den Verbindungsdaten für Databricks (`hostPort`,`token`, `http_path`) finden Sie in dieser <a href="https://docs.open-metadata.org/connectors/database/databricks/troubleshooting" target="_blank">Dokumentation</a>.

Weitere Informationen zum Databricks-Pipeline-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/databricks-pipeline" target="_blank">Dokumentation</a>.

## Anforderungen für die Lineage

Damit die Lineage für Databricks-Pipelines extrahiert werden kann, braucht der Benutzer, zu dem das angegebene Token gehört, die Berechtigung `SELECT` für die folgenden Systemtabellen:

- `system.access.table_lineage` - erforderlich für die Lineage auf Tabellenebene
- `system.access.column_lineage` - erforderlich für die Lineage auf Spaltenebene

Ohne diese Berechtigungen schlägt die Extraktion der Lineage mit einem Zugriffsfehler fehl. Stellen Sie sicher, dass der Administrator Ihres Databricks-Arbeitsbereichs dem Benutzer, dessen Token für die Verbindung verwendet wird, die nötigen Berechtigungen erteilt hat.


## Verbindungsdaten

$$section
### Host Port $(id="hostPort")
Host und Port des Databricks-Dienstes, als Zeichenfolge im Format `hostname:port`, z. B. `adb-xyz.azuredatabricks.net:443`.
$$

$$section
### Token $(id="token")
Erzeugtes Token für die Verbindung zu Databricks, z. B. `dapw488e89a7176f7eb39bbc718617891564`.
$$

$$section
### Connection Timeout $(id="connectionTimeout")
Zeitlimit für den Verbindungsaufbau in Sekunden. Ohne Angabe gilt der Standardwert von 120 Sekunden.
$$

$$section
### HTTP Path $(id="httpPath")
URL der Compute-Ressourcen in Databricks, z. B. `/sql/1.0/warehouses/xyz123`.
$$

$$section
### Lineage Look Back Days $(id="lineageLookBackDays")
Anzahl der Tage, die beim Abrufen der Lineage aus den Systemtabellen von Databricks (system.access.table_lineage und system.access.column_lineage) zurückgeblickt wird. 
Standardwert sind 90 Tage.
$$

$$section
### Connection Arguments $(id="connectionArguments")
Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden.
$$
