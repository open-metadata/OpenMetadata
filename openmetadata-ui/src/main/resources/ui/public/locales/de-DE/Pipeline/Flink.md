# Flink
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Apache-Flink-Konnektors.

## Requirements

OpenMetadata ist mit Flink bis Version <a href="https://nightlies.apache.org/flink/flink-docs-master/docs/dev/table/sql/gettingstarted/" target="_blank">1.19.0</a> integriert und funktioniert auch mit künftigen Flink-Versionen weiter.

Das Ingestion-Framework verbindet sich über die REST-APIs von Flink mit der Instanz und führt darüber die API-Aufrufe aus

Weitere Informationen zum Flink-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/pipeline/flink" target="_blank">Dokumentation</a>.

## Verbindungsdaten
$$section
### Host and Port $(id="hostPort")
URI für die Verwaltung des Pipeline-Dienstes. Geben Sie sie als URI-String im Format `scheme://hostname:port` an, z. B. `http://localhost:8083` oder `http://host.docker.internal:8083`.
$$

$$section
### Flink Connection Config $(id="FlinkConnectionConfig")
OpenMetadata unterstützt eine SSL-Konfiguration.
`Optional`.
$$


$$section
### Verify SSL $(id="verifySSL")
Ob bei der Authentifizierung das SSL-Zertifikat geprüft werden soll.
$$
