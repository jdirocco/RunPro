# Configurare il Galaxy Watch 5 Pro per sviluppare e provare RunPro

Guida per il proprietario, in italiano. La versione per gli agenti (in inglese) è `docs/WATCH_SETUP.md`
(issue #6). I nomi dei menu possono cambiare leggermente con la versione di One UI Watch: se una voce
non c'è esattamente con questo nome, cerca quella più simile nello stesso menu.

## 0. Cosa serve

- Il Mac con l'Android SDK in `~/Library/Android/sdk` (c'è già). `adb` è in
  `~/Library/Android/sdk/platform-tools/adb`. Per averlo nel terminale:

  ```bash
  export PATH="$HOME/Library/Android/sdk/platform-tools:$PATH"
  ```

  (oppure aggiungi la riga a `~/.zshrc`).
- Orologio e Mac sulla **stessa rete Wi-Fi**. Le reti "ospiti" o aziendali con isolamento dei client non
  funzionano: in quel caso usa l'hotspot del telefono o la rete di casa.
- Orologio carico almeno al 50 %: il Wi-Fi consuma batteria.

## 1. Attivare le Opzioni sviluppatore

1. Sull'orologio: **Impostazioni → Info sull'orologio → Informazioni software**.
2. Tocca **Versione software** 5–7 volte, finché compare "Modalità sviluppatore attivata".
3. Torna in **Impostazioni**: in fondo c'è ora **Opzioni sviluppatore**.

## 2. Attivare il debug

In **Impostazioni → Opzioni sviluppatore**:

1. Attiva **Debug ADB**.
2. Attiva **Debug wireless** (in alcune versioni "Debug tramite Wi-Fi") e conferma.
3. Consigliato durante lo sviluppo: **Rimani attivo** (lo schermo non si spegne mentre è in carica).

## 3. Tenere acceso il Wi-Fi dell'orologio

Quando è collegato al telefono via Bluetooth, il Galaxy Watch spegne il Wi-Fi per risparmiare batteria.

1. **Impostazioni → Connessioni → Wi-Fi**: attivalo e collegati alla stessa rete del Mac.
2. Se c'è l'opzione, scegli **Sempre attivo** invece di "Automatico".
3. Se il Wi-Fi si spegne lo stesso, disattiva per un momento il Bluetooth del telefono durante
   l'abbinamento.

## 4. Abbinare il Mac all'orologio (una volta sola)

1. Sull'orologio: **Opzioni sviluppatore → Debug wireless → Associa nuovo dispositivo**.
   Compaiono un **codice di 6 cifre** e un indirizzo **IP:porta di associazione** (es. `192.168.1.42:37145`).
2. Sul Mac:

   ```bash
   adb pair 192.168.1.42:37145
   ```

   e inserisci il codice di 6 cifre. Deve rispondere `Successfully paired`.

In alternativa, da Android Studio: **Device Manager → Pair Devices Using Wi-Fi → Pair using pairing code**.

## 5. Collegarsi (ogni sessione di lavoro)

1. Sull'orologio, nella schermata **Debug wireless** (non quella di associazione), leggi
   **Indirizzo IP e porta** (es. `192.168.1.42:41567`). Questa porta è **diversa** da quella di
   associazione e cambia ogni volta che il debug wireless si riattiva.
2. Sul Mac:

   ```bash
   adb connect 192.168.1.42:41567
   ```

   ```bash
   adb devices
   ```

   L'orologio deve comparire come `device`. Se compare `unauthorized`, accetta la richiesta sull'orologio
   (spunta "Consenti sempre da questo computer").

## 6. Installare RunPro

Dalla cartella del progetto `/Users/juridirocco/development/RunPro`:

```bash
./rp install
```

Compila `:wear` e lo installa sull'orologio collegato. Controlla prima che il dispositivo sia autorizzato e che sia
davvero un orologio Wear OS.

Se hai anche un telefono collegato con adb, indica l'orologio (come argomento o con `ANDROID_SERIAL`):

```bash
./rp install 192.168.1.42:41567
```

`./rp install` installa la build **fieldtest** (ADR 0044): ottimizzata con R8 (circa 5 MB invece di
54 MB) e non di debug, quindi più leggera e con consumi di batteria realistici. È firmata con la stessa
chiave della build di debug: le due si sostituiscono a vicenda senza disinstallare e senza perdere dati.
`./rp install --debug` installa la build di debug; serve solo per i test che copiano file con
`adb ... run-as com.runpro.wear` (flussi IMU, workout di prova copiati con adb), che una build non di
debug rifiuta. Log dei sensori e tracce di debug arrivano comunque al Mac con **Impostazioni →
Diagnostica → Esporta log**.

Prima della compilazione e di nuovo subito prima dell'installazione, `./rp install` controlla se
`files/journals` contiene file (con `run-as`, nelle build di debug) oppure se `RecordingService` è in
primo piano (con `dumpsys activity services`). In tal caso si ferma, mostra gli id delle corse disponibili
e chiede di fermare o salvare prima la corsa (**stop or save the run first**). Anche i journal di corse
già salvate, in attesa di sincronizzazione con il telefono, bloccano il controllo. Alla prima installazione
il pacchetto o la cartella possono mancare; con una build non di debug resta il controllo del servizio.
Gli altri errori di lettura interrompono l'installazione.

Per saltare deliberatamente il controllo usa `./rp install --force` oppure
`./rp install 192.168.1.42:41567 --force`: l'aggiornamento può terminare una registrazione attiva.
La selezione dell'orologio e i controlli di compilazione restano obbligatori. Non avviare una corsa
finché il comando non è terminato: il controllo finale e la sostituzione del pacchetto sono operazioni
separate. Dopo `Success` viene stampato `lastUpdateTime` del pacchetto installato (oppure un messaggio
se la data non è disponibile), così sai quando la nuova build è pronta per il test.

RunPro compare nell'elenco app dell'orologio.

### App RunPro sul telefono (sincronizzazione delle corse)

Aprendo RunPro sul telefono trovi **Corse** (cronologia e Strava), **Allenamenti** (editor, libreria e invio
all’orologio) e **Orologio** (scelta del tema scuro/chiaro del telefono). Il tema scuro è predefinito.
In **Orologio → Schermate dati** puoi configurare le pagine dell’orologio dal telefono. Alla prima
apertura, apri RunPro anche sull’orologio e premi **Sincronizza**: il telefono attende le impostazioni
esistenti prima di abilitare le modifiche, senza sostituirle con quelle predefinite.

Le corse finite passano dall'orologio al telefono tramite il Data Layer di Wear OS. Funziona solo se le due app
hanno lo stesso id (`com.runpro.wear`, anche quella del telefono) e sono firmate con la stessa chiave: installa
entrambe dallo stesso Mac (build debug) oppure entrambe da Play, mai una per tipo.

Con il telefono collegato via adb (solo lui, oppure indicato con `ANDROID_SERIAL`):

```bash
ANDROID_SERIAL=<seriale del telefono> ./gradlew :mobile:installDebug
```

