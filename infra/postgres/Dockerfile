FROM golang:1.27.5-alpine@sha256:5f45016684b61f62471a0fb44e9f5db16a4583df2cd2897c8e601123415c124d AS gosu
WORKDIR /src
ADD --checksum=sha256:207a2045e890d3ca3326027c5f585733085960b401a49dbc00e3bb628c054cf8 https://codeload.github.com/tianon/gosu/tar.gz/refs/tags/1.20 /tmp/gosu.tar.gz
RUN tar -xzf /tmp/gosu.tar.gz --strip-components=1 && go mod download && go mod verify
RUN --network=none CGO_ENABLED=0 go build -mod=readonly -trimpath -o /out/gosu .

FROM postgres:17-alpine@sha256:af0fdbc877fc571fd90e131fc083cd84b6ab35e2123a34192592c016cffb8428
COPY --from=gosu /out/gosu /usr/local/bin/gosu
RUN --network=none gosu --version && test "$(gosu postgres id -u)" = "$(id -u postgres)"
COPY 01-databases.sql /docker-entrypoint-initdb.d/
