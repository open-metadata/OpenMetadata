# Spline

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Spline-Konnektors. Die vollständige Dokumentation zu Spline finden Sie <a href="https://docs.open-metadata.org/connectors/pipeline/spline" target="_blank">hier</a>.

## Requirements

Die Metadaten von Spline werden über die <a href="https://absaoss.github.io/spline/" target="_blank">API</a> von Spline ausgelesen.

## Verbindungsdaten

$$section
### Spline REST Server Host & Port $(id="hostPort")

OpenMetadata liest über die APIs des Spline REST Server die Ausführungsdetails aus Spline aus und erzeugt daraus die Lineage.

Geben Sie den Wert als URI-String im Format `scheme://hostname:port` an, z. B. `http://localhost:8080` oder `http://host.docker.internal:8080`.


$$

$$section
### Spline UI Host & Port $(id="uiHostPort")

Spline UI Host & Port ist ein optionales Feld, aus dem die Weiterleitungs-URL von OpenMetadata zum Spline-Portal erzeugt wird. 

Geben Sie den Wert als URI-String im Format `scheme://hostname:port` an, z. B. `http://localhost:9090` oder `http://host.docker.internal:9090`.
$$