# Projektöversikt

Jobbkompassen använder ett REST-API i Spring Boot, React med TypeScript
och PostgreSQL med Flyway. Webbappen och det ursprungliga Java-batchprogrammet
har separata Maven-projekt. Docker Compose startar en fristående webbapp
med egen databas för demonstration.

## Teknikval

- Ansökans aktuella status och daterade statushändelser uppdateras
  tillsammans så historiken kan följas även efter en rättelse.
- Annonsimport använder källans annons-ID för att undvika dubbletter.
- Strata används för schemalagda bedömningar. Java-koden validerar
  strukturerade svar och kontrollerar att angivna mejlcitat finns i underlaget.
- Manuella ChatGPT-bedömningar i Distansjobb återanvänds när annonsinnehåll,
  CV, profil, modell och instruktioner är oförändrade.
- Urvalssvar sparar granskningsförslag med en revision. Användaren väljer
  vilka ändringar som ska sparas i det aktiva svaret.

## Demo

Demonstrationen startar med en separat, tom PostgreSQL-databas. Testerna
använder syntetiska uppgifter och simulerade modellsvar.
