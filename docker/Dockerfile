# syntax=docker/dockerfile:1
FROM node:22-bookworm-slim AS frontend
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-17 AS backend
WORKDIR /build/backend
COPY backend/pom.xml ./
COPY backend/src/ ./src/
COPY --from=frontend /build/frontend/dist/ /build/frontend/dist/
COPY website/docs/manual/ /build/website/docs/manual/
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests package \
    && cp target/data-governance-*.jar /build/app.jar

FROM eclipse-temurin:17-jre-noble
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 governance \
    && useradd --uid 10001 --gid 10001 --no-create-home governance \
    && install -d -o 10001 -g 10001 /app/data/drivers
WORKDIR /app
COPY --from=backend /build/app.jar ./app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
