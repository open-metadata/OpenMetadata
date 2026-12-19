# Microsoft Fabric Pipeline

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Microsoft-Fabric-Pipeline-Konnektors. Der Konnektor unterstützt Pipelines aus Microsoft Fabric Data Factory.

## Requirements

### Dienstprinzipal (Anwendung) einrichten

OpenMetadata verbindet sich mit Microsoft Fabric über die Authentifizierung per Dienstprinzipal. So richten Sie die Authentifizierung ein:

1. **Azure-AD-Anwendung registrieren:**
   - Melden Sie sich beim <a href="https://portal.azure.com" target="_blank">Azure Portal</a> an
   - Öffnen Sie `Azure Active Directory` > `App registrations` > `New registration`
   - Geben Sie einen Namen für Ihre Anwendung an (z. B. "OpenMetadata-Fabric-Connector")
   - Klicken Sie auf `Register`
   - Kopieren Sie die `Application (client) ID` und die `Directory (tenant) ID` für später

2. **Client Secret erstellen:**
   - Öffnen Sie in Ihrer registrierten App `Certificates & secrets`
   - Klicken Sie auf `New client secret`
   - Geben Sie eine Beschreibung an (z. B. "OpenMetadata Secret") und wählen Sie die Gültigkeitsdauer
   - Klicken Sie auf `Add` und kopieren Sie den **Wert** des Secrets (nicht die Secret-ID)
   - **Wichtig:** Speichern Sie diesen Wert sofort, er wird nicht noch einmal angezeigt

3. **Berechtigungen für den Fabric-Arbeitsbereich vergeben:**
   - Öffnen Sie Ihren Fabric-Arbeitsbereich in <a href="https://app.fabric.microsoft.com" target="_blank">Microsoft Fabric</a>
   - Öffnen Sie `Workspace settings` > `Manage access`
   - Klicken Sie auf `Add people or groups`
   - Suchen Sie nach dem Namen Ihrer registrierten Anwendung
   - Weisen Sie die passende Rolle zu:
     - **Admin** - Vollzugriff einschließlich der Details zu Pipeline-Ausführungen
     - **Member** - Lese- und Schreibzugriff
     - **Contributor** - Lesezugriff (Minimum für die Extraktion der Metadaten)
     - **Viewer** - Nur-Lese-Zugriff

4. **Zugriff auf die Fabric API aktivieren:**
   - Die Anwendung braucht Zugriff auf den Scope der Fabric API: `https://api.fabric.microsoft.com/.default`
   - OpenMetadata fordert ihn bei der Authentifizierung automatisch an
   - In Azure AD müssen keine weiteren API-Berechtigungen konfiguriert werden

### Berechtigungen im Arbeitsbereich

Der Dienstprinzipal braucht im Arbeitsbereich mindestens die Rolle **Contributor**, um:
- alle Datenpipelines im Arbeitsbereich aufzulisten
- Pipeline-Definitionen und die Konfiguration der Aufgaben (Aktivitäten) zu lesen
- auf den Ausführungsverlauf und die Details der Pipeline-Ausführungen zuzugreifen
- Ausführungsdaten und Zeiten einzelner Aktivitäten bzw. Aufgaben abzurufen

### Was extrahiert wird

OpenMetadata extrahiert aus Pipelines in Microsoft Fabric die folgenden Informationen:

**Pipeline-Metadaten:**
- Name und Beschreibung der Pipeline
- Aufgaben bzw. Aktivitäten der Pipeline und ihre Konfiguration
- Abhängigkeiten zwischen Aufgaben und Ausführungsablauf
- Quell-URL der Pipeline in der Fabric-Oberfläche

**Ausführungsverlauf:**
- Status der Pipeline-Ausführung (Completed, Failed, InProgress usw.)
- Start- und Endzeit der Pipeline-Ausführung
- Ausführungsdetails einzelner Aufgaben bzw. Aktivitäten
- Zeiten und Dauer auf Ebene der Aufgaben
- Status jeder Aufgabe pro Ausführung
- Fehlerursachen und Fehlerdetails

