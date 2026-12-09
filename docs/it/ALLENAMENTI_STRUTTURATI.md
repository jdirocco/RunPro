# Allenamenti strutturati: come scriverli

Guida breve per il proprietario. Il riferimento completo (in inglese) è `docs/WORKOUT_SYNTAX.md`.

RunPro non ha un editor di allenamenti nell'app. Gli allenamenti si scrivono come testo nel formato di
intervals.icu (oppure si importano come file FIT) e si condividono dal telefono all'orologio. Un
allenamento di corsa scritto in intervals.icu con le forme qui sotto funziona senza modifiche.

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
  senza obiettivo, o a fine allenamento, tornano i limiti generali. Vibrazione 3-2-1 negli ultimi tre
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

Sul telefono, condividi il testo dell'allenamento (dall'editor HTML, da intervals.icu o da un'altra app)
oppure un file `.txt` o `.fit` verso **Send workout to RunPro** (funziona anche **Apri con** su file di
testo e `.fit`, e la condivisione multipla di più file). L'app mostra l'elenco completo dei passi espansi
(oppure gli errori numerati per riga/passo, senza editor) e un solo pulsante **Send to watch**. La
sincronizzazione usa il Wearable Data Layer (`DataClient`): se l'orologio è fuori portata, l'allenamento
arriva appena torna connesso, senza mai toccare una corsa già avviata. Dalla schermata principale dell'app
telefono (**Workouts on watch**) puoi vedere gli allenamenti già inviati e rimuoverli dall'orologio con
**Delete from watch**.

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
controlla i passi e premi **Invia all’orologio** come prima. La gestione Strava è in **Corse**;
il ritorno dall’autorizzazione Strava apre questa scheda. **Orologio** permette di scegliere
il tema scuro o chiaro del telefono; le impostazioni di corsa si modificano ancora sull’orologio.
