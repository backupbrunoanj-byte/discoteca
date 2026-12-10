# Etapa 1: compila um binário estático (sem dependências do sistema)
FROM golang:1.24-alpine AS build
WORKDIR /src
COPY go.mod ./
COPY *.go ./
COPY web ./web
RUN CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /discoteca .

# Etapa 2: imagem vazia ("scratch") só com o binário (~6 MB no total)
FROM scratch
COPY --from=build /discoteca /discoteca
ENV MUSIC_ROOT=/music DATA_DIR=/data PORT=8099
EXPOSE 8099
VOLUME ["/data"]
ENTRYPOINT ["/discoteca"]
