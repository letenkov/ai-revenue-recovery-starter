FROM node:26.15.0-bookworm-slim@sha256:4a5807762790d6e489c993634938788d597859e636be4c5219f4f3690119ba2f AS frontend
WORKDIR /src
COPY frontend/package*.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/index.html frontend/tsconfig.json ./
COPY frontend/src src
RUN npm run build

FROM maven:3.9.9-eclipse-temurin-21@sha256:3a4ab3276a087bf276f79cae96b1af04f53731bec53fb2e651aca79e4b10211e AS java
FROM java AS backend
WORKDIR /src
COPY backend/pom.xml backend/mvnw ./
COPY backend/.mvn .mvn
COPY backend/src/main src/main
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -Dmaven.test.skip=true package

FROM java
COPY --from=backend /src/target/revenue-recovery-0.1.0.jar /app.jar
COPY --from=frontend /src/dist /ui
COPY infra/demo/*.sh /demo/
USER 10001:10001
ENTRYPOINT ["sh", "/demo/start.sh"]
CMD ["serve-container"]
