# Hex

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Hex-Konnektors.

## Requirements

Um auf die Hex-APIs zuzugreifen und Projekte, Notebooks und Datensätze aus Hex in OpenMetadata zu importieren, brauchen Sie ein **Hex-API-Token**.

## Einrichtung und Berechtigungen des Hex-Kontos

### Schritt 1: API-Token erzeugen

So erzeugen Sie ein API-Token in Hex:

1. Melden Sie sich bei Ihrem <a href="https://app.hex.tech" target="_blank">Hex-Konto</a> an.
2. Öffnen Sie die Einstellungen Ihres Kontos oder Ihres Arbeitsbereichs.
3. Wechseln Sie in den Bereich für API-Tokens.
4. Erzeugen Sie je nach Bedarf ein neues Token:
   - **Personal Token**: für den Zugriff auf Ihre persönlichen Projekte
   - **Workspace Token**: für den Zugriff auf alle Projekte eines Arbeitsbereichs (erfordert Administratorrechte)
5. Kopieren Sie das erzeugte Token und bewahren Sie es sicher auf.

### Schritt 2: API-Zugriff prüfen

Stellen Sie sicher, dass Ihr Token die nötigen Berechtigungen hat, um:
- Projekte aufzulisten und zu lesen
- auf die Metadaten von Projekten zuzugreifen
- Inhalte und Ausgaben von Notebooks zu lesen

Weitere Informationen zum Hex-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/hex" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Die URL Ihrer Hex-Instanz. 

Für Hex in der Cloud verwenden Sie `https://app.hex.tech`.

Für selbst gehostete Hex-Instanzen geben Sie die URL Ihrer eigenen Domain an.
$$

$$section
### Token Type $(id="tokenType")

Wählen Sie die Art des Tokens, mit dem Sie sich authentifizieren:

- `personal`: Mit einem persönlichen Zugriffstoken importieren Sie die Projekte, auf die Sie Zugriff haben
- `workspace`: Mit einem Token für den Arbeitsbereich importieren Sie alle Projekte des Arbeitsbereichs (erfordert Administratorrechte für den Arbeitsbereich)

Standardwert ist `personal`.
$$

$$section
### API Token $(id="token")

Das API-Token für die Authentifizierung bei Hex.

So erzeugen Sie ein Token:
1. Melden Sie sich bei Ihrem Hex-Konto an
2. Öffnen Sie die Einstellungen („Settings“)
3. Wechseln Sie in den Bereich für API-Tokens
4. Erzeugen Sie ein neues persönliches Token oder ein Token für den Arbeitsbereich
5. Kopieren Sie den Wert des Tokens

**Wichtig**: Bewahren Sie dieses Token sicher auf, denn es gewährt Zugriff auf Ihre Hex-Projekte.
$$

$$section
### Include Categories and Status as Tags $(id="includeTags")

Aktivieren Sie diese Option, um Kategorien und Status von Hex-Projekten als Tags in OpenMetadata zu importieren.

Ist die Option aktiv, werden alle Kategorien und Status Ihrer Hex-Projekte automatisch in Tags in OpenMetadata umgewandelt. So können Sie Projekte besser organisieren und gezielter finden.

Standardwert ist `true`.
$$