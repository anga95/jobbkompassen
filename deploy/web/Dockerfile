FROM node:22-bookworm-slim AS frontend
WORKDIR /build
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/index.html frontend/tsconfig.json frontend/vite.config.ts ./
COPY frontend/src ./src
RUN npm run build

FROM maven:3.9.11-eclipse-temurin-21 AS backend
WORKDIR /build
COPY backend/pom.xml ./
COPY backend/src/main ./src/main
COPY deploy/web/application.properties ./src/main/resources/application.properties
COPY --from=frontend /build/dist ./src/main/resources/static
RUN mvn --batch-mode --no-transfer-progress -DskipTests package

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends openssh-client python3 tzdata \
    && rm -rf /var/lib/apt/lists/*
RUN groupadd --gid 10001 jobbkompassen \
    && useradd --uid 10001 --gid 10001 --create-home --shell /usr/sbin/nologin jobbkompassen \
    && install -d -m 0700 -o 10001 -g 10001 /app/chatgpt /app/svenska-spel
COPY --from=backend /build/target/jobbkompassen-web-*.jar ./app.jar
COPY experiments/distansjobb/scan.py ./distansjobb/scan.py
ENV DISTANCE_JOBS_SCAN_SCRIPT=/app/distansjobb/scan.py
COPY --chmod=0755 deploy/web/entrypoint.sh ./entrypoint.sh
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["/app/entrypoint.sh"]
