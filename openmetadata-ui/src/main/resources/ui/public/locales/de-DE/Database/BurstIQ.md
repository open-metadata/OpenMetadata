# BurstIQ
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des BurstIQ-Konnektors.

## Requirements

Um Metadaten aus BurstIQ LifeGraph zu extrahieren, muss der Benutzer der Verbindung berechtigt sein, alle Metadaten in BurstIQ LifeGraph zu lesen.

Weitere Informationen zum BurstIQ-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/burstiq" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Username $(id="username")
Benutzername für die Verbindung zu BurstIQ. Der Benutzer sollte berechtigt sein, alle Metadaten in BurstIQ LifeGraph zu lesen.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu BurstIQ.
$$

$$section
### Realm Name $(id="realmName")
Name des Keycloak-Realms von BurstIQ (z. B. 'ems' aus https://auth.burstiq.com/realms/ems).
$$

$$section
### BurstIQ SDZ Name $(id="biqSdzName")
Name der Secure Data Zone (SDZ) von BurstIQ für API-Anfragen.
$$

$$section
### BurstIQ Customer Name $(id="biqCustomerName")
Kundenname bei BurstIQ für API-Anfragen.
$$

$$section
### BurstIQ System Wallet ID $(id="biqSystemWalletId")
ID der System Wallet von BurstIQ, gesendet im Header `biq_system_wallet_id`. Erforderlich für den Datenzugriff des Profilers.
$$

