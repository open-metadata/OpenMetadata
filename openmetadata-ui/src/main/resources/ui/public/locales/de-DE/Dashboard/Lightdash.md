# Lightdash

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Lightdash-Konnektors.

Weitere Informationen zum Lightdash-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/lightdash" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt an, unter welcher Netzwerkadresse Ihre Lightdash-Instanz erreichbar ist, bestehend aus Hostname und Portnummer. Geben Sie ihn als URI an, je nach Sicherheitsanforderungen im Format `http://hostname:port` oder `https://hostname:port`.

Läuft Lightdash zum Beispiel auf Ihrem lokalen Rechner, könnten Sie `http://localhost:8080` verwenden. Ist es auf einem Server bereitgestellt, etwa `https://lightdash.example.com:3000`.

Stellen Sie sicher, dass der angegebene Port in den Einstellungen Ihrer Netzwerk-Firewall offen und erreichbar ist.
$$

$$section
### API Key $(id="apiKey")

Mit diesem Parameter werden Anfragen an Ihre Lightdash-Instanz authentifiziert. Bewahren Sie den API-Schlüssel sicher auf und geben Sie ihn nur an berechtigte Anwendungen oder Benutzer weiter. 

Der API-Schlüssel wird im Header Ihrer HTTP-Anfragen mitgeschickt und weist so Ihren Zugriff auf die Lightdash-API nach.

In einer HTTP-Anfrage könnten Sie den API-Schlüssel zum Beispiel so angeben:
Authorization: Bearer YOUR_API_KEY

Ersetzen Sie `YOUR_API_KEY` durch den tatsächlichen Schlüssel aus Ihrer Lightdash-Instanz.
$$

$$section
### Project UUID $(id="projectUUID")

Dieser Parameter bezeichnet eindeutig ein Projekt in Ihrer Lightdash-Instanz. Über die Projekt-UUID werden API-Anfragen oder Konfigurationseinstellungen einem bestimmten Projekt zugeordnet.

Sie finden die Projekt-UUID in Ihrem Lightdash-Dashboard oder über die API. Geben Sie sie in Anfragen an, die sich auf ein bestimmtes Projekt beziehen.

Halten Sie die Projekt-UUID bereit, wenn Sie Integrationen konfigurieren oder Workflows mit Ihren Lightdash-Projekten automatisieren.
$$

$$section
### Space UUID $(id="spaceUUID")

Dieser Parameter bezeichnet einen bestimmten „Space“ in Ihrer Lightdash-Instanz, also einen Container, in dem Dashboards, Diagramme und andere Assets organisiert werden. Über die Space-UUID wird bei API-Anfragen oder Einstellungen ein bestimmter Space angesprochen.

Sie können die Space-UUID in Ihrem Lightdash-Dashboard oder über die API abrufen. Geben Sie sie in Anfragen an, die mit Ressourcen in diesem Space arbeiten.

Verwenden Sie die richtige Space-UUID, wenn Sie Ihre Daten organisieren oder Aufgaben automatisieren, damit Sie mit dem gewünschten Space arbeiten.
$$

$$section
### Proxy Authentication $(id="proxyAuthentication")

Mit diesem Parameter geben Sie Anmeldedaten an, wenn sich Ihre Lightdash-Instanz über einen Proxyserver authentifizieren muss. Die Proxy-Authentifizierung stellt sicher, dass nur berechtigter Datenverkehr den Proxy passiert, um auf externe Ressourcen zuzugreifen oder mit Lightdash zu kommunizieren.

Für die Proxy-Authentifizierung geben Sie in der Regel einen Benutzernamen und ein Passwort an, die oft zu einer Zeichenfolge zusammengefasst und im Header `Proxy-Authorization` übergeben werden.

Bewahren Sie Ihre Anmeldedaten sicher auf und schreiben Sie vertrauliche Angaben nicht direkt in Ihre Konfigurationsdateien. Aktualisieren und wechseln Sie die Anmeldedaten regelmäßig, um die Sicherheit zu erhalten.
$$
