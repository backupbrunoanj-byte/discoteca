# Discoteca

Servidor de música para CasaOS + app Android só de reprodução.
Toca MP3, FLAC e WAV **sempre no arquivo original** (sem conversão).

```
discoteca/
├── server/          servidor em Go (sem dependências externas)
│   ├── main.go          rotas HTTP, configurações, streaming
│   ├── library.go       varredura incremental e índice em memória/JSON
│   ├── tags.go          leitura de tags e capa (ID3, FLAC, WAV)
│   ├── web/index.html   página de configuração (escolher pastas, testar)
│   ├── Dockerfile
│   └── docker-compose.yml   app personalizado do CasaOS
├── android/         app Kotlin + Jetpack Compose + Media3 (ExoPlayer)
└── .github/workflows/android.yml   compila o APK no GitHub
```

## 1. Servidor no CasaOS

No servidor (via SSH ou pelo terminal do CasaOS), copie a pasta `server` e rode:

```bash
cd server
docker build -t discoteca:latest .
```

Depois, no CasaOS: **App Store → “+” (Instalar app personalizado) → Importar**, cole o
conteúdo de `docker-compose.yml` e confira:

- **/music**: aponte para a raiz das suas músicas (padrão `/DATA/Media/Music`). Fica
  montada só para leitura.
- **TOKEN**: opcional. Se definir, digite o mesmo valor no app.

Abra o app pelo painel do CasaOS (porta 8099). Na página você:

1. escolhe quais subpastas entram na biblioteca;
2. clica em **Salvar e atualizar**;
3. testa a reprodução direto no navegador.

### Testar sem Docker

```bash
cd server
MUSIC_ROOT=/caminho/das/musicas DATA_DIR=./data go run .
# abra http://localhost:8099
```

### Variáveis

| Variável | Padrão | Para quê |
|---|---|---|
| `MUSIC_ROOT` | `/music` | raiz das músicas; nenhuma pasta fora dela é acessível |
| `DATA_DIR` | `/data` | `settings.json` (pastas) e `library.json` (índice) |
| `PORT` | `8099` | porta HTTP |
| `TOKEN` | vazio | protege a API (`?token=` ou `Authorization: Bearer`) |
| `SCAN_INTERVAL` | `0` | minutos entre atualizações automáticas (0 = nunca) |
| `SCAN_ON_START` | `true` | atualização incremental ao iniciar |

### API

| Rota | O que faz |
|---|---|
| `GET /api/status` | totais e estado da varredura |
| `GET/PUT /api/folders` | pastas da biblioteca |
| `GET /api/browse?path=` | lista subpastas (para a página) |
| `POST /api/scan` | atualiza a biblioteca |
| `GET /api/albums` | lista de álbuns |
| `GET /api/albums/{id}` | álbum + faixas |
| `GET /api/search?q=` | busca álbuns e faixas |
| `GET /api/stream/{id}` | arquivo original, com suporte a Range (avançar) |
| `GET /api/cover/{albumId}` | capa (cover/folder.jpg da pasta ou embutida) |

## 2. App Android

**Opção A, pelo GitHub (sem instalar nada):** crie um repositório, envie a pasta inteira
e abra **Actions → APK Android → última execução → Artifacts → discoteca-apk**.
Baixe o `.apk` no celular e instale (permita “fontes desconhecidas”).

**Opção B, pelo Android Studio:** abra a pasta `android`, espere o Gradle sincronizar e
use **Run ▶** com o celular conectado (depuração USB). Também dá para usar
**Build → Build APK(s)**.

No primeiro uso, informe o endereço do servidor, por exemplo `192.168.0.10:8099`, e toque em **Testar**.

## Consumo de recursos (medido)

- Servidor parado: cerca de 8 MB de RAM com biblioteca pequena e cerca de 18 MB com 4.000
  faixas; 0% de CPU.
- Primeira varredura de 4.000 faixas: 0,23 s. Atualizações sem mudanças: cerca de 20 ms,
  porque só consulta tamanho e data dos arquivos.
- Sem `SCAN_INTERVAL`, não há nenhuma tarefa periódica, então o HD pode dormir.
- No celular: depois de 10 min pausado, o player libera decodificador, rede e
  notificação.

## Próximos passos possíveis

- Cache offline no celular (Media3 `SimpleCache`)
- Tela “tocando agora” com barra de busca
- Listas de reprodução e favoritos (gravadas em `/data`)
- Conversão opcional para Opus quando estiver no 4G
