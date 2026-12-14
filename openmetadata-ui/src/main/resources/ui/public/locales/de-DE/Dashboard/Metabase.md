# Metabase

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Metabase-Konnektors.

## Requirements

Die Metadaten werden über die <a href="https://www.metabase.com/docs/latest/api-documentation" target="_blank">Metabase API</a> ausgelesen.

Weitere Informationen zum Metabase-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/metabase" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Username $(id="username")

Benutzername für die Verbindung zu Metabase, z. B. `user@organization.com`. Der Benutzer braucht Zugriff auf die betreffenden Dashboards und Diagramme in Metabase, damit die Metadaten abgerufen werden können.
$$

$$section
### Password $(id="password")

Passwort des Benutzerkontos für die Verbindung zu Metabase.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Metabase-Instanz an. Geben Sie ihn als URI im Format `http://hostname:port` oder `https://hostname:port` an. 

Zum Beispiel `https://org.metabase.com:3000`.
$$

$$section
### Database Service Prefixes $(id="dbServicePrefixes")

Beim Verarbeiten von Dashboards und Diagrammen lässt sich auslesen, welche Tabellen für sie verwendet werden.

Um die Lineage zwischen den Quellen eines Dashboards und ihren Ursprungstabellen herzustellen, muss bekannt sein, wo diese Tabellen zu suchen sind.

Liste von Pfadpräfixen der Dienste für die Lineage-Zuordnung. Unterstützte Formate: 
**DBServiceName**
$$
