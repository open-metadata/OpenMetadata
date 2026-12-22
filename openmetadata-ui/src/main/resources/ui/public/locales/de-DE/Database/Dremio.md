# Dremio

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Dremio-Konnektors.

## Requirements

Der Dremio-Konnektor unterstützt beide Varianten:
- **Dremio Cloud (SaaS)**: vollständig verwaltete Cloud-Plattform
- **Dremio Software**: selbst gehostet, on-premises oder in Ihrer eigenen Cloud-Infrastruktur

$$note
Der Konnektor liest Dremio über die REST API, unter derselben URL wie die Oberfläche von Dremio: Ein weiterer Port ist nicht nötig. Stellen Sie sicher, dass Ihre Anmeldedaten die nötigen Berechtigungen für den Zugriff auf die Metadaten haben.
$$

### Verwendung und Lineage

Um Lineage- und Verwendungsdaten aus Dremio zu extrahieren, fragen wir den Jobverlauf aus den Systemtabellen ab:
- **Dremio Cloud**: Tabelle `sys.project.history.jobs`
- **Dremio Software**: Tabelle `sys.jobs_recent`

$$note
Der Zugriff auf den Abfrageverlauf ist optional. Hat der Benutzer keine Berechtigung für den Jobverlauf, funktioniert die Extraktion der Metadaten trotzdem, aber Verwendungs- und Lineage-Daten stehen nicht zur Verfügung.
$$

Weitere Informationen zum Dremio-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/dremio" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Authentication Type $(id="authType")

Wählen Sie je nach Ihrer Dremio-Bereitstellung eine von zwei Authentifizierungsmethoden:
- **Dremio Cloud**: für SaaS-Bereitstellungen mit Personal Access Token (PAT)
- **Dremio Software**: für selbst gehostete Bereitstellungen mit Benutzername und Passwort

$$

## Dremio Cloud Authentication

$$section
### Cloud Region $(id="region")

Region von Dremio Cloud, in der Ihre Organisation gehostet wird:
- **US**: Region Vereinigte Staaten (api.dremio.cloud)
- **EU**: Region Europa (api.eu.dremio.cloud)

Wählen Sie die Region, die zum Standort Ihrer Organisation in Dremio Cloud passt.
$$

$$section
### Personal Access Token (PAT) $(id="personalAccessToken")

Personal Access Token für die Authentifizierung bei Dremio Cloud.

**So erzeugen Sie ein PAT:**
1. Melden Sie sich bei Ihrem Konto in Dremio Cloud an
2. Öffnen Sie **Settings** → **Personal Access Tokens**
3. Klicken Sie auf **Add Token**
4. Geben Sie eine Beschreibung ein (z. B. „OpenMetadata Integration“)
5. Legen Sie einen Ablaufzeitraum fest
6. Klicken Sie auf **Create**
7. Kopieren Sie das erzeugte Token (Sie können es später nicht mehr einsehen)

$$note
Bewahren Sie Ihr Personal Access Token sicher auf. Behandeln Sie es wie ein Passwort und geben Sie es nie öffentlich weiter.
$$

$$

$$section
### Project ID $(id="projectId")

Projekt-ID in Dremio Cloud (erforderlich).

**So finden Sie Ihre Projekt-ID:**
1. Melden Sie sich bei Ihrem Konto in Dremio Cloud an
2. Sehen Sie sich die URL im Browser an: `https://app.dremio.cloud/projects/{PROJECT_ID}/...`
3. Die Projekt-ID ist die alphanumerische Zeichenfolge nach `/projects/`
4. Alternativ öffnen Sie **Project Settings**, um Ihre Projekt-ID zu sehen

Beispiel: Lautet Ihre URL `https://app.dremio.cloud/projects/abc123-def456/datasets`, ist Ihre Projekt-ID `abc123-def456`
$$

## Dremio Software Authentication

$$section
### Host and Port $(id="hostPort")

URL Ihrer selbst gehosteten Instanz von Dremio Software, einschließlich Protokoll und Port.

**Format:** `protocol://hostname:port`

**Beispiele:**
- `http://localhost:9047` (lokale Entwicklung)
- `https://dremio.example.com:9047` (Produktion mit SSL)
- `http://dremio-server.internal:9047` (internes Netzwerk)

$$note
Der Standardport von Dremio Software ist **9047**. Läuft die OpenMetadata-Erfassung in Docker und Dremio auf localhost, verwenden Sie `http://host.docker.internal:9047`
$$

$$

$$section
### Username $(id="username")

Benutzername für die Authentifizierung bei Dremio Software.

Der Benutzer sollte die nötigen Berechtigungen haben, um:
- Katalog-Metadaten zu lesen (Sources, Spaces, Ordner)
- Informationen zu Datasets abzufragen
- auf Systemtabellen zuzugreifen (für Verwendung und Lineage, optional)

$$

$$section
### Password $(id="password")

Passwort für das Benutzerkonto in Dremio Software.
$$

$$section
### Verify SSL $(id="verifySSL")

Wie das Zertifikat von Dremio Software geprüft wird, wenn Host and Port eine `https`-URL ist:
- **no-ssl** (Standard): gegen die Zertifizierungsstellen geprüft, denen das System vertraut.
- **ignore**: nicht geprüft, für ein selbst signiertes Zertifikat.
- **validate**: gegen das CA-Zertifikat aus SSL Config geprüft.
$$

