# Custom Drive

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors „Custom Drive“.

Dieser Konnektor ist ein Wrapper für jede Python-Klasse, die Sie selbst schreiben und dem Erfassungs-Image von OpenMetadata hinzufügen. Die Idee dahinter: Sie bekommen die Werkzeuge, um jede Quelle in OpenMetadata zu bringen, die nur in Ihrem fachlichen oder technischen Umfeld verfügbar ist.

Mehr über eigene Konnektoren erfahren Sie im folgenden [Webinar](https://www.youtube.com/watch?v=fDUj30Ub9VE&ab_channel=OpenMetadata), in dem sie auch im Einsatz zu sehen sind. Den Demo-Code finden Sie direkt [hier](https://github.com/open-metadata/openmetadata-demo/tree/main/custom-connector).

## Verbindungsdaten

$$section
### Connection Arguments $(id="connectionArguments")

Erweiterte Argumente für Ihre eigene Implementierung. Das können beliebige Schlüssel-Wert-Paare sein, die Ihr eigener Konnektor braucht.

Mögliche Verwendungen:
- eigene Authentifizierungsparameter
- dienstspezifische API-Optionen
- Einstellungen zur Datentransformation
- Konfiguration für Debugging und Protokollierung
$$

$$section
### Connection Options $(id="connectionOptions")

Diese Eigenschaft ist nützlich, wenn Sie Eingabeparameter an Ihre Source-Klasse übergeben müssen.

Wenn Sie zum Beispiel Logik abhängig vom Wert eines Parameters namens `business_unit` ausführen möchten, können Sie den Schlüssel `business_unit` mit einem beliebigen Wert übergeben und ihn in der Source so auslesen:

```python
business_unit = self.service_connection.connectionOptions.__root__.get("business_unit")
```

Ein vollständiges Beispiel dieser Implementierung finden Sie [hier](https://github.com/open-metadata/openmetadata-demo/blob/main/custom-connector/connector/my_csv_connector.py#L91).

$$

## Verbindungstest

Der Verbindungstest ist hier deaktiviert, weil es sich um eine eigene Implementierung handelt. Empfohlen wird, die Verbindung zu Ihrer Quelle als ersten Schritt im Erfassungsprozess zu prüfen.
