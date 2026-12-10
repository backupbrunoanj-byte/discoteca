package main

// Discoteca — servidor de música mínimo para CasaOS.
// Sem dependências externas: só a biblioteca padrão do Go.
// Parado (ninguém ouvindo), o processo não faz nada: não há tarefas periódicas,
// a menos que SCAN_INTERVAL seja definido.

import (
	"context"
	"crypto/subtle"
	"embed"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

//go:embed web/index.html
var webFS embed.FS

type Config struct {
	MusicRoot    string
	DataDir      string
	Port         string
	Token        string
	ScanInterval time.Duration
	ScanOnStart  bool
}

func env(k, def string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return def
}

func loadConfig() Config {
	mins, _ := strconv.Atoi(env("SCAN_INTERVAL", "0"))
	return Config{
		MusicRoot:    filepath.Clean(env("MUSIC_ROOT", "/music")),
		DataDir:      env("DATA_DIR", "/data"),
		Port:         env("PORT", "8099"),
		Token:        os.Getenv("TOKEN"),
		ScanInterval: time.Duration(mins) * time.Minute,
		ScanOnStart:  env("SCAN_ON_START", "true") == "true",
	}
}

// ---------- configurações editáveis pela página (pastas) ----------

type Settings struct {
	mu      sync.RWMutex
	path    string
	Folders []string `json:"folders"`
}

func loadSettings(dataDir, root string) *Settings {
	s := &Settings{path: filepath.Join(dataDir, "settings.json")}
	if b, err := os.ReadFile(s.path); err == nil {
		json.Unmarshal(b, s)
	}
	if s.Folders == nil {
		s.Folders = []string{root} // padrão: tudo que está montado em /music
	}
	return s
}

func (s *Settings) get() []string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return append([]string(nil), s.Folders...)
}

func (s *Settings) set(f []string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Folders = f
	b, _ := json.MarshalIndent(s, "", "  ")
	return os.WriteFile(s.path, b, 0o644)
}

// inside garante que o caminho está dentro de MUSIC_ROOT (evita acessar o resto do disco).
func inside(root, p string) (string, bool) {
	p = filepath.Clean(p)
	if p == root || strings.HasPrefix(p, root+string(os.PathSeparator)) {
		return p, true
	}
	return "", false
}

// ---------- HTTP ----------

func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	json.NewEncoder(w).Encode(v)
}

func httpErr(w http.ResponseWriter, code int, msg string) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(map[string]string{"error": msg})
}

func auth(token string, next http.Handler) http.Handler {
	if token == "" {
		return next
	}
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		got := r.URL.Query().Get("token")
		if h := r.Header.Get("Authorization"); strings.HasPrefix(h, "Bearer ") {
			got = strings.TrimPrefix(h, "Bearer ")
		}
		if subtle.ConstantTimeCompare([]byte(got), []byte(token)) != 1 {
			httpErr(w, http.StatusUnauthorized, "token inválido")
			return
		}
		next.ServeHTTP(w, r)
	})
}

var mimeByFormat = map[string]string{"mp3": "audio/mpeg", "flac": "audio/flac", "wav": "audio/wav"}

