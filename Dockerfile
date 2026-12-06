FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
RUN mvn --batch-mode --no-transfer-progress verify \
    org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies \
    -DincludeScope=runtime -DoutputDirectory=target/lib

FROM eclipse-temurin:21-jre-jammy
LABEL org.opencontainers.image.source="https://github.com/anga95/jobbkompassen"
WORKDIR /app
COPY --from=build /build/target/classes ./classes
COPY --from=build /build/target/lib ./lib
ENV JAVA_TOOL_OPTIONS="-Xmx512m"
ENTRYPOINT ["java", "-cp", "/app/classes:/app/lib/*", "se.andreas.jobbkompassen.Main"]
