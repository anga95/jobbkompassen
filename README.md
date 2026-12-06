# Jobbkompassen

Jobbkompassen är ett personligt verktyg för att hitta jobb, bedöma annonser och
följa ansökningar. Det är också mitt portfolioprojekt i Java, med en React-klient
och ett Spring Boot-API som lagrar ansökningar i PostgreSQL.

- **Ansökningar** registrerar statusändringar och visar när de gjordes.
- **Annonser** hämtas från Arbetsförmedlingens JobSearch och kan sparas för senare.
- **AI-integration** använder Stratas OpenAI-kompatibla API för att rangordna
  jobbannonser och identifiera möjliga avslag i rekryteringsmejl. Java-koden
  validerar modellens svar före användning. ChatGPT kan också användas för
  urvalsfrågor och distansjobb.
- **Telegram** kan skicka en schemalagd sammanställning av nya annonser.

## Prova lokalt

Kör från projektroten med Docker Compose.

```bash
docker compose -f deploy/compose.demo.yml up --build -d
```

Öppna [Jobbkompassen på port 8095](http://127.0.0.1:8095/) och skapa en
exempelansökan, till exempel **Javautvecklare** hos **Exempel AB**. Ändra
sedan statusen och öppna ansökans historik. Demot startar med en tom databas
och fungerar utan AI-inloggning, mejlkonto eller Telegram-bot. Uppslag av
jobbannonser använder externa källor.

Stoppa demot med `docker compose -f deploy/compose.demo.yml down`.
Databasvolymen sparar ansökningarna till nästa start.

## Läs koden

- [REST-API och integrationer](backend/src/main/java/se/andreas/jobbkompassen/)
- [Strata-klienten](backend/src/main/java/se/andreas/jobbkompassen/StrataJobRanker.java)
- [Flyway-migreringarna](backend/src/main/resources/db/migration/)
- [React-klienten](frontend/src/)
- [Utvecklingsguide](docs/web-dev.md)
