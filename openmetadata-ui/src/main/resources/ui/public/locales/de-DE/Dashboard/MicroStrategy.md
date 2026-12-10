# MicroStrategy

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des MicroStrategy-Konnektors.

Weitere Informationen zum MicroStrategy-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/microstrategy" target="_blank">Dokumentation</a>.

Der Konnektor erfasst Dossiers. Report-Services-Dokumente, Dokumentvorlagen und Themes werden übersprungen und als herausgefiltert gemeldet. Die Lineage wird aus dem SQL von Intelligent Cubes gelesen; ein Datensatz, der ein auf einem Intelligent Cube aufgebauter Report ist, erhält die Lineage dieses Cubes. Ein Report auf Tabellen des Data Warehouse und ein Live Intelligent Cube haben keine Lineage: MicroStrategy schreibt ihr SQL nur, wenn sie das Data Warehouse abfragen. Für die Lineage auf Spaltenebene von schemabasierten Cubes muss der Benutzer Schemaobjekte lesen dürfen (Architect-Berechtigungen). Eine Metrik wird mit den Spalten derjenigen SQL-Spalte verknüpft, die nach ihrem Spaltenalias benannt ist, oder nach ihrem Namen, wenn kein Alias gesetzt ist, sonst über die Fakten und Metriken, aus denen ihre Definition aufgebaut ist; eine in einem Dossier abgeleitete Metrik hat keine Definition, der gefolgt werden kann.

## Verbindungsdaten

$$section
### Username $(id="username")

Benutzername für die Verbindung zu MicroStrategy, z. B. `user@organization.com`. Der Benutzer braucht Zugriff auf die betreffenden Dashboards und Diagramme in MicroStrategy, damit die Metadaten abgerufen werden können. Beim Anmeldemodus „Anonymous“ nicht nötig.
$$

$$section
### Password $(id="password")

Passwort des Benutzerkontos für die Verbindung zu MicroStrategy. Beim Anmeldemodus „Anonymous“ nicht nötig.
$$

$$section
### Host and Port $(id="hostPort")

Dieser Parameter gibt den Host der MicroStrategy-Instanz an. Geben Sie ihn als URI im Format http://hostname oder https://hostname an.

Zum Beispiel https://demo.microstrategy.com. Geben Sie hier nicht den Pfad zur Library an; diesen setzen Sie unter „Library Path“.
$$

$$section
### Library Path $(id="libraryPath")

Name der Web-App MicroStrategy Library auf dem Server. Standardwert ist `MicroStrategyLibrary`. Ändern Sie ihn nur, wenn die Library-App unter einem anderen Namen bereitgestellt ist, zum Beispiel `MicroStrategyLibrary2` für eine zweite Library-Bereitstellung. Der Konnektor ruft `<Host and Port>/<Library Path>/api` auf und bildet die Links zu den Dashboards aus `<Host and Port>/<Library Path>/app`.
$$

$$section
### Login Mode $(id="loginMode")

Anmeldemodus für die Verbindung zur REST-API von Microstrategy. Sie können sich mit einem der folgenden Authentifizierungsmodi anmelden: `Standard (1)`, `Anonymous (8)`, `LDAP (16)`. Standardwert ist `Standard (1)`.
Wenn Sie ein Demokonto für Microstrategy verwenden, müssen Sie sich mit dem loginMode `8` authentifizieren.
$$

$$section
### Verify SSL $(id="verifySSL")

SSL-Prüfung auf Clientseite. Verwenden Sie `validate` mit dem CA-Zertifikat unter „SSL Config“ für einen Server hinter einer internen Zertifizierungsstelle, oder `ignore` für ein selbstsigniertes Zertifikat.
$$

$$section
### SSL Config $(id="sslConfig")

SSL-Konfiguration des Clients. Geben Sie das CA-Zertifikat an, mit dem das Serverzertifikat von MicroStrategy signiert wurde.
$$