$$note
OpenMetadata ruft jetzt die tatsächlichen **Ausführungsdetails auf Ebene der Aufgaben** über die Microsoft Fabric API ab und liefert so genaue Zeiten und Status für jede Aktivität Ihrer Pipeline-Ausführungen. Das ist eine deutliche Verbesserung gegenüber dem Ableiten des Aufgabenstatus aus Informationen auf Ebene der Pipeline.
$$

Weitere Informationen zum Microsoft-Fabric-Pipeline-Konnektor finden Sie in der <a href="https://docs.getcollate.io/connectors/pipeline/microsoftfabricpipeline" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Workspace ID $(id="workspaceId")
Die ID des Microsoft-Fabric-Arbeitsbereichs, in dem Ihre Pipelines liegen.

So finden Sie die ID Ihres Arbeitsbereichs:
1. Öffnen Sie Ihren Arbeitsbereich in <a href="https://app.fabric.microsoft.com" target="_blank">Microsoft Fabric</a>
2. Sehen Sie sich die URL an, sie hat das Format `https://app.fabric.microsoft.com/groups/<workspace-id>/...`
3. Kopieren Sie die GUID, die auf `/groups/` folgt
$$

$$section
### Client ID $(id="clientId")
Application (Client) ID der Anwendung in Azure Active Directory.

So erhalten Sie sie:
1. Melden Sie sich beim <a href="https://portal.azure.com" target="_blank">Azure Portal</a> an
2. Öffnen Sie `Azure Active Directory` > `App registrations`
3. Wählen Sie Ihre registrierte Anwendung aus
4. Kopieren Sie auf der Seite „Overview“ die `Application (client) ID`
$$

$$section
### Client Secret $(id="clientSecret")
Client Secret der Anwendung in Azure Active Directory.

So erhalten Sie es:
1. Öffnen Sie in Ihrer registrierten App `Certificates & secrets`
2. Klicken Sie auf `New client secret`
3. Kopieren Sie den **Value** (nicht die Secret ID)
4. **Wichtig:** Dieser Wert wird nur einmal angezeigt, speichern Sie ihn sofort
$$

$$section
### Tenant ID $(id="tenantId")
Tenant ID in Azure Active Directory.

So erhalten Sie sie:
1. Melden Sie sich beim <a href="https://portal.azure.com" target="_blank">Azure Portal</a> an
2. Öffnen Sie `Azure Active Directory` > `App registrations`
3. Wählen Sie Ihre registrierte Anwendung aus
4. Kopieren Sie auf der Seite „Overview“ die `Directory (tenant) ID`
$$

$$section
### Authority URI $(id="authorityUri")
Authority-URI von Azure Active Directory. Standardwert ist `https://login.microsoftonline.com/`

Sie können den Standardwert beibehalten, außer Sie verwenden eine souveräne Cloud:
- **Azure Global:** `https://login.microsoftonline.com/` (Standard)
- **Azure Government:** `https://login.microsoftonline.us/`
- **Azure China:** `https://login.chinacloudapi.cn/`
- **Azure Germany:** `https://login.microsoftonline.de/`
$$

$$section
### API Endpoint $(id="apiEndpoint")
Basis-URL der REST API von Microsoft Fabric. Standardwert ist `https://api.fabric.microsoft.com`