$$section
### SSL Config $(id="sslConfig")

Das CA-Zertifikat, mit dem das Zertifikat von Dremio Software signiert wurde. Es wird verwendet, wenn Verify SSL auf **validate** steht. Client-Zertifikate werden nicht verwendet.
$$

## Optionale Konfiguration

$$section
### Namespace $(id="database")

Optional: Beschränken Sie die Erfassung der Metadaten auf einen bestimmten Namespace (Source oder Space).

**Beispiele:**
- `Sales` (erfasst nur den Space „Sales“)
- `DataLake` (erfasst nur die Source „DataLake“)
- Leer lassen, um alle Namespaces zu erfassen

In Dremio gilt:
- **Sources** sind externe Datenquellen (S3, HDFS, Datenbanken)
- **Spaces** sind virtuelle Datasets und Ansichten, die in Dremio angelegt werden

$$

$$section
### Namespace Filter Pattern $(id="databaseFilterPattern")

Regex-Muster, um nur Namespaces (Sources/Spaces) ein- oder auszuschließen, die dem Muster entsprechen.

**Beispiele:**
- Nur Produktions-Sources einschließen: `^prod_.*`
- Test-Spaces ausschließen: `^(?!test_).*`
- Bestimmte Namespaces einschließen: `^(Sales|Marketing|Finance)$`

In OpenMetadata werden Namespaces aus Dremio als Datenbanken abgebildet.
$$

$$section
### Folder Filter Pattern $(id="schemaFilterPattern")

Regex-Muster, um nur Ordner ein- oder auszuschließen, die dem Muster entsprechen.

**Beispiele:**
- Nur Ordner mit „reports“ einschließen: `.*reports.*`
- Temporäre Ordner ausschließen: `^(?!tmp_).*`
- Bestimmte Pfade einschließen: `^(analytics|dashboards)$`

In OpenMetadata werden Ordner innerhalb von Namespaces als Schemata abgebildet.
$$

$$section
### Table Filter Pattern $(id="tableFilterPattern")

Regex-Muster, um nur Tabellen/Ansichten ein- oder auszuschließen, die dem Muster entsprechen.

**Beispiele:**
- Nur Tabellen einschließen, die mit „fact_“ beginnen: `^fact_.*`
- Temporäre Tabellen ausschließen: `^(?!temp_).*`
- Bestimmte Tabellen einschließen: `^(customers|orders|products)$`

$$

## Architektur von Dremio

Wer die Hierarchie von Dremio kennt, versteht die Extraktion der Metadaten besser:

```
Namespace (Source/Space)  →  Database in OpenMetadata
    └── Folder            →  Schema in OpenMetadata (`default` for datasets outside any folder)
        └── Dataset       →  Table in OpenMetadata
            └── Columns   →  Columns in OpenMetadata
```

**Beispiel für Dremio Cloud:**
- Namespace: `Sales` (Space)
  - Ordner: `Reports`
    - Dataset: `customer_summary` (Virtual Dataset/Ansicht)
  - Ordner: `Raw`
    - Dataset: `customers` (Promoted Dataset/Tabelle)

**Beispiel für Dremio Software:**
- Namespace: `S3_DataLake` (Source)
  - Ordner: `analytics`
    - Dataset: `events` (Physical Dataset)

## Häufige Probleme

$$note
**Authentifizierung fehlgeschlagen:**
- **Dremio Cloud**: Prüfen Sie, ob Ihr Personal Access Token gültig und nicht abgelaufen ist. Prüfen Sie, ob die Projekt-ID zu Ihrer URL passt.
- **Dremio Software**: Stellen Sie sicher, dass Benutzername und Passwort stimmen. Prüfen Sie, ob host:port vom OpenMetadata-Server aus erreichbar ist.

**Keine Metadaten gefunden:**
- Prüfen Sie, ob Ihr Benutzer berechtigt ist, Katalog-Metadaten zu lesen
- Prüfen Sie, ob die Filtermuster nicht alle Ihre Daten ausschließen
- Stellen Sie sicher, dass in Ihrer Dremio-Instanz Namespaces (Sources/Spaces) existieren

**Verwendung/Lineage funktioniert nicht:**
- Gewähren Sie Zugriff auf den Jobverlauf: `sys.project.history.jobs` in Dremio Cloud, `sys.jobs_recent` in Dremio Software
- Das ist optional; die Extraktion der Metadaten funktioniert auch ohne
$$

## Erforderliche Berechtigungen

### Dremio Cloud
- **Katalogzugriff**: Sources und Spaces anzeigen
- **Dataset-Lesezugriff**: Datasets und ihre Metadaten anzeigen
- **Abfrageverlauf** (optional): Zugriff auf `sys.project.history.jobs` für Verwendung/Lineage

### Dremio Software
- **Katalogzugriff**: Sources und Spaces anzeigen
- **Dataset-Lesezugriff**: Datasets und ihre Metadaten anzeigen
- **Systemtabellen** (optional): Zugriff auf `sys.jobs_recent` für Verwendung/Lineage

Weitere Informationen zu den Berechtigungen in Dremio finden Sie in der <a href="https://docs.dremio.com/cloud/security/rbac/" target="_blank">Dremio-Dokumentation zu RBAC</a>.
