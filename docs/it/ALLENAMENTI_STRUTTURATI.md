# Allenamenti strutturati: come scriverli

Guida breve per il proprietario. Il riferimento completo (in inglese) è `docs/WORKOUT_SYNTAX.md`.

Gli allenamenti si scrivono come testo nel formato di intervals.icu, direttamente nell'app sul telefono
(scheda **Allenamenti**, vedi sotto) oppure altrove, e si inviano dal telefono all'orologio; si possono anche
importare file FIT. Un allenamento di corsa scritto in intervals.icu con le forme qui sotto funziona senza
modifiche. Sull'orologio non c'è un editor.

## Esempio

```text
name: Soglia 3x2km

Riscaldamento
- 15m Z2 HR

Principale 3x
- 2km 4:05/km-4:15/km Pace
- Recupero 90s Z1 HR

Defaticamento
- 10m
- lap
```

## Regole principali

- `name: ...` (solo come prima riga) dà il nome all'allenamento; altrimenti si usa il nome del file.
- Ogni passo è una riga che inizia con `- `: `- [testo] <fine> [obiettivo] [cadenza]`.
- **Fine del passo**: tempo `1h`, `10m`, `30s`, `1h2m30s`, `5'`, `1'30"` (`m` = minuti!); distanza
  `400mtr`, `2km`, `1mi`; `lap` = il passo finisce quando premi il tasto giro. Durante un allenamento
  strutturato il tasto giro passa sempre al passo successivo.
- **Obiettivi**: zona FC `Z2 HR`, `Z2-Z3 HR`; `75-80% HR` (della FC massima); `90-95% LTHR`; battiti
  `150-160bpm`, `<150bpm`, `>170bpm`; zona di passo `Z3 Pace`; `95-100% Pace` (della velocità di soglia);
  passo `4:10/km Pace`, `4:05/km-4:15/km Pace`, `5:00 Pace`.
- **Cadenza**: `175-185spm`.
- **Ripetute**: una riga `4x` oppure un titolo che finisce con ` 4x`; i passi successivi fino alla prima
  riga vuota si ripetono. Un solo livello: niente ripetute dentro le ripetute.
- **Intensità** (warm-up, attivo, recupero, riposo, defaticamento): dalle parole nel testo del passo o
  nel titolo sopra: `riscaldamento`/`warmup`, `defaticamento`/`cooldown`, `recupero`/`recovery`/`rec`,
  `riposo`/`pausa`/`rest`.
- Zone e percentuali usano il profilo (FC max, LTHR, passo di soglia) all'inizio della corsa: se manca il
  valore, l'anteprima mostra un avviso e il passo si corre senza obiettivo.
