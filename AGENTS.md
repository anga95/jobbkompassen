# Jobbkompassen

Jobbkompassen är ett personligt jobbsökarverktyg och ett Java-portfolioarbete med Skatteverkets Javautvecklarroll (2025/735) som utgångspunkt. Prioritera begriplig kod, motiverade teknikval och låg teknisk skuld.

## Börja här

- Läs berörd kod och [projektplanen](docs/project-plan.md) före större ändringar. Kontrollera aktuell branch och arbetskopia när statusen spelar roll.
- Använd [startguiden](docs/web-dev.md) för lokal körning. Uppdatera projektplanen när ett beslut eller en verifierad status ändras. Skilj det som är implementerat och testat från det som är planerat.

## Arkitektur och arbetssätt

- Webbappen använder Java 21, Spring Boot, Maven och REST i `backend/`, React och TypeScript i `frontend/` och PostgreSQL i en separat container med beständig lagring. Docker Compose används för drift på Synology.
- Maven-projektet i repots rot är det separata batchprogrammet. Kontrollera dess bygg- och driftsökvägar om en ändring berör rotprojektet, Docker eller CI.
- Webbappens grundfunktioner ska fungera utan AI. Eventuella anrop till LM Studio på Windows går via backend.
- Återanvänd fungerande kod och gör avgränsade ändringar. Bevara befintliga ansökningar och deras statushistorik vid databasändringar.
- JobSearch är första källan för annonsimport. Använd annonsens ursprungs-ID för att undvika dubbletter. En importerad annons ska inte registreras som en skickad ansökan.

## Verifiering och privata data

- Kör relevanta kontroller för det som ändrats. Använd `mvn -f backend/pom.xml verify` för backend och `npm run build` i `frontend/` för typkontroll och frontendbygge. Ange vilka kontroller som faktiskt kördes.
- Använd en separat testdatabas för integrationstester. Kontrollera migreringar och historik när ändringen berör dem. Ordinarie tester och CI ska fungera utan LM Studio.
- Håll privata CV:n, profiler, ansökningsdata, databasedumpar och hemligheter utanför Git och Docker-images. Använd syntetiska uppgifter i tester, exempel och demo.

## Kommunikation

Svara kort på svenska och ge gärna små kodexempel. Jämför med C#/.NET när det förtydligar Java-koden. Ge klickvägar i IntelliJ IDEA på Mac eller DSM när det passar uppgiften.
