package main

// Biblioteca: índice em memória + arquivo JSON em disco (sem banco de dados).
// A varredura é incremental: arquivos com mesmo tamanho e data de modificação
// não são relidos, então uma atualização sem mudanças só faz "stat" nos arquivos.

import (
	"crypto/sha1"
	"encoding/hex"
	"encoding/json"
	"io/fs"
	"log"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

type Track struct {
	ID          string  `json:"id"`
	Path        string  `json:"path"`
	Title       string  `json:"title"`
	Artist      string  `json:"artist"`
	Album       string  `json:"album"`
	AlbumArtist string  `json:"albumArtist,omitempty"`
	AlbumID     string  `json:"albumId"`
	Track       int     `json:"track"`
	Disc        int     `json:"disc"`
	Year        string  `json:"year,omitempty"`
	Duration    float64 `json:"duration"`
	Format      string  `json:"format"`
	Size        int64   `json:"size"`
	ModTime     int64   `json:"modTime"`
	HasCover    bool    `json:"hasCover"`
}

type Album struct {
	ID         string   `json:"id"`
	Name       string   `json:"name"`
	Artist     string   `json:"artist"`
	Year       string   `json:"year,omitempty"`
	TrackCount int      `json:"trackCount"`
	Duration   float64  `json:"duration"`
	HasCover   bool     `json:"hasCover"`
	TrackIDs   []string `json:"-"`
	coverFile  string
	coverTrack string
}

type savedLibrary struct {
	Tracks    []*Track          `json:"tracks"`
	DirCovers map[string]string `json:"dirCovers"`
	LastScan  time.Time         `json:"lastScan"`
}

type Library struct {
	dataDir string

	mu        sync.RWMutex
	tracks    map[string]*Track
	albums    map[string]*Album
	albumList []*Album
	dirCovers map[string]string
	lastScan  time.Time
	lastDur   time.Duration
	lastNew   int

	scanning atomic.Bool
}

func NewLibrary(dataDir string) *Library {
	return &Library{dataDir: dataDir, tracks: map[string]*Track{}, albums: map[string]*Album{}, dirCovers: map[string]string{}}
}

func hashID(s string) string {
	h := sha1.Sum([]byte(s))
	return hex.EncodeToString(h[:8])
}

func (l *Library) file() string { return filepath.Join(l.dataDir, "library.json") }

func (l *Library) Load() {
	b, err := os.ReadFile(l.file())
	if err != nil {
		return
	}
	var s savedLibrary
	if err := json.Unmarshal(b, &s); err != nil {
		log.Printf("biblioteca: arquivo inválido, será recriado: %v", err)
		return
	}
	tracks := make(map[string]*Track, len(s.Tracks))
	for _, t := range s.Tracks {
		t.AlbumID = albumID(t)
		tracks[t.ID] = t
	}
	if s.DirCovers == nil {
		s.DirCovers = map[string]string{}
	}
	l.swap(tracks, s.DirCovers)
	l.lastScan = s.LastScan
	log.Printf("biblioteca carregada: %d faixas, %d álbuns", len(l.tracks), len(l.albums))
}

func (l *Library) save() {
	l.mu.RLock()
	s := savedLibrary{DirCovers: l.dirCovers, LastScan: l.lastScan}
	for _, t := range l.tracks {
		s.Tracks = append(s.Tracks, t)
	}
	b, err := json.Marshal(s)
	l.mu.RUnlock()
	if err != nil {
		return
	}
	tmp := l.file() + ".tmp"
	if err := os.WriteFile(tmp, b, 0o644); err == nil {
		os.Rename(tmp, l.file())
	}
}

var audioExt = map[string]string{".mp3": "mp3", ".flac": "flac", ".wav": "wav"}
var coverNames = map[string]bool{"cover": true, "folder": true, "front": true, "album": true}

// Scan varre as pastas. Se já houver uma varredura em andamento, não faz nada.
func (l *Library) Scan(folders []string) bool {
	if !l.scanning.CompareAndSwap(false, true) {
		return false
	}
	go func() {
		defer l.scanning.Store(false)
		start := time.Now()

		l.mu.RLock()
		old := l.tracks
		l.mu.RUnlock()

		tracks := make(map[string]*Track, len(old))
		covers := map[string]string{}
		parsed := 0

		for _, root := range folders {
			filepath.WalkDir(root, func(p string, d fs.DirEntry, err error) error {
				if err != nil {
					return nil
				}
				if d.IsDir() {
					if p != root && strings.HasPrefix(d.Name(), ".") {
						return filepath.SkipDir
					}
					return nil
				}
				name := strings.ToLower(d.Name())
				ext := filepath.Ext(name)
				if ext == ".jpg" || ext == ".jpeg" || ext == ".png" {
					if coverNames[strings.TrimSuffix(name, ext)] {
						if _, ok := covers[filepath.Dir(p)]; !ok {
							covers[filepath.Dir(p)] = p
						}
					}
					return nil
				}
				format, ok := audioExt[ext]
				if !ok {
					return nil
				}
				info, err := d.Info()
				if err != nil {
					return nil
				}
				id := hashID(p)
				if t, ok := old[id]; ok && t.Size == info.Size() && t.ModTime == info.ModTime().Unix() {
					tracks[id] = t // não mudou: reaproveita sem abrir o arquivo
					return nil
				}
				m, _, _ := readMeta(p, false)
				tracks[id] = newTrack(id, p, format, info, m)
				parsed++
				return nil
			})
		}

		l.swap(tracks, covers)
		l.mu.Lock()
		l.lastScan, l.lastDur, l.lastNew = time.Now(), time.Since(start), parsed
		l.mu.Unlock()
		l.save()
		log.Printf("varredura: %d faixas (%d lidas/atualizadas) em %s", len(tracks), parsed, time.Since(start).Round(time.Millisecond))
	}()
	return true
}

func newTrack(id, p, format string, info fs.FileInfo, m Meta) *Track {
	t := &Track{
		ID: id, Path: p, Format: format, Size: info.Size(), ModTime: info.ModTime().Unix(),
		Title: m.Title, Artist: m.Artist, Album: m.Album, AlbumArtist: m.AlbumArtist,
		Track: m.Track, Disc: m.Disc, Year: m.Year, Duration: m.Duration, HasCover: m.HasCover,
	}
	if t.Title == "" {
		t.Title = strings.TrimSuffix(filepath.Base(p), filepath.Ext(p))
	}
	if t.Album == "" {
		t.Album = filepath.Base(filepath.Dir(p))
	}
	if t.Artist == "" {
		t.Artist = t.AlbumArtist
	}
	if t.Artist == "" {
		t.Artist = "Artista desconhecido"
	}
	t.AlbumID = albumID(t)
	return t
}

// Com "album artist" agrupa por ele; sem, agrupa por pasta + nome do álbum
// (assim coletâneas numa mesma pasta não se dividem por artista).
func albumID(t *Track) string {
	if t.AlbumArtist != "" {
		return hashID(strings.ToLower(t.AlbumArtist) + "\x00" + strings.ToLower(t.Album))
	}
	return hashID("dir:" + filepath.Dir(t.Path) + "\x00" + strings.ToLower(t.Album))
}

// swap reconstrói os álbuns e troca o índice de uma vez.
func (l *Library) swap(tracks map[string]*Track, covers map[string]string) {
	albums := map[string]*Album{}
	for _, t := range tracks {
		id := t.AlbumID
		a := albums[id]
		if a == nil {
			a = &Album{ID: id, Name: t.Album}
			albums[id] = a
		}
		a.TrackIDs = append(a.TrackIDs, t.ID)
	}
	list := make([]*Album, 0, len(albums))
	for _, a := range albums {
		sort.Slice(a.TrackIDs, func(i, j int) bool {
			x, y := tracks[a.TrackIDs[i]], tracks[a.TrackIDs[j]]
			if x.Disc != y.Disc {
				return x.Disc < y.Disc
			}
			if x.Track != y.Track {
				return x.Track < y.Track
			}
			return x.Path < y.Path
		})
		artists := map[string]bool{}
		for _, id := range a.TrackIDs {
			t := tracks[id]
			a.Duration += t.Duration
			if a.Year == "" {
				a.Year = t.Year
			}
			if a.Artist == "" && t.AlbumArtist != "" {
				a.Artist = t.AlbumArtist
			}
			artists[t.Artist] = true
			if a.coverTrack == "" && t.HasCover {
				a.coverTrack = t.ID
			}
		}
		if a.Artist == "" {
			if len(artists) == 1 {
				a.Artist = tracks[a.TrackIDs[0]].Artist
			} else {
				a.Artist = "Vários artistas"
			}
		}
		a.TrackCount = len(a.TrackIDs)
		a.coverFile = covers[filepath.Dir(tracks[a.TrackIDs[0]].Path)]
		a.HasCover = a.coverFile != "" || a.coverTrack != ""
		list = append(list, a)
	}
	sort.Slice(list, func(i, j int) bool {
		ai, aj := strings.ToLower(list[i].Artist), strings.ToLower(list[j].Artist)
		if ai != aj {
			return ai < aj
		}
		if list[i].Year != list[j].Year {
			return list[i].Year < list[j].Year
		}
		return strings.ToLower(list[i].Name) < strings.ToLower(list[j].Name)
	})

	l.mu.Lock()
	l.tracks, l.albums, l.albumList, l.dirCovers = tracks, albums, list, covers
	l.mu.Unlock()
}

// ---------- consultas ----------

func (l *Library) Albums() []*Album {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.albumList
}

func (l *Library) Album(id string) (*Album, []*Track) {
	l.mu.RLock()
	defer l.mu.RUnlock()
	a := l.albums[id]
	if a == nil {
		return nil, nil
	}
	ts := make([]*Track, 0, len(a.TrackIDs))
	for _, tid := range a.TrackIDs {
		ts = append(ts, l.tracks[tid])
	}
	return a, ts
}

func (l *Library) Track(id string) *Track {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return l.tracks[id]
}

func (l *Library) Search(q string, limit int) ([]*Album, []*Track) {
	q = strings.ToLower(strings.TrimSpace(q))
	if q == "" {
		return nil, nil
	}
	l.mu.RLock()
	defer l.mu.RUnlock()
	var albums []*Album
	for _, a := range l.albumList {
		if strings.Contains(strings.ToLower(a.Name+" "+a.Artist), q) {
			albums = append(albums, a)
			if len(albums) >= limit {
				break
			}
		}
	}
	var tracks []*Track
	for _, a := range l.albumList {
		for _, id := range a.TrackIDs {
			t := l.tracks[id]
			if strings.Contains(strings.ToLower(t.Title+" "+t.Artist), q) {
				tracks = append(tracks, t)
				if len(tracks) >= limit {
					return albums, tracks
				}
			}
		}
	}
	return albums, tracks
}

type Status struct {
	Tracks      int       `json:"tracks"`
	Albums      int       `json:"albums"`
	Scanning    bool      `json:"scanning"`
	LastScan    time.Time `json:"lastScan"`
	LastScanSec float64   `json:"lastScanSeconds"`
	LastParsed  int       `json:"lastParsed"`
}

func (l *Library) Status() Status {
	l.mu.RLock()
	defer l.mu.RUnlock()
	return Status{len(l.tracks), len(l.albums), l.scanning.Load(), l.lastScan, l.lastDur.Seconds(), l.lastNew}
}

func (l *Library) cover(a *Album) (file string, trackPath string) {
	l.mu.RLock()
	defer l.mu.RUnlock()
	if a.coverTrack != "" {
		if t := l.tracks[a.coverTrack]; t != nil {
			trackPath = t.Path
		}
	}
	return a.coverFile, trackPath
}
