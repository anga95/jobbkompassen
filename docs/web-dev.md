# Lokal utveckling

Du behöver Java 21, Maven, Node.js 22 och Docker Compose. Den paketerade
demoversionen kan startas enligt [README](../README.md).

1. Sätt ett lokalt utvecklingslösenord med `export DB_PASSWORD='ett-eget-utvecklingslösenord'`
   och starta PostgreSQL med `docker compose -f deploy/compose.web-dev.yml up -d`.
2. Kör `mvn -f backend/pom.xml spring-boot:run` i samma terminal. Spring Boot
   ansluter till den lokala databasen och Flyway skapar tabellerna.
3. Kör `npm ci` och `npm run dev` i `frontend/` i en annan terminal.
   Vite öppnar utvecklingsservern på [port 5173](http://127.0.0.1:5173/).

## Tester

Kör `mvn -f backend/pom.xml verify` med `TEST_DB_URL`, `DB_USER` och
`DB_PASSWORD` för en separat PostgreSQL 17-testdatabas.
Kör `npm run build` i `frontend/` för typkontroll och produktionsbygge.
Testerna för annonshämtaren körs med
`python3 -m unittest discover -s experiments/distansjobb`.

## AI och automatiseringar

[Strata-klienten](../backend/src/main/java/se/andreas/jobbkompassen/StrataJobRanker.java)
anropar en lokal modelltjänst via ett OpenAI-kompatibelt API. Den behandlar
annons- och mejltext som data och kontrollerar att svaret har rätt format.
Telegram har ett separat körläge i Java-processen.
Compose-exemplet i `deploy/telegram/` hämtar inställningar från miljövariabler.
Demon i README behöver bara webbappen och databasen.
