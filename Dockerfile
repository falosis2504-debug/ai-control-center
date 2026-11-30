# Multi-stage build: Vue UI -> Spring Boot jar (UI served as static resources) -> slim JRE image.
FROM node:22-alpine AS ui
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npx vite build --outDir /ui-dist

FROM maven:3.9-eclipse-temurin-21 AS app
WORKDIR /src/backend
COPY backend/pom.xml ./
RUN mvn -q -B dependency:go-offline -DskipTests || true
COPY backend/src ./src
COPY --from=ui /ui-dist ./src/main/resources/static
RUN mvn -q -B package -DskipTests

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 acc && mkdir -p /data && chown acc /data
USER acc
WORKDIR /app
COPY --from=app /src/backend/target/acc-control-plane.jar /app/acc-control-plane.jar
ENV ACC_DATA_DIR=/data ACC_PORT=8080
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --retries=10 CMD wget -qO- http://localhost:8080/api/v1/health >/dev/null 2>&1 || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/acc-control-plane.jar"]