- **Durante la corsa**: il tasto giro (sull'orologio si chiama **Avanti**) chiude il passo e passa al successivo (premuto entro 2 s da un
  cambio passo automatico chiude solo quel passo). Mentre un passo ha un obiettivo di FC o di passo,
  gli avvisi FC/passo usano i limiti del passo al posto di quelli generali (l'altra metrica non avvisa);
  senza obiettivo, o a fine allenamento, tornano i limiti generali. Se il valore resta fuori obiettivo
  nello stesso passo, le ripetizioni si diradano (1×, 2×, 4× l'intervallo avvisi) e poi tacciono finché
  rientri nell'intervallo o inizia un nuovo passo, dove il primo avviso scatta subito. Vibrazione 3-2-1 negli ultimi tre
  secondi dei passi a tempo e a 45, 30 e 15 m dalla fine dei passi a distanza. Finiti i passi la corsa
  continua a registrare finché premi **Stop**. I giri del file FIT hanno l'intensità del passo e il
  file contiene anche l'allenamento (passi, ripetute e obiettivi calcolati all'avvio).
  Nel pannello dei comandi **Disattiva avvisi** silenzia gli avvisi FC/passo/sensori/GPS senza fermare
  l'allenamento; **Attiva avvisi** li riattiva senza ripetere quelli vecchi. Le vibrazioni 3-2-1 e di
  cambio passo restano attive. **Annulla** al centro chiude solo il pannello, senza interrompere la corsa.
- **Non supportati** (errore con numero di riga): rampe, obiettivi di potenza, `freeride`, prompt a tempo
  `<!>`, ripetute annidate. Con un errore qualsiasi l'allenamento non viene caricato.

## File FIT workout

Il parser FIT nel core accetta file di tipo **workout** per corsa o sport generico: passi a tempo
(secondi interi), distanza o tasto giro, ripetute con un solo livello, obiettivi di passo/FC per zona o
intervallo e cadenza. La FC personalizzata può essere in battiti oppure percentuale della FC massima.
Potenza, condizioni di fine basate su FC/calorie/potenza, ripetute annidate e obiettivi secondari danno
un errore con il `message_index` del passo; l'intero allenamento viene rifiutato. Un FIT di una corsa
registrata non è un FIT workout. Dettagli tecnici: `docs/FIT_WORKOUTS.md`.

## Condivisione dal telefono all'orologio

Nella scheda **Allenamenti** del telefono c'è la libreria degli allenamenti (#226). **Nuovo allenamento**
apre l'editor vuoto; **Da un modello** parte da una seduta pronta (Soglia 3×2km, 6×1km, 10×400m). L'editor:

- numera le righe e colora intestazioni, ripetute, testo del passo, durata/distanza, obiettivi e cadenza;
  le righe con un errore sono evidenziate in rosso;
- sopra il testo propone i completamenti per la posizione del cursore (dopo `Z2 ` offre `HR`/`Pace`, dopo
  `90-95%` offre `% HR`/`% LTHR`/`% Pace`, dopo un numero le unità); **Tutti…** li mostra tutti;
- i pulsanti **+ Riscaldamento**, **+ Ripetute**, **+ Defaticamento** inseriscono un blocco dopo la riga
  del cursore;
- sotto il testo controlla l'allenamento mentre scrivi: tocca un errore per selezionare la sua riga;
- validazione e anteprima si aggiornano dopo una breve pausa nella digitazione; durante il controllo
  l'invio resta disabilitato. Con la tastiera aperta la riga del cursore scorre nell'area visibile e
  i pulsanti di inserimento e i completamenti restano sopra il testo;
- l'**Anteprima** mostra tempo e distanza (≈ quando stimati dal centro degli obiettivi di passo) e tutti i
  passi espansi con l'obiettivo calcolato dal profilo sincronizzato dall'orologio (scheda **Orologio**);
  senza profilo sincronizzato zone e percentuali restano non risolte e l'app lo segnala.

Il testo si salva da solo poco dopo che smetti di scrivere, con **Salva**, quando torni all'elenco e quando
l'app va in background: ogni salvataggio scrive un file temporaneo e lo rinomina, quindi non si perde
mai un allenamento, nemmeno con errori (i file sono in `files/workouts/`, uno `.txt` per allenamento).
**Invia all'orologio** invia il testo corrente, solo se è valido; nell'elenco ogni allenamento indica
**Sull'orologio**, **Modificato dopo l'invio** o **Non sull'orologio**.

Puoi anche condividere testo o un file `.txt`/`.fit` verso RunPro (funziona anche **Apri con** e la
condivisione multipla): l'allenamento entra nella libreria (un file FIT diventa testo modificabile) e, se è
uno solo, si apre nell'editor. Condividere di nuovo lo stesso testo non crea un doppione. La
sincronizzazione usa il Wearable Data Layer (`DataClient`): se l'orologio è fuori portata, l'allenamento
arriva appena torna connesso, senza mai toccare una corsa già avviata.

Per eliminare: **Seleziona** (o tieni premuto un allenamento), scegli gli allenamenti, **Elimina** e conferma.
Ogni allenamento viene tolto prima dall'orologio e poi dal telefono; se la rimozione dall'orologio non
riesce resta sul telefono e selezionato, così puoi riprovare.

## Sull'orologio

Gli allenamenti stanno nella libreria dell'orologio (`files/workouts/`, un file JSON per allenamento).
**Allenamenti** dalla Home li elenca con tempo e distanza previsti; l'anteprima mostra tutte le fasi, il
loro obiettivo calcolato dal profilo (o l'avviso **Senza obiettivo**), **Avvia** ed **Elimina**. Non c'è un
editor sull'orologio. Un file illeggibile non compare nell'elenco: l'elenco lo segnala e l'esportazione
della diagnostica ne include nome, motivo e contenuto. Uso durante la corsa: sezione *Giri automatici e
allenamenti strutturati* di `docs/it/CONFIGURAZIONE_OROLOGIO.md`.

### App companion sul telefono

RunPro apre una sola schermata con le schede **Corse**, **Allenamenti** e **Orologio**.
La condivisione di testo o file FIT e «Apri con RunPro» aprono direttamente **Allenamenti**:
l'allenamento entra nella libreria e si apre nell'editor (vedi sopra). La gestione Strava è in **Corse**;
il ritorno dall’autorizzazione Strava apre questa scheda. **Orologio** permette di scegliere
il tema scuro o chiaro del telefono; le impostazioni di corsa si modificano ancora sull’orologio.
