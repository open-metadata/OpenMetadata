# Sigma

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Sigma-Konnektors.

## Requirements

OpenMetadata nutzt die REST API von Sigma. Mehr dazu finden Sie in der <a href="https://help.sigmacomputing.com/reference/get-started-sigma-api#about-the-api" target="_blank">Einführung in die Sigma API</a>. Um <a href="https://help.sigmacomputing.com/reference/generate-client-credentials#user-requirements" target="_blank">API-Client-Anmeldedaten zu erzeugen</a>, muss Ihnen der Kontotyp „Admin“ zugewiesen sein.

Weitere Informationen zum Sigma-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/dashboard/sigma" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Host Port $(id="hostPort")

Der Parameter „hostPort“ gibt Host und Port der API-Request-URL von Sigma an. Geben Sie ihn als Zeichenkette im Format `https://aws-api.sigmacomputing.com` an. Die API-Request-URL von Sigma hängt von der Sigma-Cloud ab. Wie Sie Ihre API-URL ermitteln, steht in der Dokumentation <a href="https://help.sigmacomputing.com/reference/get-started-sigma-api#identify-your-api-request-url" target="_blank">hier</a>.
$$

$$section
### Client Id $(id="clientId")

Client-ID und Client-Geheimnis erhalten Sie so:
- Öffnen Sie Ihre Sigma-Startseite.
- Klicken Sie links unten auf „Administration“.
- Klicken Sie links auf „Developer Access“.
- Um eine neue Client-ID und ein neues Client-Geheimnis zu erzeugen, klicken Sie links oben auf `Create New`.
- Geben Sie die verlangten Angaben ein und klicken Sie auf `Create`.
- Kopieren Sie das erzeugte Zugriffstoken und das Passwort.

Ausführliche Informationen finden Sie <a href="https://help.sigmacomputing.com/reference/generate-client-credentials#generate-api-client-credentials" target="_blank">hier</a>.
$$

$$section
### Client Secret $(id="clientSecret")

Kopieren Sie das Passwort des Zugriffstokens aus dem Schritt oben, in dem das neue Token erzeugt wird.

Ausführliche Informationen finden Sie <a href="https://help.sigmacomputing.com/reference/generate-client-credentials#generate-api-client-credentials" target="_blank">hier</a>.
$$

$$section
### Api Version $(id="apiVersion")

Version der Sigma REST API, standardmäßig `v2`.

Welche Version der Sigma REST API Sie haben, erfahren Sie <a href="https://help.sigmacomputing.com/reference/get-started-sigma-api#identify-your-api-request-url" target="_blank">hier</a> im Abschnitt `Token URL`.
$$

$$section
### List All Assets $(id="listAllAssets")

Die API von Sigma listet die Workbooks und Datenmodelle auf, auf die der Eigentümer der Client-Anmeldedaten zugreifen kann: die in seinem Ordner **My Documents** und die mit ihm geteilten, direkt oder über einen Ordner oder Arbeitsbereich. Workbooks, die niemand mit diesem Benutzer geteilt hat, werden nicht erfasst.

Schalten Sie diese Option ein, um stattdessen alle Workbooks und Datenmodelle der Organisation zu erfassen. Der Konnektor ergänzt dann bei der Auflistung von Workbooks und Datenmodellen den Sigma-Parameter `skipPermissionCheck=true` und bei der Auflistung von Workbooks `excludeExplorations=true`. Sigma beschreibt `skipPermissionCheck` als <a href="https://help.sigmacomputing.com/reference/list-workbooks" target="_blank">„Only available to Sigma admins“</a>, der Eigentümer der Anmeldedaten braucht also den Kontotyp **Admin**. `excludeExplorations` lässt eigene Ansichten weg, also die privaten Ansichten einzelner Benutzer auf ein Workbook, sodass sie nie erfasst werden. Der Verbindungstest nutzt dieselbe Auflistung und zeigt deshalb, was Sigma für Ihre Anmeldedaten zurückgibt.

Ein Workbook, das so aufgelistet wird, das der Benutzer aber trotzdem nicht öffnen kann, wird übersprungen, wenn seine Details nicht lesbar sind. Sind nur seine Seiten nicht lesbar, wird sein Dashboard ohne Diagramme und Datenmodelle angelegt. Wenn Sie keine Admin-Anmeldedaten verwenden können, teilen Sie stattdessen jeden Arbeitsbereich mit dem Benutzer, dem die Anmeldedaten gehören.
$$

