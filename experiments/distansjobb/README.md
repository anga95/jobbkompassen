# Distansjobb i Sverige

Ett fristående testprojekt för att hitta aktiva utvecklar-, test- och QA-jobb
i Sverige där distansarbete framgår. Körningen kräver Python 3.10 eller nyare
och använder standardbiblioteket. Den läser offentliga annonser från
Platsbanken, JobAd Links, Nordnet, Svenska Spel och Saab.

Kör från Jobbkompassens rot:

```bash
python3 experiments/distansjobb/scan.py
```

Öppna `experiments/distansjobb/output/index.html` för att filtrera på arbetsform
och arbetsort samt söka på titel eller arbetsgivare. Platsbanken-rader med en
direkt ansökningslänk har även **Ansök hos arbetsgivaren**. Samma resultat finns i
`experiments/distansjobb/output/jobs.json`. Använd `--output` för att ange
en annan mapp. Utdatamappen är ignorerad i Git.

Klicka **Spara** vid en annons och välj **Visa bara sparade** för att se
sparlistan. Listan ligger i webbläsarens lokala lagring för rapportens filadress.
Sparade länkar från tidigare sökningar visas även när annonsen lämnat den
aktuella listan.

## Hur resultatet bedöms

- **Distans** kräver en uttrycklig etikett för distansarbete eller en tydlig
  formulering om att rollen kan utföras helt på distans.
- **Hybrid** kräver att annonsen anger ett hybridupplägg.
- **Distans möjlig** betyder att annonsen ger stöd för distansarbete men lämnar
  omfattningen öppen. Citatet eller etiketten som gav träffen visas i rapporten.
- Sökningen använder tre yrkesgrupper för utveckling och test och kompletterar
  med fritext i Platsbankens Data/IT-annonser. Karriärsidorna bedöms efter
  titel, annonsens arbetsform och dess svenska placeringsort.
- Lead- och konsultannonser kan ha andra titlar än yrkeskategorin. Kontrollera
  originalannonsen före ansökan, särskilt för JobAd Links där utdrag kan vara
  korta och listningen uppdateras fördröjt.
- Rapporten täcker de fem valda källorna. Saabs svenska tjänster bedöms efter
  vad varje annons säger om distans eller hybrid. Välj **Saab · distans ej
  bekräftad** under **Arbetsform** för att se Saab-roller där provet saknar
  stöd för distans. Annonser på andra karriärsidor och annonser som saknar
  tydliga distansuppgifter kan falla utanför. Källfel och
  begränsad paginering visas i rapporten och ger avslutskod 1.

Testprojektet körs manuellt i en egen mapp och använder ingen databas eller
Telegram. Kör Strata-bedömningen separat efter en jobbsökning och ange ditt
valda CV som en UTF-8-textfil.

```bash
python3 experiments/distansjobb/rank.py --profile /sökväg/till/cv.txt --strata-url http://localhost:8792/v1
```

Ange `--via-ssh min-nas` om Strata är åtkomlig via NAS:en och
`--strata-url` med Stratas lokala nätverksadress. Rapporten visar
CV-matchning med poäng, motivering och eventuell lucka. Strata bedömer
annonserna med distanssignal. Godkända resultat cachas lokalt per annons,
CV och modell, så samma kommando kan användas igen efter ett avbrott.

```bash
python3 -m unittest discover -s experiments/distansjobb
```
