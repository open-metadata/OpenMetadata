# Apache Ranger

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Konnektors für den Sicherheitsdienst Apache Ranger bei der Metadaten-Rückführung.

## Requirements

Apache Ranger ist eine zentrale Lösung für die Sicherheitsverwaltung, die Daten in Apache-Hadoop-Clustern umfassend absichert. OpenMetadata kann sich für die Metadaten-Rückführung mit Apache Ranger verbinden.

### Voraussetzungen für Apache Ranger

Damit die Verbindung zu Apache Ranger gelingt, müssen folgende Voraussetzungen erfüllt sein:

- Apache Ranger ab Version 2.0
- Der Dienst Ranger Admin läuft und ist erreichbar
- Sie haben Administratorzugriff auf Ranger oder zumindest Schreibrechte für Richtlinien und Tags
- Zwischen OpenMetadata und der URL von Ranger Admin besteht eine Netzwerkverbindung

### Anforderungen an die Authentifizierung

Der Apache-Ranger-Konnektor unterstützt Basic Authentication:

- **Username**: Ein Benutzerkonto mit ausreichenden Rechten, um Richtlinien und Tags zu schreiben
- **Password**: Das Passwort des angegebenen Benutzerkontos
- Der Benutzer braucht Zugriff auf die APIs von Ranger Admin

### Erforderliche Berechtigungen

Das Benutzerkonto für die Verbindung braucht mindestens folgende Berechtigungen:

**Für die Metadaten-Rückführung:**
- Schreibzugriff auf die Tag-Definitionen
- Schreibzugriff auf die Tag-Verwaltung
- Lesezugriff auf die Dienstdefinitionen zur Prüfung

Ausführlichere Informationen zum Einrichten der passenden Berechtigungen finden Sie in der <a href="https://ranger.apache.org/" target="_blank">Dokumentation zu Apache Ranger</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

URL von Apache Ranger Admin. Geben Sie die vollständige URL einschließlich Protokoll (http/https) und Port an.

Beispiel: `https://ranger-admin.example.com:6080`
$$

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Apache Ranger. Der Benutzer braucht Rechte, um in Ranger Richtlinien und Tags zu schreiben.
$$

$$section
### Password $(id="password")

Passwort für die Verbindung zu Apache Ranger.
$$

## Metadaten-Rückführung

Der Konnektor für den Sicherheitsdienst Apache Ranger ist speziell für die **Metadaten-Rückführung** gedacht. OpenMetadata synchronisiert dabei Metadaten (vor allem Tags) aus Ihren Datenquellen zurück nach Apache Ranger.

### So funktioniert die Metadaten-Rückführung

1. **Ranger als Ziel-Dienst (Sink) konfigurieren**: Richten Sie Apache Ranger in Ihrer Konfiguration der Metadaten-Rückführung als Ziel-Dienst ein
2. **Anbindung der Quelldienste**: Wenn Sie Metadaten aus Quelldiensten wie Snowflake, Trino oder anderen Datenbanken erfassen, kann OpenMetadata diese Metadaten zurück nach Ranger synchronisieren
3. **Synchronisierung der Tags**: Derzeit synchronisieren wir die Tags aus OpenMetadata nach Apache Ranger. So können Sie Sicherheitsrichtlinien auf Grundlage der gefundenen Metadaten verwalten
4. **Verwaltung der Richtlinien**: Wir synchronisieren zwar die Tags nach Ranger, die Kommunikation zwischen Ranger und Ihren Datenquellen müssen Sie aber gesondert konfigurieren

### Wichtige Hinweise

- **Abgleich der Dienstnamen**: Der in Apache Ranger konfigurierte Dienstname muss exakt mit dem Dienstnamen in OpenMetadata übereinstimmen, damit die Metadaten-Rückführung richtig funktioniert
- **Synchronisierung der Tags**: Derzeit synchronisieren wir nur Tags nach Ranger
- **Kommunikation zwischen Quelle und Ranger**: Für die Kommunikation zwischen Apache Ranger und Ihren eigentlichen Datenquellen sind Sie selbst verantwortlich. OpenMetadata übernimmt nur die Synchronisierung der Metadaten nach Ranger
- **Synchronisierung in beide Richtungen**: Derzeit wird nur in eine Richtung synchronisiert, von OpenMetadata nach Ranger

## Fehlerbehebung

### Verbindungsprobleme
- Prüfen Sie, ob der Dienst Apache Ranger Admin läuft und erreichbar ist
- Prüfen Sie die Netzwerkverbindung zwischen OpenMetadata und Apache Ranger
- Stellen Sie sicher, dass die angegebenen Zugangsdaten die nötigen Schreibrechte für Tags und Richtlinien haben

### Probleme bei der Authentifizierung
- Prüfen Sie Benutzername und Passwort für die Basic Authentication
- Stellen Sie sicher, dass das Benutzerkonto aktiv ist und in Apache Ranger die passenden Berechtigungen hat

### Probleme bei der Metadaten-Rückführung
- Prüfen Sie, ob der Dienstname in Apache Ranger exakt mit dem Dienstnamen in OpenMetadata übereinstimmt
- Prüfen Sie, ob der Benutzer in Ranger Schreibrechte für die Verwaltung von Tags und Richtlinien hat
- Stellen Sie sicher, dass der Quelldienst (Trino usw.) in OpenMetadata richtig konfiguriert ist, bevor Sie die Metadaten-Rückführung einrichten

### Probleme beim API-Zugriff
- Prüfen Sie, ob der Benutzer Schreibzugriff auf die APIs von Apache Ranger für Tags und Richtlinien hat
- Prüfen Sie, ob die API-Endpunkte von Apache Ranger aktiviert und erreichbar sind
- Stellen Sie sicher, dass die nötigen Berechtigungen für die Verwaltung von Richtlinien und Tags vergeben sind