func main() {
	cfg := loadConfig()
	os.MkdirAll(cfg.DataDir, 0o755)

	lib := NewLibrary(cfg.DataDir)
	lib.Load()
	settings := loadSettings(cfg.DataDir, cfg.MusicRoot)

	if cfg.ScanOnStart {
		lib.Scan(settings.get())
	}
	if cfg.ScanInterval > 0 {
		go func() {
			for range time.Tick(cfg.ScanInterval) {
				lib.Scan(settings.get())
			}
		}()
	}

	api := http.NewServeMux()

	api.HandleFunc("GET /api/status", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, lib.Status())
	})

	api.HandleFunc("GET /api/folders", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, map[string]any{"root": cfg.MusicRoot, "folders": settings.get()})
	})

	api.HandleFunc("PUT /api/folders", func(w http.ResponseWriter, r *http.Request) {
		var body struct{ Folders []string }
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			httpErr(w, 400, "JSON inválido")
			return
		}
		clean := []string{}
		seen := map[string]bool{}
		for _, f := range body.Folders {
			p, ok := inside(cfg.MusicRoot, f)
			if !ok {
				httpErr(w, 400, "pasta fora de "+cfg.MusicRoot+": "+f)
				return
			}
			if st, err := os.Stat(p); err != nil || !st.IsDir() {
				httpErr(w, 400, "pasta não existe: "+f)
				return
			}
			if !seen[p] {
				seen[p] = true
				clean = append(clean, p)
			}
		}
		if err := settings.set(clean); err != nil {
			httpErr(w, 500, err.Error())
			return
		}
		lib.Scan(clean)
		writeJSON(w, map[string]any{"folders": clean})
	})

	// Navegador de pastas para a página de configuração.
	api.HandleFunc("GET /api/browse", func(w http.ResponseWriter, r *http.Request) {
		p, ok := inside(cfg.MusicRoot, env2(r.URL.Query().Get("path"), cfg.MusicRoot))
		if !ok {
			httpErr(w, 400, "caminho inválido")
			return
		}
		entries, err := os.ReadDir(p)
		if err != nil {
			httpErr(w, 404, "não foi possível abrir a pasta")
			return
		}
		type dir struct {
			Name string `json:"name"`
			Path string `json:"path"`
		}
		dirs := []dir{}
		for _, e := range entries {
			if e.IsDir() && !strings.HasPrefix(e.Name(), ".") {
				dirs = append(dirs, dir{e.Name(), filepath.Join(p, e.Name())})
			}
		}
		sort.Slice(dirs, func(i, j int) bool { return strings.ToLower(dirs[i].Name) < strings.ToLower(dirs[j].Name) })
		parent := ""
		if p != cfg.MusicRoot {
			parent = filepath.Dir(p)
		}
		writeJSON(w, map[string]any{"path": p, "parent": parent, "dirs": dirs})
	})

	api.HandleFunc("POST /api/scan", func(w http.ResponseWriter, r *http.Request) {
		started := lib.Scan(settings.get())
		writeJSON(w, map[string]bool{"started": started})
	})

	api.HandleFunc("GET /api/albums", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, orEmpty(lib.Albums()))
	})

	api.HandleFunc("GET /api/albums/{id}", func(w http.ResponseWriter, r *http.Request) {
		a, ts := lib.Album(r.PathValue("id"))
		if a == nil {
			httpErr(w, 404, "álbum não encontrado")
			return
		}
		writeJSON(w, map[string]any{"album": a, "tracks": ts})
	})

	api.HandleFunc("GET /api/search", func(w http.ResponseWriter, r *http.Request) {
		albums, tracks := lib.Search(r.URL.Query().Get("q"), 50)
		writeJSON(w, map[string]any{"albums": orEmpty(albums), "tracks": orEmpty(tracks)})
	})

	// Streaming do arquivo ORIGINAL, sem conversão. http.ServeContent trata
	// "Range" (avançar na música), ETag/If-Modified-Since e HEAD.
	api.HandleFunc("GET /api/stream/{id}", func(w http.ResponseWriter, r *http.Request) {
		t := lib.Track(r.PathValue("id"))
		if t == nil {
			httpErr(w, 404, "faixa não encontrada")
			return
		}
		f, err := os.Open(t.Path)
		if err != nil {
			httpErr(w, 404, "arquivo indisponível")
			return
		}
		defer f.Close()
		st, err := f.Stat()
		if err != nil {
			httpErr(w, 500, err.Error())
			return
		}
		w.Header().Set("Content-Type", mimeByFormat[t.Format])
		w.Header().Set("Cache-Control", "private, max-age=86400")
		http.ServeContent(w, r, filepath.Base(t.Path), st.ModTime(), f)
	})

	api.HandleFunc("GET /api/cover/{albumId}", func(w http.ResponseWriter, r *http.Request) {
		a, _ := lib.Album(r.PathValue("albumId"))
		if a == nil || !a.HasCover {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Cache-Control", "private, max-age=604800")
		file, trackPath := lib.cover(a)
		if file != "" {
			http.ServeFile(w, r, file)
			return
		}
		if trackPath != "" {
			if _, pic, err := readMeta(trackPath, true); err == nil && pic != nil {
				w.Header().Set("Content-Type", pic.mime)
				w.Write(pic.data)
				return
			}
		}
		http.NotFound(w, r)
	})

	mux := http.NewServeMux()
	mux.Handle("/api/", auth(cfg.Token, api))
	mux.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		b, _ := webFS.ReadFile("web/index.html")
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Write(b)
	})

	srv := &http.Server{
		Addr:              ":" + cfg.Port,
		Handler:           mux,
		ReadHeaderTimeout: 10 * time.Second,
		IdleTimeout:       60 * time.Second, // fecha conexões ociosas
	}

	go func() {
		log.Printf("Discoteca ouvindo em :%s (músicas em %s)", cfg.Port, cfg.MusicRoot)
		if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Fatal(err)
		}
	}()

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)
	<-stop
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	srv.Shutdown(ctx)
}

func env2(v, def string) string {
	if v == "" {
		return def
	}
	return v
}

func orEmpty[T any](s []T) []T {
	if s == nil {
		return []T{}
	}
	return s
}
