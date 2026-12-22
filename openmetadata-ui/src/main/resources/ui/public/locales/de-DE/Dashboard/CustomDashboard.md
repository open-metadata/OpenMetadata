# Custom Dashboard

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors „Custom Dashboard“.

Dieser Konnektor ist ein Wrapper für jede Python-Klasse, die Sie selbst schreiben und dem Erfassungs-Image von OpenMetadata hinzufügen. Die Idee dahinter: Sie bekommen die Werkzeuge, um jede Quelle in OpenMetadata zu bringen, die nur in Ihrem fachlichen oder technischen Umfeld verfügbar ist.

Mehr über eigene Konnektoren erfahren Sie im folgenden <a href="https://www.youtube.com/watch?v=fDUj30Ub9VE&ab_channel=OpenMetadata" target="_blank">Webinar</a>, in dem sie auch im Einsatz zu sehen sind. Den Demo-Code finden Sie direkt <a href="https://github.com/open-metadata/openmetadata-demo/tree/main/custom-connector" target="_blank">hier</a>.

## Verbindungsdaten

$$section
### Source Python Class $(id="sourcePythonClass")

Name der Python-Klasse der Quelle, die der Erfassungsworkflow instanziiert.

Die Klasse muss die Methode `next_record` implementieren, damit der Workflow fortlaufend Datensätze lesen und an die OpenMetadata-API senden kann.
$$

$$section
### Connection Options $(id="connectionOptions")

Diese Eigenschaft ist nützlich, wenn Sie Eingabeparameter an Ihre Source-Klasse übergeben müssen.

Wenn Sie zum Beispiel Logik abhängig vom Wert eines Parameters namens `business_unit` ausführen möchten, können Sie den Schlüssel `business_unit` mit einem beliebigen Wert übergeben und ihn in der Source so auslesen:

```python
business_unit = self.service_connection.connectionOptions.__root__.get("business_unit")
```

Ein vollständiges Beispiel dieser Implementierung finden Sie <a href="https://github.com/open-metadata/openmetadata-demo/blob/main/custom-connector/connector/my_csv_connector.py#L91" target="_blank">hier</a>.

$$

## Verbindungstest

Der Verbindungstest ist hier deaktiviert, weil es sich um eine eigene Implementierung handelt. Empfohlen wird, die Verbindung zu Ihrer Quelle als ersten Schritt im Erfassungsprozess zu prüfen.