## Zertifizierungsabzeichen

Ist **Include Tags** eingeschaltet, wird das Zertifizierungsabzeichen eines Workbooks („Endorsed“, „Warning“ oder „Deprecated“) seinem Dashboard als Tag in der Klassifizierung `SigmaBadge` hinzugefügt.

## Projekte

**Project Filter Pattern** wählt Workbooks und eigenständige Datenmodelle in beiden Auflistungsarten nach Arbeitsbereich aus. Fügen Sie zum Beispiel `^Accounting$` unter **Includes** hinzu, um die Assets aus dem Arbeitsbereich „Accounting“ und seinen Ordnern zu erfassen. Ein Ordner namens „Accounting“ in einem anderen Arbeitsbereich passt nicht. Der Konnektor liest den Arbeitsbereich aus dem ersten Teil des Sigma-Pfads. Assets ohne Pfad werden übersprungen, wenn ein Muster aktiv ist.

## Datenmodelle

Ist **Include Data Models** eingeschaltet, wird jedes Sigma-Datenmodell als ein Datenmodell erfasst, mit einer Tabellenspalte pro Element des Datenmodells, die die Spalten dieses Elements enthält. **Data Model Filter Pattern** wird mit dem Namen des Sigma-Datenmodells abgeglichen. Ein Workbook-Element, das ein Sigma-Datenmodell liest, erhält von diesem eine Lineage. Eine Spalte, die aus einer Formel berechnet wird, zeigt diese Formel in ihrer Beschreibung, wenn sie keine hat. Schalten Sie **Override Metadata** ein, um sie zu aktualisieren.

Ein Sigma-Datenmodell erhält außerdem eine Lineage von den Warehouse-Tabellen und den anderen Sigma-Datenmodellen, die seine Elemente lesen. Seine Tabellen werden so gesucht, wie unter **Lineage** beschrieben.

## Benutzerdefinierte Eigenschaften

Ist **Include Custom Properties** eingeschaltet, erhält das Dashboard jedes Workbooks die benutzerdefinierte Eigenschaft `latestVersion`: die zuletzt veröffentlichte Version des Workbooks in Sigma. Die Eigenschaft wird jedem Dashboard in OpenMetadata hinzugefügt und bleibt unverändert, wenn es schon eine Eigenschaft dieses Namens mit einem anderen Typ gibt.

## Lineage

Der Sigma-Konnektor ermittelt die Lineage, indem er die SQL-Abfragen der Workbooks auswertet und daraus die Quelltabellen bestimmt. Sind keine SQL-Abfragen verfügbar, greift er auf die Lineage-API von Sigma zurück, um die Lineage aus den Metadaten zu holen.

Quelltabellen werden in den Datenbankdiensten gesucht, die unter **Database Service Prefixes** stehen, oder in allen Datenbankdiensten, wenn das Feld leer ist. Eine Tabelle wird nur verknüpft, wenn über alle durchsuchten Dienste genau eine Tabelle passt. Eine Tabelle, auf die mehrere passen, zum Beispiel dasselbe Schema und dieselbe Tabelle in zwei Diensten, bleibt ohne Lineage. Tragen Sie unter **Database Service Prefixes** die Dienste ein, aus denen Sigma liest, um solche Tabellen eindeutig zuzuordnen. Findet der Sigma-Pfad einer Tabelle keine eindeutige Tabelle, fragt der Konnektor Sigma zusätzlich nach dem Verbindungspfad der Tabelle (Datenbank, Schema und Tabelle) und versucht es damit. Ohne SQL erhält eine berechnete Spalte die Quellspalten, die ihre Formel liest: `Total` aus `[Cost] + [MRP]` erhält die Quellen von `Cost` und `MRP`, und `[ORDERS/Amount] * 2` erhält `AMOUNT` aus der Tabelle oder dem Element namens `ORDERS`, das das Element liest. Werden die Formeln des Workbooks gelesen, wird eine berechnete Spalte nie nur deshalb mit einer Warehouse-Spalte verknüpft, weil sie denselben Namen trägt. Eine Spalte, deren Formel sich nicht zurückverfolgen lässt, erhält deshalb keine Spalten-Lineage.