Durante la corsa RunPro scrive un giornale in `files/journals/<id corsa>.journal`; alla fine lo sincronizza
su disco e lo chiude prima di inviarlo al telefono. In caso di errore di scrittura il file rimane per il recupero;
la corsa non viene considerata salvata correttamente.

**Recupero dopo un arresto (#199).** Se forzi l'arresto durante una corsa e riapri RunPro senza riavviare
l'orologio, la schermata fissa **Interrupted run** offre **Resume run** (riprendi la stessa corsa, ancora
in pausa se lo era) e **Save and finish** (salva fino all'ultimo istante rimasto nel giornale e invia
al telefono quando disponibile). Non avviare un'altra corsa prima di scegliere. Dopo un riavvio
dell'orologio, o per i vecchi giornali senza identificatore di avvio, scegli **Save and finish** oppure
**Discard** (con seconda conferma). Il salvataggio porta la corsa in **Cronologia** senza aggiungere
il tempo passato a orologio spento. Se il sistema
chiude soltanto il processo e riavvia il servizio nello stesso avvio dell'orologio, RunPro riprende
automaticamente. Un errore di recupero conserva il giornale e viene mostrato: riapri l'app per riprovare.
All'apertura RunPro controlla i giornali una sola volta per processo (#212): se il controllo dura più di
mezzo secondo compare soltanto **Checking saved runs…**, senza titolo; **Interrupted run** compare solo
se esiste davvero una corsa non terminata. Dopo una corsa fermata con Stop, riaccendere lo schermo
porta subito alla Home.
Il recupero di una corsa lunga può richiedere qualche minuto (#250): dopo la scelta la schermata spiega
l'attesa, mostra un anello di avanzamento sul bordo e una stima approssimativa del tempo rimanente
(per esempio **40% · about 3 min left**). La prima stima dipende dalla dimensione del giornale; dopo
qualche secondo viene corretta con la velocità misurata sull'orologio.
Durante la scelta o il recupero, spegnere e riaccendere lo schermo conserva il collegamento al servizio
(#258). Il giornale viene letto una sola volta; il registro sensori riporta comparsa della schermata,
scelta, dimensione del file, attesa dell'utente, attesa in coda, durata del recupero e risultato.
Per F4 annota il tempo dal tocco di **Save and finish** al riepilogo: per una corsa di 4–5 minuti
ci si aspetta qualche secondo. Per **Discard** controlla anche la riga `deleted=true`; un'interruzione
o un errore di recupero devono lasciare il file intatto.
Le verifiche sull'orologio sono F3/F4 in `docs/FIELD_TESTING.md`; i test automatici non sono risultati
misurati sul dispositivo.

Sull'orologio una corsa resta salvata finché il telefono non conferma di averla ricevuta; se il telefono è lontano
la manda appena torna raggiungibile o quando riapri RunPro. La prova completa è la F8 in `docs/FIELD_TESTING.md`.

Per esportare automaticamente le corse ricevute in **Connessione Salute (Health Connect)** (sessione di corsa,
percorso GPS, battito, distanza, passi e giri; sola scrittura), apri **RunPro → Corse → Servizi e
sincronizzazione** sul telefono e tocca **Concedi i permessi Health Connect**, poi **Esporta le corse in
attesa**. Stato e permessi compaiono nello stesso pannello. Puoi anche concedere i permessi a RunPro da
**Impostazioni → Connessione Salute → Autorizzazioni app → RunPro**, oppure apri sul telefono la schermata dei
permessi con:

```bash
adb -s <seriale del telefono> shell am start -n com.runpro.wear/com.runpro.mobile.healthconnect.PermissionsRationaleActivity
```

I dettagli della verifica su telefono (inclusa la visibilità in Samsung Health) sono nella sezione *Health Connect check*
di `docs/FIELD_TESTING.md`.

Per caricare le corse su **Strava** serve una build del telefono con le credenziali Strava (build privata, solo
per te). Aggiungi al file `local.properties` (ignorato da git, nella cartella principale del progetto oppure in
`mobile/local.properties`), mai in un file versionato o in una issue:

```properties
strava.clientId=205420
strava.clientSecret=<da https://www.strava.com/settings/api>
strava.callbackHost=localhost
```

Reinstalla l'app del telefono e apri **RunPro → Corse → Servizi e sincronizzazione**: tocca **Collega Strava**
e autorizza il caricamento delle attività. Con **Carica automaticamente le nuove corse** attivo ogni corsa
ricevuta dall'orologio viene caricata come Corsa; altrimenti tocca **Carica le corse in attesa** (serve anche
per riprovare quelle fallite). Su ogni corsa caricata c'è **Apri su Strava**. La verifica completa è la
sezione *Strava check* di `docs/FIELD_TESTING.md`.

Nella scheda **Corse** le attività sono ordinate dalla più recente, con riepilogo e stato Strava / Health
Connect. Dalla scheda di una corsa puoi sincronizzare solo quella: **Carica su Strava** (o **Riprova il
caricamento su Strava**) ed **Esporta in Health Connect**. Toccando la corsa si aprono i dettagli, con totali
e tabella dei giri: **Scarica FIT** salva una copia in **Download/RunPro**, **Condividi FIT** apre il menu
Android per una singola corsa. Non servono permessi di archiviazione. **Seleziona** (o una pressione lunga su
una corsa) abilita la selezione multipla; **Elimina selezionate** chiede conferma e rimuove solo le copie FIT
sul telefono. Le attività già esportate, le copie scaricate e i file sull’orologio restano conservati. L’icona
**Aggiorna corse** rilegge l’elenco dopo una nuova sincronizzazione. La verifica è *Phone Runs tab check
(#222)* in `docs/FIELD_TESTING.md`.

I servizi di esportazione lavorano su code indipendenti: un caricamento lento o un limite di richieste
non impedisce di aggiornare l’elenco, aprire i dettagli o usare un altro servizio. I file FIT ricevuti
rimangono intatti; solo l’eliminazione esplicita dalla cronologia rimuove la copia sul telefono.

## 7. Impostazioni dell'orologio per correre con RunPro

Da fare una volta dopo la prima installazione, e da ricontrollare dopo ogni aggiornamento di One UI Watch.

**Permessi di RunPro.** Al primo avvio RunPro elenca i permessi che mancano: tocca **Consenti** e accettali.
Puoi anche cambiarli da **Impostazioni → App → RunPro → Autorizzazioni**:

| Permesso | Valore | Se manca |
|---|---|---|
| Posizione | Consenti durante l'uso dell'app (precisa) | Niente GPS: niente distanza e passo |
| Posizione, seconda richiesta | **Consenti sempre** | Se l'orologio chiude e riapre RunPro durante una corsa, il GPS non riparte |
| Sensori del corpo / Frequenza cardiaca | Consenti | Niente battito dal polso |
| Attività fisica | Consenti | Niente cadenza |
| Dispositivi nelle vicinanze (Bluetooth) | Consenti | Niente fascia cardio né footpod |
| Notifiche | Consenti | La corsa continua, ma Wear OS non può mostrare l'Ongoing Activity per mantenere la corsa in primo piano e l'orologio può tornare al quadrante |

La posizione "sempre" viene chiesta dopo le altre, con una schermata a parte. Se scegli **Non ora**,
RunPro lo richiede al prossimo avvio. Basta uno tra posizione, battito e attività fisica per avviare una corsa.

**Batteria: RunPro non deve mai essere sospesa.** È il problema più comune delle app di corsa sui Galaxy Watch.
RunPro controlla l'impostazione 1 e mostra il comando da eseguire finché manca. L'impostazione 2 non si
può leggere dall'app: RunPro te la ricorda finché non tocchi **Fatto, controllato**.

1. **Esclusione dall'ottimizzazione della batteria.** Sul Galaxy Watch (Wear OS 6) non c'è nessuna
   impostazione per farlo: la scheda **Impostazioni → App → RunPro** non ha la voce Batteria. Si fa una
   volta da adb, con l'orologio collegato (punto 5):

   ```bash
   adb shell dumpsys deviceidle whitelist +com.runpro.wear
   ```

   Controllo: `adb shell dumpsys deviceidle whitelist | grep runpro` deve stampare una riga. L'esclusione
   resta dopo `./rp install`; si perde solo disinstallando RunPro. Riapri RunPro: l'avviso sparisce.
2. Sul telefono, app **Galaxy Wearable → Impostazioni orologio → Batteria → Limiti utilizzo in background**
   (o "App in sospensione"): RunPro **non** deve essere nell'elenco delle app in sospensione o
   in sospensione profonda. Se sul telefono è installata anche l'app RunPro, controlla pure
   **Impostazioni → Assistenza dispositivo → Batteria → Limiti utilizzo in background** del telefono: Android
   può metterla da solo in **Applicazioni in sospensione** (successo nella prova di #10). Toglila
   (**⋮ → Rimuovi**) e aggiungila ad **Applicazioni mai in sospensione**.

**La Home.** Un cerchio diviso in quattro spicchi, senza scorrimento: **Allenamenti** (in alto),
**Sensori** (a destra), **Cronologia** (in basso) e **Impostazioni** (a sinistra), con **Corsa libera** al
centro. Finché manca qualche controllo iniziale (permessi come Notifiche, batteria, posizione in background) compare un pallino
giallo in alto che lo apre. Mentre una o più corse salvate stanno completando l'export FIT in background, in alto compare un indicatore non bloccante (**Salvataggio corsa in corso…**) che apre la **Cronologia** al tocco. Lo scorrimento orizzontale non fa più uscire dall'app: per tornare indietro
usa il tasto inferiore dell'orologio.

**Come si registra una corsa.** Tocca **Corsa libera** (oppure **Avvia** nell'anteprima di un allenamento,
vedi sotto): RunPro si prepara, cerca il GPS e il battito e mostra due icone
colorate (verde pronto, giallo in ricerca, rosso non disponibile) con sotto la parola, per esempio
**pronto** sotto il GPS appena il GPS dell'orologio o la posizione fusa hanno il segnale. Aspetta
il GPS pronto e tocca **Avvia** (puoi avviare anche prima: la distanza parte quando arriva il GPS) oppure
**Indietro** per rinunciare. Se durante la preparazione non tocchi **Avvia** entro 10 minuti, RunPro
rinuncia da solo: spegne GPS e notifica per non scaricare la batteria (una corsa avviata non viene mai
interrotta). Durante la corsa vedi tempo, distanza, passo e battito; uno swipe dal basso su qualsiasi
pagina (o un tocco sulla maniglia in basso) apre il cerchio dei comandi in quattro spicchi fissi:
**Pausa**/**Riprendi** in alto, **Stop** a destra, **Giro**/**Avanti** in basso (spento in pausa;
dopo il tocco il pannello si chiude e torni alla pagina dati da cui l'avevi aperto)
e **Disattiva avvisi** a sinistra. Al centro **Annulla** chiude soltanto il pannello e torna alla stessa
pagina: non ferma né elimina mai la corsa. Puoi chiuderlo anche con uno swipe verso il basso,
toccando la maniglia in alto o con Indietro. **Diagnostica** resta raggiungibile dal pulsante tondo a
destra della maniglia in alto. Il pulsante tondo a sinistra della maniglia (icona a sole) attiva o spegne
**Tieni schermo acceso** senza fermare la corsa e senza chiudere il pannello: acceso è colorato, spento è
grigio. La scelta vale subito, resta salvata in **Impostazioni** per le corse successive e non cambia
nulla della registrazione. Stop chiede conferma in un cerchio diviso a metà: **Continua a correre**
sopra, **Ferma e salva** sotto; la corsa si ferma solo con **Ferma e salva**. Alla fine il riepilogo mostra i totali e **Salvata**; se mostra
**Non salvata**, apri una issue **Field report**.

Dopo lo stop la domanda **Salvare questa corsa?** (**Salva** / **Scarta**) e il riepilogo **Corsa finita**
restano finché non tocchi **Fatto** o confermi **Scarta**, anche se lo schermo si spegne: con l'Always On
Display attivo il riepilogo resta visibile attenuato (Terminata, h:min, distanza, passo medio, battito
medio), e alzando il polso ritrovi la stessa scelta con gli stessi totali. Finché il riepilogo è aperto
l'icona di RunPro resta sul quadrante (**Terminata**) e impedisce all'orologio di tornare al quadrante dopo
20 secondi; serve il permesso **Notifiche**. Se non scegli nulla per
10 minuti RunPro chiude il riepilogo e torna al quadrante: la corsa resta salvata (non viene mai eliminata
senza la tua conferma) e va al telefono alla prossima apertura dell'app.

**Durante una corsa** RunPro mostra un'icona sul quadrante (Ongoing Activity) con il tempo che scorre:
toccala per tornare all'app. La notifica fissa esiste ma il Galaxy Watch non la mostra nel pannello
notifiche (scorrendo da sinistra): la mostra come quell'icona. Se l'icona sparisce a corsa in corso,
l'orologio ha chiuso RunPro: segnalalo con una issue **Field report**.

**Posizione**: **Impostazioni → Posizione** attiva. RunPro usa il GPS dell'orologio e, accanto, la posizione
"fusa" di Google Play services, che con il telefono collegato via Bluetooth trova il segnale anche vicino
ai palazzi, dove il GPS dell'orologio resta in ricerca. Le posizioni imprecise (Wi-Fi o rete cellulare, più
di 20 m di errore) vengono scartate, così stando fermi la distanza non cresce. Quando il GPS dell'orologio
ha il segnale, RunPro usa quello; ogni passaggio tra le due fonti è registrato nella corsa.

**Batteria e spazio durante la registrazione.** Anche in pausa, RunPro mostra un avviso quando la
batteria è al 15% o meno e quando restano meno di 50 MB (50.000.000 byte) liberi nella memoria dei
giornali. Gli avvisi spariscono se la risorsa torna sopra la soglia. Al 3% o meno, oppure a spazio
esaurito, la corsa si ferma automaticamente: il motore prova a salvare e chiudere il giornale prima
di spegnere l’allenamento e uscire dalla registrazione in primo piano. Il riepilogo spiega il motivo
e mostra **Salvata** solo se il salvataggio è riuscito; in caso contrario mostra **Non salvata** e
conserva il file per il recupero. La riserva di 1 MiB aiuta a completare il salvataggio a memoria piena,
ma non può risolvere un guasto della memoria.

Se tocchi **Avvia** con batteria al 3% o meno o senza spazio, resti nella preparazione con il motivo:
ricarica o libera spazio e riprova. Se appare **Non salvata** durante la preparazione (anche se non
si riesce ad allocare la riserva), torna **Indietro** e riprova dopo aver risolto il problema. La prova
controllata degli avvisi e dello stop automatico è F11 in `docs/FIELD_TESTING.md`.

**Fascia cardio e altri sensori Bluetooth.** Un sensore BLE accetta di solito **una sola connessione**:

1. La fascia **non** deve essere collegata al telefono, a Samsung Health o a Gear Tracker mentre corri
   con RunPro. In Samsung Health (orologio e telefono) scollega la fascia dagli **Accessori**.
2. Non abbinarla da **Impostazioni → Connessioni → Bluetooth** dell'orologio: la aggiungi da RunPro,
   che gestisce la connessione da sé. Se l'avevi abbinata lì, scegli **Dimentica**.
   In RunPro, dalla schermata iniziale tocca **Sensori → Associa fascia cardio** (o **Associa footpod**,
   o **Associa Stryd** per la potenza di corsa),
   indossa la fascia (si sveglia col contatto) e sceglila nell'elenco. Se l'orologio ha la finestra di
   sistema per i dispositivi associati la vedi lì, e l'associazione dà a RunPro anche il permesso di
   restare attiva in background; altrimenti, o se quella finestra si chiude subito (succede sul Galaxy
   Watch 5 Pro), RunPro cerca da sé per 15 secondi e mostra i sensori trovati: tocca la tua fascia. Serve
   il permesso **Dispositivi nelle vicinanze**. Si tiene una fascia e un solo sensore al piede (footpod
   oppure Stryd: per cambiarlo, prima **Dimentica** quello associato); da **Sensori** puoi anche
   **Rinomina**re un sensore, fare **Controlla batteria e segnale** (mostra batteria, segnale dBm ed
   eventuali avvisi se il sensore risulta collegato a un'altra app o abbinato nel Bluetooth dell'orologio)
   e aprire **Priorità fonti** per scegliere per ogni metrica (FC, cadenza, distanza, passo) se preferire
   il sensore esterno o l'orologio/GPS (l'altra fonte resta di riserva automatica). **Dimentica** li toglie. Lo Stryd
   dà passo, cadenza, distanza e potenza; le altre metriche Stryd (form power, tempo di contatto,
   oscillazione verticale, rigidità) non sono ancora lette (#125). La prova è F14 in `docs/FIELD_TESTING.md`.
   La cadenza di footpod e Stryd è in **passi/min**, come quella dell'orologio: per esempio, 90 cicli/min
   del sensore diventano 180 passi/min. Il passaggio alla fonte di riserva non deve dimezzarla o raddoppiarla.
   RunPro si collega alla fascia dalla preparazione fino allo stop: una nuova associazione vale dal
   riscaldamento successivo. Lo stato del collegamento si vede in **Diagnostica**; il registro è nel log
   dei sensori (esportabile, vedi *Diagnostica ed esportazione dei log*) e in logcat con il tag `RunProBle`
   (`adb logcat -s RunProBle`).
3. Chiudi Gear Tracker prima di correre: solo un'app alla volta può usare l'allenamento di Health Services.
   Se un'altra app ne sta registrando uno, RunPro lo segnala mentre si prepara; quando avvii la corsa,
   RunPro prende Health Services e l'allenamento dell'altra app si chiude. Se invece un'altra app avvia un
   allenamento durante la corsa, RunPro continua a registrare (tempo, fascia) ma perde GPS e cardio del
   polso fino alla corsa successiva.
4. In Samsung Health disattiva **Rileva automaticamente gli allenamenti** per la corsa, così non parte un
   secondo allenamento in parallelo.

**Sensori associati ma non indossati.** Se la fascia o il footpod non ha ancora inviato dati durante
questa preparazione/corsa, dopo tre tentativi consecutivi scaduti (oppure tre connessioni senza dati)
RunPro rallenta i tentativi a 15, 30 e poi 60 secondi per limitare il consumo. Quando lo indossi e lo
riporti vicino, il primo dato può quindi richiedere fino a un minuto più il tempo di connessione.
Dopo il primo dato, i tentativi restano rapidi per tutta la sessione: al ritorno da una perdita di
segnale il sensore deve riprendere entro 10 secondi. La registrazione continua con le fonti disponibili.
La prova sul campo è F18 in `docs/FIELD_TESTING.md`.

### Fonte del battito durante la corsa

L’icona accanto al battito distingue fascia e polso. La fascia ha priorità quando invia dati validi;
se resta silenziosa per 5 secondi, perde il contatto con la pelle o si disconnette, il motore sceglie
il polso se i suoi dati sono ancora recenti. Torna alla fascia al primo dato valido. Il cambio non
mette in pausa la corsa e viene salvato nel giornale e nel FIT. Se non resta nessuna fonte, appare
«Nessuna fonte cardio»; al cambio il valore attende la prossima misura.

L’icona segue i dati ricevuti dalla fascia associata (issue #17). La stessa riga compare già nel
riscaldamento (dopo **Corsa libera** o **Avvia**): «Battito: pronto» riguarda il sensore al polso, mentre l’icona e la scritta
sotto dicono quale fonte è in uso. Se hai associato una fascia e non trasmette ancora, il riscaldamento
mostra «Fascia: in collegamento» finché non arriva il primo dato (issue #123). Se la fascia si disconnette RunPro
riprova da solo (entro 10 secondi quando torna a portata). La verifica fisica di questi passaggi resta
la prova F1/F2 dell’issue #22.

### Corsa indoor (tapis roulant)

Nel riscaldamento (dopo **Corsa libera** o **Avvia** di un allenamento) il cerchio del GPS è anche
l’interruttore della modalità: un tocco passa a **indoor** (icona del tapis roulant, GPS spento), un altro torna
a outdoor con il GPS. In indoor sotto l’icona leggi da dove arriva il passo: **passi** (stima dell’orologio),
**footpod** quando un footpod o uno Stryd abbinato trasmette, **footpod…** mentre è ancora in collegamento.
L’ultima scelta resta come predefinita per la corsa successiva; puoi cambiarla anche in
**Impostazioni → Modalità**. Durante la corsa la modalità non cambia.

Una corsa indoor usa l’esercizio *tapis roulant* di Health Services (o la corsa normale senza GPS se
l’orologio non lo supporta), non accende mai il GPS né la posizione del telefono e non serve il permesso
di posizione. Il file FIT è *running / treadmill* senza mappa, Strava la riceve come corsa su trainer
e Health Connect come *corsa su tapis roulant*. La distanza senza footpod è la stima dell’orologio
dai passi: confrontala con il display del tapis roulant. La prova fisica è *Indoor run check (#218, F15)*
in `docs/FIELD_TESTING.md`.

**Calibrazione (#219).** Dopo una corsa indoor di almeno 500 m, alla domanda «Salvare questa corsa?»
compare anche **Calibra e salva**, nello spicchio blu con etichetta più larga (#300): imposta la distanza
mostrata dal tapis roulant con la corona o con − / +
(passi da 0,01) e tocca **Salva**. Se la differenza supera il 20 % vedi un avviso prima di salvare. La corsa
viene corretta (file FIT, Strava, Health Connect) e la fonte che ha misurato la distanza (l’orologio o il
footpod) impara la correzione per le corse successive. Puoi vedere, modificare (±0,005) o azzerare a ×1.000 la
calibrazione dell’orologio in **Impostazioni → Calibrazione indoor** (vale solo per le corse indoor) e quella
del footpod o dello Stryd in **Sensori → il sensore → Calibrazione** (vale per ogni corsa). Le modifiche valgono
dalla corsa successiva. La prova fisica è *Indoor calibration check (#219)* in `docs/FIELD_TESTING.md`.

**Suggerimenti dal GPS (#220).** Quando salvi una corsa all’aperto con GPS buono (almeno 1 km e 5 minuti di
tratti regolari, precisione entro 10 m), RunPro confronta la distanza del footpod o dello Stryd con il GPS. Se
differisce di almeno l’1 %, il riepilogo mostra «Il GPS suggerisce sensore da piede ×… · Sensori» e in
**Sensori → il sensore → Calibrazione** trovi **Applica GPS ×…** e **Ignora GPS** (una pagina spiega le distanze
misurate). Per l’orologio indoor il suggerimento arriva dopo una corsa sul tapis roulant salvata con **Salva**, con
una cadenza simile a quella dell’ultima corsa all’aperto, in **Impostazioni → Calibrazione indoor**. Nulla cambia
finché non scegli tu; un sensore dimenticato perde il suo suggerimento. La prova fisica è *GPS calibration
suggestion check (#220)* in `docs/FIELD_TESTING.md`.
La sincronizzazione parte prima dell’analisi GPS (#243): un suggerimento non ritarda l’esportazione.
Se nel frattempo la corsa viene eliminata o ricevuta dal telefono, l’analisi può non produrre un suggerimento.
Durante l’esportazione RunPro mantiene la CPU attiva per un massimo di dieci minuti, anche a schermo spento;
resta necessaria l’esenzione dalle ottimizzazioni batteria descritta sopra.

### Giri automatici e allenamenti strutturati

**Corsa libera.** Apri **Allenamenti** dalla Home: in fondo all'elenco, sotto **Opzioni di ogni corsa**,
ci sono **Giro automatico**, l'IMU e **Schermate dati**. **Giro automatico** (solo nella corsa libera)
passa fra 500 m, 1000 m (predefinito), 2000 m e disattivato. Il giro manuale non sposta il prossimo
chilometro automatico. Un riepilogo mostra distanza e tempo del giro per cinque secondi; puoi chiuderlo
toccandolo.

**Allenamenti.** L'orologio non ha un editor: gli allenamenti si scrivono come testo o file FIT (vedi
`docs/it/ALLENAMENTI_STRUTTURATI.md`) e arrivano dal telefono. **Allenamenti** li elenca con tempo e
distanza previsti; toccane uno per l'anteprima: tutte le fasi in ordine, con il colore dell'intensità,
come finiscono (tempo, distanza o **Fino ad Avanti**) e l'obiettivo calcolato dal tuo profilo. Se manca
un dato del profilo (FC massima, FC soglia o passo soglia) l'anteprima avvisa **Senza obiettivo**: quelle
fasi si corrono senza obiettivo finché non lo imposti in **Impostazioni**. **Avvia** prepara la corsa con
quell'allenamento; **Elimina** lo toglie dall'orologio dopo una conferma (**Mantieni** è la scelta
predefinita). Eliminare un allenamento non cambia mai una corsa in corso: la corsa usa la copia salvata
alla partenza. Le vecchie ripetute impostate prima di questa versione diventano una volta sola un
allenamento dell'elenco («Intervals 6x»); se lo elimini non torna più.

**Durante l'allenamento** la prima pagina mostra la fase (**Fase 2/8 · rip. 1/3**), il suo nome nel colore
dell'intensità, il tempo o la distanza che restano (nelle fasi aperte **Tocca Avanti per proseguire**),
l'obiettivo con **In obiettivo**, **Troppo lento**/**Troppo veloce** (passo) o **Troppo basso**/**Troppo
alto** (battito) e la fase successiva. Le pagine dati hanno in alto una riga con fase e tempo rimanente.
Nel cerchio dei comandi lo spicchio **Giro** si chiama **Avanti**: chiude la fase in corso e passa alla
successiva; se lo premi entro 2 secondi da un cambio fase automatico chiude solo quella fase, senza
saltare la successiva. La pausa ferma il conteggio della fase. L’orologio vibra negli ultimi tre secondi
delle fasi a tempo, a 45, 30 e 15 m dalla fine delle fasi a distanza e al cambio fase, anche con l’app
chiusa. Al termine dell’allenamento la pagina dice **Allenamento completato**, lo spicchio torna **Giro** e
la registrazione continua: premi **Stop** per salvarla. Lo schermo sempre acceso mostra fase e obiettivo,
senza conto alla rovescia.
La prova sul campo è F9 in `docs/FIELD_TESTING.md`: gli allenamenti strutturati sono stati verificati
sull'orologio il 2026-12-14 (#155).

### Impostazioni e profilo

**Impostazioni**, **Cronologia**, **Sensori** e l’editor **Schermate dati** usano pagine fisse:
scorri orizzontalmente, gira la ghiera o tocca le frecce. Il numero indica la pagina; **Indietro** o
**Annulla** resta in basso. I comandi sono spicchi del cerchio. In **Sensori** tocca un dispositivo
abbinato per controllarlo, rinominarlo o dimenticarlo; altre pagine mostrano batteria, segnale e avvisi.
In **Cronologia** ogni corsa mostra stato, data e riepilogo; aprila per dettagli, giri e azioni. Se una corsa salvata sta ancora generando il file FIT, la Cronologia si apre subito mostrando **Salvataggio corsa in corso…** con l'indicatore di avanzamento finché l'export non termina. Prima di eliminare una
corsa leggi l’avviso sulla sincronizzazione, poi passa alla pagina di conferma; **Annulla** conserva i file.

Nel FIT, se un secondo contiene altri dati ma manca FC o cadenza, RunPro mantiene l’ultima lettura
per un massimo di 2 secondi. Una pausa, un cambio della fonte di quella metrica o la perdita del
sensore interrompe il mantenimento; i buchi più lunghi restano vuoti. Il giornale e i totali della
corsa conservano i dati registrati.

Nell’editor **Schermate dati**, dopo il campo scegli **Ambito**, metrica e statistica. I campi della corsa
mantengono lo sfondo del tema; quelli del **Giro** hanno sfondo blu, del **Giro prec.** viola e dell’**Intermedio**
ambra, anche quando il valore è sconosciuto. Le etichette riportano comunque l’ambito.

Prima di correre, apri **Impostazioni**: scegli il **Tema** (**Scuro** su sfondo nero,
predefinito per OLED, oppure **Chiaro** su sfondo bianco per correre in pieno sole), **Tieni schermo acceso**
(mantiene lo schermo sveglio durante la preparazione e la corsa quando Always On Display è spento; consuma molta più batteria dello schermo always-on, quindi lasciala spenta nelle corse lunghe), unità metriche
(km, min/km, kg) o imperiali (mi, min/mi, lb), frequenza cardiaca massima, FC soglia (LTHR), FC a
riposo, passo soglia, peso, **Zone e avvisi**, pausa automatica, conto alla rovescia e
traccia di debug. Per i valori del profilo usa **Aumenta/Diminuisci**, poi **Salva**; **Annulla** scarta la
modifica e **Rimuovi valore** lo lascia sconosciuto. Il profilo serve alle funzioni che lo richiedono;
RunPro non inventa valori mancanti. Le scelte restano salvate e valgono per la prossima corsa.

In **Impostazioni → Zone e avvisi** scegli il metodo delle zone FC (**FC max**: 50/60/70/80/90%, oppure
**FC soglia**: 65/85/90/95/100%), vedi le 5 zone FC e le 5 zone passo (calcolate dal passo soglia) e
imposti gli avvisi con vibrazioni distinte: **FC alta/bassa**, **Passo veloce/lento**, **Avvisi sensori**
(fascia/footpod perso e riconnesso; un sensore conta come collegato solo quando manda il primo dato, quindi
un footpod che si collega ma resta muto non fa avvisi e viene ricercato sempre più di rado, fino a una volta
al minuto), **Avvisi GPS** (segnale perso e ritrovato) e l'**Intervallo avvisi**
(rate limit in secondi). Se FC o passo restano fuori obiettivo senza rientrare nello stesso passo, le
ripetizioni si diradano (1×, 2×, 4× l'intervallo, quindi con il valore predefinito di 30 s dopo 30 s,
60 s e 120 s) e poi tacciono finché il valore torna nell'intervallo o cambia il passo; al nuovo passo
o dopo un rientro nell'intervallo l'avviso riparte subito (rispettando l'intervallo base sui rientri
ravvicinati). Gli avvisi vibrano solo mentre la corsa è attiva (mai in pausa) e non fermano
mai la registrazione. La prova fisica è *Zones and alerts check (#25)* in `docs/FIELD_TESTING.md`.

Durante la corsa lo spicchio **Disattiva avvisi** silenzia tutti gli avvisi FC, passo, sensori e GPS
(vibrazioni e riquadri): diventa **Attiva avvisi**, con la campanella barrata, finché non li riattivi.
La scelta resta anche chiudendo il pannello o l'app e spegnendo lo schermo. Non cambia i dati registrati,
il collegamento dei sensori o il file FIT. Riattivando non vengono ripetuti avvisi vecchi; solo nuove
misure o nuovi cambi di stato possono avvisare. Restano le vibrazioni di giro e del conto alla rovescia
dell'allenamento e gli avvisi di batteria/spazio. Una nuova corsa riparte con gli avvisi abilitati secondo
le impostazioni salvate. Anche dopo un arresto del processo e il recupero della corsa gli avvisi tornano
abilitati: la scelta di silenziarli non viene salvata nel giornale.

La **pausa automatica** è disattivata all'inizio. Se attiva, richiede velocità sotto 0,5 m/s per almeno
5 secondi di misure recenti e consecutive; riparte a 1 m/s. Una pausa manuale richiede **Riprendi**.
Le misure possono arrivare con un ritardo fino a 3 secondi: quelle più vecchie non attivano né la pausa
né la ripartenza automatica. L'assenza di GPS o dati del sensore non mette in pausa la corsa.

Il **conto alla rovescia** può essere disattivato o durare 3, 5 o 10 secondi. Parte dal pulsante di avvio
nella preparazione; la corsa viene avviata solo alla fine. Tocca il conto per annullarlo. Uscire dall'app
lo annulla: non parte una corsa nascosta.

**Traccia di debug** è disattivata all'inizio. Se attiva salva i dati grezzi dei sensori, inclusa la
posizione, in `files/traces`, separati dal giornale della corsa. Ogni segmento arriva al massimo a 10 MB;
all'apertura di uno nuovo i vecchi vengono ridotti a 20 MB. Errori o poco spazio fermano solo la traccia.
Per mandarli al telefono usa **Impostazioni → Diagnostica → Esporta log** (sotto). In alternativa, con la build
di debug (`./rp install --debug`), per copiarli sul Mac:

```sh
adb exec-out run-as com.runpro.wear tar -c files/traces > traces.tar
tar -xf traces.tar
```

La prova fisica è la sezione *Settings check (#27)* in `docs/FIELD_TESTING.md`.

### Diagnostica ed esportazione dei log

**Diagnostica** mostra dal vivo ogni fonte di dati: per ogni sensore associato lo stato del collegamento
(`streaming` quando è iscritto ai dati, `backoff` mentre aspetta di riprovare), il segnale **RSSI** in dBm
(letto ogni 5 secondi mentre Diagnostica o la schermata dei sensori sono aperte, altrimenti ogni minuto
per risparmiare batteria; all'apertura si aggiorna subito; più vicino a 0 è più forte, sotto circa −90 dBm il collegamento è debole), quante
volte è caduto e quante si è ricollegato (contano solo i collegamenti che hanno mandato almeno un dato); per ogni fonte quanto tempo fa è arrivato l'ultimo dato
(**Silenzioso** dopo 5 secondi senza dati) e l'ultimo evento (per esempio `gps_lost`). Si apre da
**Impostazioni**, durante la preparazione dal pulsante **Diagnostica** e durante la corsa dal pulsante
tondo a destra della maniglia in alto nel pannello dei comandi:
guardarla non cambia la registrazione.

RunPro tiene sempre un **log dei sensori** sull'orologio (`files/sensor-log`, al massimo circa 2 MB, i file
più vecchi vengono cancellati): ogni passaggio di stato del Bluetooth, gli eventi dei sensori, le fasi della
corsa e i cambi di fonte, con ora e secondi dall'avvio.

All'avvio del servizio aggiunge anche le chiusure precedenti del processo note ad Android, una volta
sola: per esempio `previous process exit 2026-12-12T12:47:13Z reason=PACKAGE_UPDATED (installPackageLI)
importance=100`. L'ora della chiusura è in UTC; il motivo può indicare arresto forzato (`USER_REQUESTED`),
crash (`CRASH`), blocco (`ANR`), memoria insufficiente (`LOW_MEMORY`) o aggiornamento dell'app
(`PACKAGE_UPDATED`, oppure `USER_REQUESTED` sulle versioni Android precedenti). La descrizione tra
parentesi conserva il sottomotivo se disponibile; `pss` e `rss` in kB compaiono solo se Android ha
misurato la memoria. Riaprire l'app non ripete le chiusure già registrate. La verifica fisica è il
punto 5 di *Diagnostics and sensor log check (#20)* in `docs/FIELD_TESTING.md`.

Dopo la corsa, con il telefono vicino e l'app RunPro installata, tocca **Impostazioni → Diagnostica →
Esporta log**: l'orologio manda al telefono un file zip con il log dei sensori, le tracce di debug e un
riepilogo (`diagnostics.txt`). Sul telefono lo trovi in **Download/RunPro** (app **File**), pronto da
allegare a una issue **Field report**. Se compare **Telefono non raggiungibile**, avvicina il telefono e
riprova. L'esportazione non è disponibile durante una corsa e non tocca corse, file FIT o dati IMU.

Per controllare le tracce sul Mac, dalla cartella di RunPro, dopo aver estratto lo zip:

```sh
./gradlew :tools:replay:traceReport --args="/percorso/dello/zip/estratto/traces"
```

### Schermate dati

Prima di correre, apri **Allenamenti → Schermate dati** (in fondo all'elenco). Scegli una pagina:
l’anteprima mostra la stessa disposizione della corsa, con valori segnaposto, etichette, divisori e
colori per ambito. Tocca direttamente il riquadro di un campo, poi scegli ambito, metrica e statistica;
l’anteprima si aggiorna subito.
Il pulsante **⋯ (Opzioni pagina)** apre le azioni **Aggiungi campo** e **Rimuovi ultimo campo**
per scegliere il numero di campi (da 1 a 5), spostare o rimuovere la pagina. Con **Indietro** torni
all’anteprima; il pulsante **‹** torna all’elenco delle pagine. Puoi aggiungere
fino a 10 pagine, rimuoverle e spostarle prima o dopo. Le modifiche si salvano subito e restano dopo
la riapertura dell'app. Puoi ricreare la disposizione di Gear Tracker scegliendo lo stesso ordine.

Durante la corsa, la ghiera, uno scorrimento orizzontale o le frecce cambiano pagina, anche in pausa.
Dopo l'ultima pagina si torna alla prima. I numeri usano cifre a larghezza fissa (così tempo e passo
non saltano da un secondo all'altro) e, quando le zone sono impostate, una sottile barra colorata
sotto FC o passo indica subito la zona attiva. Da qualsiasi pagina, uno swipe dal basso apre il cerchio dei
comandi **Pausa**/**Riprendi**, **Stop** (con conferma), **Giro** e **Disattiva avvisi** (si chiude con
**Annulla** al centro, la maniglia in alto, scorrendo verso il basso o con Indietro); in pausa compare un
riquadro evidente in alto. Avvisi e riepiloghi di giro compaiono a pieno
schermo ad alto contrasto
e si chiudono con un tocco.
Il tempo e il tempo giro escludono le pause; passo medio e passo giro usano tempo e distanza relativi.
La quota è l'altitudine in m o ft, la cadenza è in passi/min, la potenza in W, l'ora locale in formato
24 ore e la batteria è quella dell'orologio. Le unità seguono le impostazioni della corsa.

Sono disponibili anche tempo totale (pause incluse), tempo in movimento, velocità, salita/discesa,
passi stimati e minimi/medie/massimi di passo, velocità, FC, cadenza, potenza e quota. Le varianti
**Giro**, **Giro prec.** e **Split** descrivono intervalli separati: il giro precedente resta `--` finché
non termina il primo giro; lo split è il chilometro (o miglio) corrente dalla partenza, indipendente
dal pulsante Giro e dai passi dell’allenamento. Il primo campione di distanza che raggiunge il confine
chiude lo split, includendo l’eventuale eccedenza, e apre il successivo da zero. I campioni durante le
pause non contano. Le varianti **3s/5s/10s** di passo e potenza mediano il tempo con misure note e
mostrano `--` quando il sensore tace. I passi sono una stima dalla cadenza registrata, non un contatore
hardware; senza cadenza restano `--`. Non viene stimato il consumo calorico.

La zona FC usa il metodo scelto in **Zone e avvisi** (FC massima o FC soglia); la **Zona passo** usa il
passo soglia del profilo (zone 1–5). Senza il valore di profilo o la misura attuale compare `--`. Anche
gli altri valori mancanti, per esempio la potenza senza sensore compatibile,
restano `--`. La prova fisica, inclusa la leggibilità della disposizione di Gear Tracker, è
*Data screens check (#23)* in `docs/FIELD_TESTING.md`.

### Schermate dati dal telefono (#225)

Apri **Orologio → Schermate dati** sul telefono. Le anteprime seguono la disposizione delle pagine
sull’orologio: puoi aggiungere fino a dieci pagine, spostarle con **Su/Giù** ed eliminarle mantenendone
almeno una. **+/−** cambiano il numero di campi (da uno a cinque). Tocca un campo per scegliere
**Corsa / Giro corrente / Giro precedente / Split**, poi metrica e statistica; **Annulla** conserva
il campo precedente. Le modifiche vengono salvate automaticamente, mantenendo le altre impostazioni.

Se la sincronizzazione fallisce, le pagine rimangono salvate sul telefono: premi **Sincronizza** dopo
aver ristabilito il collegamento. Il salvataggio nel Data Layer può attendere l’orologio scollegato;
non è una conferma che l’orologio abbia già applicato le modifiche. Le modifiche ricevute durante
riscaldamento, corsa o pausa attendono la fine della corsa e valgono per la successiva. Le modifiche
fatte sull’orologio aggiornano anche il telefono. Prova fisica: *Phone data screens editor check (#225)*
in `docs/FIELD_TESTING.md`.

### Registrazione IMU (accelerometro e giroscopio)

Prima di correre, in fondo ad **Allenamenti**, il pulsante **IMU** alterna **accelerometro** (predefinito), **accel. + giroscopio** e
**Disattivato**. La corsa usa l'impostazione con cui è partita. RunPro registra a 50 Hz solo mentre la corsa
è in corso (non in pausa) in file separati (`files/imu`), che il telefono non riceve e che restano
sull'orologio (i più vecchi vengono cancellati oltre 300 MB). Se lo spazio libero scende sotto 100 MB o la
batteria è in riserva, la registrazione IMU si ferma e la corsa continua normalmente. La registrazione IMU
consuma batteria in più: disattivala se non ti servono i dati di movimento.

All'inizio di ogni corsa il log dei sensori riceve una riga `battery setup: ...` con schermo acceso o always-on,
modalità IMU, corsa all'aperto o al chiuso, numero di sensori associati e tipo di build (#270), e registra
eventuali cambi di **Tieni schermo acceso** durante la corsa (`keep screen on: ...`, #301): serve a
spiegare il consumo riportato dalla riga `battery ... %/h` alla fine.

Per copiare i file sul Mac e controllarli (frequenza, buchi) serve la build di debug
(`./rp install --debug`), perché `run-as` non funziona con la build fieldtest:

```bash
adb exec-out run-as com.runpro.wear tar -c files/imu > imu.tar && tar -xf imu.tar
./gradlew :tools:replay:imuReport --args="$PWD/files/imu --csv $PWD/imu-csv"
```

La prova per il consumo di batteria e le corse di riferimento è F10 in `docs/FIELD_TESTING.md`.

### Schermo sempre acceso, riquadro e batteria

**Schermo sempre acceso.** Per vedere la corsa a polso abbassato attiva sull'orologio
**Impostazioni → Display → Always On Display**. Durante la preparazione e la corsa RunPro resta allora
sullo schermo in modalità a basso consumo: sfondo nero (anche quando è attivo il tema **Chiaro**),
nessun pulsante, tempo in ore e minuti (h:min,
senza secondi), distanza e battito in caratteri grandi (il passo attuale è solo nella schermata normale).
Lo schermo si aggiorna al massimo ogni 15 secondi
(subito per pausa, giro e avvisi di batteria o memoria); il contenuto si sposta di pochi pixel ogni
minuto per non segnare lo schermo. Tocca o alza il polso per tornare alla schermata normale, sulla stessa
pagina dati. Fuori da una corsa RunPro lascia lo schermo al quadrante. Durante la corsa l'icona di RunPro
sul quadrante (Ongoing Activity) riporta sempre alla corsa.

**Senza Always On Display (Mostra ultima app / Tieni schermo acceso).** Controlla prima che il permesso
**Notifiche** sia attivo (altrimenti compare il pallino giallo sulla Home e l'Ongoing Activity di Wear OS
non può mantenere la corsa in primo piano, #198). Se tieni **Always On Display** spento, One UI Watch torna
al quadrante dopo il timeout di **Mostra ultima app** allo spegnimento dello schermo (sul Galaxy Watch 5
Pro il valore predefinito è 20 secondi, #175). La registrazione continua normalmente e l'icona di RunPro sul
quadrante (Ongoing Activity) riporta subito alla corsa; se vuoi ritrovare direttamente RunPro ogni volta
che riattivi lo schermo senza accendere Always On Display, imposta **Impostazioni → Display → Mostra
ultima app → Entro 1 ora** (in inglese **Settings → Display → Show last app → Within 1 hour**), attiva
**Impostazioni → Display → Always On Display**, oppure attiva **Impostazioni → Tieni schermo acceso** in
RunPro (consuma più batteria). Puoi cambiarlo anche durante la corsa dal pulsante a sole a sinistra della
maniglia in alto nel pannello dei comandi.

**Riquadro (tile) "Avvia una corsa".** Aggiungilo dal quadrante: scorri a destra fino in fondo, tocca
**+** e scegli **Avvia una corsa** di RunPro. Senza corsa mostra **Preparati**: un tocco apre RunPro e
avvia la preparazione (GPS e battito) di una **corsa libera**, come il pulsante centrale della Home, solo se
i permessi ci sono. Un allenamento si avvia solo dalla sua anteprima. Durante una corsa
mostra lo stato e **Torna alla corsa**, e il tocco apre soltanto la corsa: non ne avvia mai un'altra.

**Consumo di batteria.** Il riepilogo della corsa mostra la batteria all'inizio e alla fine e, dopo
almeno 15 minuti, il consumo in %/h (obiettivo: meno di 8 %/h con GPS e fascia). Se l'orologio si ricarica
durante la corsa il consumo non viene calcolato. La stessa riga è nel log dei sensori esportato
(`battery 92% -> 86% in 1:00:12: 6.0 %/h ...`). La prova è *Always-on and battery budget check (#26)*
in `docs/FIELD_TESTING.md`; i risultati fisici devono ancora essere verificati.

### Caricamento su Intervals.icu dal telefono

In **Corse → Servizi e sincronizzazione**, apri **Configura** sotto Intervals.icu. Inserisci ID atleta
e chiave API personale dalle impostazioni di Intervals.icu e tocca **Salva**. La chiave resta privata
sul telefono e non viene inclusa nei backup o nel trasferimento a un nuovo dispositivo.

Il caricamento automatico è inizialmente disattivato: abilitalo nella stessa sezione per inviare le
nuove corse dopo la ricezione dal watch. Puoi caricare le corse in attesa in blocco, oppure una sola
corsa dalla scheda o dal dettaglio; dopo un errore usa **Riprova**. Il pulsante di apertura porta
all’attività su Intervals.icu. I FIT ricevuti restano disponibili sul telefono.

Per aggiornare la chiave riapri **Configura**; un campo chiave vuoto mantiene quella salvata.
**Disconnetti** rimuove la chiave e disattiva il caricamento automatico. Cambiare ID atleta azzera lo
stato locale dei caricamenti di Intervals.icu e richiede una nuova attivazione del caricamento automatico.
La prova manuale è *Intervals.icu upload check (#318)* in `docs/FIELD_TESTING.md`; nessun risultato
sull’account reale è ancora dichiarato.

## 8. Prima di una prova sul campo

Segui `docs/FIELD_TESTING.md`. In breve:

1. Installa la build da provare (punto 6).
2. Controlla permessi, batteria e fascia (punto 7).
3. In RunPro: **Impostazioni → Registra traccia di debug** attivo.
4. Dopo la corsa **Impostazioni → Diagnostica → Esporta log** (punto 7, *Diagnostica ed esportazione dei
   log*), poi apri una issue **Field report** su GitHub e allega lo zip da **Download/RunPro** del telefono.

## 9. Problemi frequenti

| Sintomo | Soluzione |
|---|---|
| `adb connect` risponde `failed to connect` | Wi-Fi dell'orologio spento o su un'altra rete; la porta è cambiata (rileggila nella schermata Debug wireless) |
| L'orologio non compare più dopo il riavvio | Riattiva **Debug wireless** e rifai `adb connect` con la nuova porta (l'abbinamento resta valido) |
| `unauthorized` in `adb devices` | Accetta la richiesta sull'orologio; se non compare, disattiva e riattiva **Debug ADB** |
| `more than one device` durante l'installazione | Usa `ANDROID_SERIAL` (punto 6) |
| La fascia non viene trovata | È collegata a un altro dispositivo o app (punto 7); toglila e rimettila per riattivarla |
| La fascia è associata ma il battito resta del polso | Permesso **Dispositivi nelle vicinanze** mancante o Bluetooth spento; guarda **Diagnostica** (stato del collegamento) o `adb logcat -s RunProBle` |
| Nel log `disconnect status=5` subito dopo `bond=BONDED` | La fascia era abbinata nelle impostazioni Bluetooth dell'orologio e ha perso le chiavi: RunPro toglie da sé il vecchio abbinamento al primo errore (`removed the stale bond`). Se il log dice `cannot remove the stale bond`, dimentica la fascia in **Impostazioni → Connessioni → Bluetooth** |
| La registrazione si interrompe a schermo spento | RunPro è tra le app in sospensione (punto 7, Batteria) |
| Con Always On Display spento l'orologio torna al quadrante durante la corsa | Verifica che il permesso **Notifiche** sia concesso (serve per l'Ongoing Activity, #198), poi imposta **Impostazioni → Display → Mostra ultima app → Entro 1 ora**, attiva **Always On Display**, oppure attiva **Impostazioni → Tieni schermo acceso** in RunPro (punto 7, *Schermo sempre acceso*). La corsa continua e l'icona sul quadrante riporta a RunPro |

## 10. A fine sessione di sviluppo

Disattiva **Debug wireless** (consuma batteria e lascia l'orologio raggiungibile sulla rete). Non usare il
debug wireless su reti pubbliche. Le Opzioni sviluppatore possono restare attive.