Ändern Sie ihn nur für einen Arbeitsbereich mit privatem Link auf Arbeitsbereichsebene. Die [Dokumentation von Microsoft](https://learn.microsoft.com/en-us/fabric/security/security-workspace-level-private-links-overview) nennt das Format des Arbeitsbereich-Hosts und ein Beispiel.
$$

$$section
### Pipeline Filter Pattern $(id="pipelineFilterPattern")
Regulärer Ausdruck, um nur Pipelines einzuschließen oder auszuschließen, die dem Muster entsprechen.

Beispiele:
- Nur Produktions-Pipelines einschließen: `^prod_.*`
- Test-Pipelines ausschließen: `^(?!test_).*`
- Bestimmte Pipelines einschließen: `^(sales_pipeline|marketing_etl)$`
$$

## Ausführungsdetails auf Ebene der Aufgaben

$$note
**Neue Funktion:** OpenMetadata erfasst jetzt Ausführungsdaten einzelner Aufgaben bzw. Aktivitäten!

Für jede Pipeline-Ausführung ruft OpenMetadata ab:
- **Aufgabenname** - Name der Aktivität (z. B. "Wait_Start", "Copy_Data")
- **Aufgabentyp** - Typ der Aktivität (Wait, Copy, SetVariable, Notebook usw.)
- **Aufgabenstatus** - tatsächlicher Ausführungsstatus (Succeeded, Failed, Skipped)
- **Startzeit** - genauer Zeitstempel des Starts der Aufgabe
- **Endzeit** - genauer Zeitstempel des Endes der Aufgabe
- **Dauer** - genaue Ausführungsdauer der Aufgabe in Millisekunden
- **Ein-/Ausgabe** - Eingabeparameter und Ausgabewerte der Aufgabe
- **Fehlerdetails** - Fehlerursachen und Fehlermeldungen fehlgeschlagener Aufgaben

Damit ist der Ausführungsverlauf Ihrer Pipelines bis auf die Ebene der Aufgaben vollständig nachvollziehbar!
$$

## Unterstützte Pipeline-Aktivitäten

Der Konnektor extrahiert Metadaten für alle Aktivitäten von Microsoft Fabric Data Factory, darunter:

**Datenverschiebung:**
- Copy Data
- Lakehouse
- Warehouse
- Notebook

**Datentransformation:**
- Data Flow
- Stored Procedure
- Script

**Ablaufsteuerung:**
- If Condition
- Switch
- For Each
- Until
- Wait
- Set Variable
- Append Variable
- Invoke Pipeline

**Externe Dienste:**
- Web Activity
- Azure Function
- Databricks

## Fehlerbehebung

### Häufige Probleme

**1. Authentifizierung fehlgeschlagen:**
- Prüfen Sie, ob Client ID, Client Secret und Tenant ID stimmen
- Stellen Sie sicher, dass das Client Secret nicht abgelaufen ist
- Prüfen Sie, ob die Anwendung die nötigen Berechtigungen im Arbeitsbereich hat

**2. Keine Pipelines gefunden:**
- Prüfen Sie, ob die Workspace ID stimmt
- Stellen Sie sicher, dass der Dienstprinzipal mindestens die Rolle Contributor hat
- Prüfen Sie, ob das Filtermuster für Pipelines nicht alle Pipelines ausschließt

**3. Fehlende Ausführungsdetails zu Aufgaben:**
- Bei älteren Pipeline-Ausführungen ist das normal, wenn Aufgaben inzwischen entfernt oder umbenannt wurden
- Ausführungsdetails gibt es nur für Aufgaben, die in der aktuellen Pipeline-Definition existieren
- Prüfen Sie die Logs der Erfassung auf API-Fehler

**4. Zugriff auf den Arbeitsbereich verweigert:**
- Geben Sie dem Dienstprinzipal Zugriff auf den Arbeitsbereich
- Stellen Sie sicher, dass die Anwendung die passende Rolle hat (mindestens Contributor)

### Hilfe erhalten

Wenn Probleme auftreten:
1. Lesen Sie die <a href="https://docs.getcollate.io/connectors/pipeline/microsoftfabricpipeline" target="_blank">vollständige Dokumentation</a>
2. Suchen Sie in den Logs der Erfassung nach genauen Fehlermeldungen
3. Prüfen Sie, ob alle Voraussetzungen erfüllt sind
4. Melden Sie Probleme auf <a href="https://github.com/open-metadata/OpenMetadata/issues" target="_blank">GitHub</a>
