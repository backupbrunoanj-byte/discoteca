package main

// Leitura de metadados (tags) de MP3, FLAC e WAV usando só a biblioteca padrão.
// A leitura é "streaming": pulamos (Seek) blocos que não interessam, como as
// imagens de capa, para não carregar megabytes na memória durante a varredura.

import (
	"bytes"
	"encoding/binary"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"unicode/utf16"
)

type Meta struct {
	Title, Artist, Album, AlbumArtist, Year string
	Track, Disc                             int
	Duration                                float64
	HasCover                                bool
}

type picture struct {
	mime string
	data []byte
}

// readMeta lê as tags do arquivo. Com wantCover=true também devolve a capa embutida.
func readMeta(path string, wantCover bool) (Meta, *picture, error) {
	var m Meta
	f, err := os.Open(path)
	if err != nil {
		return m, nil, err
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		return m, nil, err
	}
	var pic *picture
	switch strings.ToLower(filepath.Ext(path)) {
	case ".mp3":
		p, end, ok := parseID3v2(f, 0, &m, wantCover)
		if !ok {
			end = 0
		}
		pic = p
		readID3v1(f, st.Size(), &m)
		m.Duration = mp3Duration(f, end, st.Size())
	case ".flac":
		start := int64(0)
		if _, end, ok := parseID3v2(f, 0, &Meta{}, false); ok { // alguns FLAC têm ID3 na frente
			start = end
		}
		pic = parseFLAC(f, start, &m, wantCover)
	case ".wav":
		pic = parseWAV(f, st.Size(), &m, wantCover)
	}
	return m, pic, nil
}

// ---------- utilitários ----------

func setField(m *Meta, key, val string) {
	val = strings.TrimSpace(strings.TrimRight(val, "\x00"))
	if val == "" {
		return
	}
	switch key {
	case "TITLE", "TIT2", "TT2", "INAM":
		if m.Title == "" {
			m.Title = val
		}
	case "ARTIST", "TPE1", "TP1", "IART":
		if m.Artist == "" {
			m.Artist = val
		}
	case "ALBUM", "TALB", "TAL", "IPRD":
		if m.Album == "" {
			m.Album = val
		}
	case "ALBUMARTIST", "ALBUM ARTIST", "TPE2", "TP2":
		if m.AlbumArtist == "" {
			m.AlbumArtist = val
		}
	case "TRACKNUMBER", "TRCK", "TRK", "ITRK", "IPRT":
		if m.Track == 0 {
			m.Track = leadingInt(val)
		}
	case "DISCNUMBER", "TPOS", "TPA":
		if m.Disc == 0 {
			m.Disc = leadingInt(val)
		}
	case "DATE", "YEAR", "TYER", "TDRC", "TYE", "ICRD":
		if m.Year == "" && len(val) >= 4 {
			m.Year = val[:4]
		}
	}
}

// "3/12" -> 3
func leadingInt(s string) int {
	i := 0
	for i < len(s) && s[i] >= '0' && s[i] <= '9' {
		i++
	}
	n, _ := strconv.Atoi(s[:i])
	return n
}

func syncsafe(b []byte) int64 {
	return int64(b[0]&0x7F)<<21 | int64(b[1]&0x7F)<<14 | int64(b[2]&0x7F)<<7 | int64(b[3]&0x7F)
}

func latin1(b []byte) string {
	rs := make([]rune, len(b))
	for i, c := range b {
		rs[i] = rune(c)
	}
	return string(rs)
}

func decodeUTF16(b []byte, be bool) string {
	if len(b) >= 2 {
		if b[0] == 0xFF && b[1] == 0xFE {
			be, b = false, b[2:]
		} else if b[0] == 0xFE && b[1] == 0xFF {
			be, b = true, b[2:]
		}
	}
	u := make([]uint16, 0, len(b)/2)
	for i := 0; i+1 < len(b); i += 2 {
		var v uint16
		if be {
			v = uint16(b[i])<<8 | uint16(b[i+1])
		} else {
			v = uint16(b[i+1])<<8 | uint16(b[i])
		}
		if v == 0 {
			break
		}
		u = append(u, v)
	}
	return string(utf16.Decode(u))
}

// Texto de frame ID3: 1º byte é a codificação.
func id3Text(b []byte) string {
	if len(b) == 0 {
		return ""
	}
	enc, b := b[0], b[1:]
	var s string
	switch enc {
	case 0:
		s = latin1(b)
	case 1, 2:
		s = decodeUTF16(b, enc == 2)
	default:
		s = string(b)
	}
	if i := strings.IndexByte(s, 0); i >= 0 { // ID3v2.4 separa múltiplos valores com NUL
		s = s[:i]
	}
	return s
}

// ---------- ID3v2 (MP3, e chunk "id3 " de WAV) ----------

// parseID3v2 lê uma tag ID3v2 que começa em start. Devolve a capa (se pedida),
// a posição onde a tag termina e se havia tag.
func parseID3v2(r io.ReadSeeker, start int64, m *Meta, wantCover bool) (*picture, int64, bool) {
	hdr := make([]byte, 10)
	if _, err := r.Seek(start, io.SeekStart); err != nil {
		return nil, start, false
	}
	if _, err := io.ReadFull(r, hdr); err != nil || string(hdr[:3]) != "ID3" {
		return nil, start, false
	}
	ver, flags := hdr[3], hdr[5]
	size := syncsafe(hdr[6:10])
	tagEnd := start + 10 + size
	end := tagEnd
	if flags&0x10 != 0 { // rodapé
		end += 10
	}
	pos := start + 10
	if flags&0x40 != 0 && ver >= 3 { // cabeçalho estendido
		eh := make([]byte, 4)
		if _, err := io.ReadFull(r, eh); err == nil {
			if ver == 4 {
				pos += syncsafe(eh)
			} else {
				pos += int64(binary.BigEndian.Uint32(eh)) + 4
			}
		}
	}

	idLen, hdrLen := 4, 10
	if ver == 2 {
		idLen, hdrLen = 3, 6
	}
	fh := make([]byte, hdrLen)
	var pic *picture
	picIsFront := false

	for pos+int64(hdrLen) <= tagEnd {
		if _, err := r.Seek(pos, io.SeekStart); err != nil {
			break
		}
		if _, err := io.ReadFull(r, fh); err != nil || fh[0] == 0 { // 0 = padding
			break
		}
		id := string(fh[:idLen])
		var fsize int64
		switch ver {
		case 2:
			fsize = int64(fh[3])<<16 | int64(fh[4])<<8 | int64(fh[5])
		case 3:
			fsize = int64(binary.BigEndian.Uint32(fh[4:8]))
		default:
			fsize = syncsafe(fh[4:8])
		}
		pos += int64(hdrLen)
		if fsize <= 0 || pos+fsize > tagEnd {
			break
		}
		dataStart, dataLen := pos, fsize
		if ver == 4 && fh[9]&0x01 != 0 { // "data length indicator"
			dataStart += 4
			dataLen -= 4
		}
		if ver >= 3 && fh[9]&0x0C != 0 { // comprimido/criptografado: ignora
			pos += fsize
			continue
		}

		isPic := id == "APIC" || id == "PIC"
		switch {
		case isPic:
			m.HasCover = true
			if wantCover && !picIsFront && dataLen > 0 {
				b := make([]byte, dataLen)
				r.Seek(dataStart, io.SeekStart)
				if _, err := io.ReadFull(r, b); err == nil {
					if p, t := parseAPIC(b, ver == 2); p != nil {
						pic, picIsFront = p, t == 3
					}
				}
			}
		case id[0] == 'T' && dataLen > 0 && dataLen < 64*1024:
			b := make([]byte, dataLen)
			r.Seek(dataStart, io.SeekStart)
			if _, err := io.ReadFull(r, b); err == nil {
				setField(m, id, id3Text(b))
			}
		}
		pos += fsize
	}
	return pic, end, true
}

func parseAPIC(b []byte, v2 bool) (*picture, byte) {
	if len(b) < 4 {
		return nil, 0
	}
	enc, i := b[0], 1
	if v2 {
		i = 4 // formato de 3 letras ("JPG")
	} else {
		j := bytes.IndexByte(b[i:], 0)
		if j < 0 {
			return nil, 0
		}
		i += j + 1
	}
	if i >= len(b) {
		return nil, 0
	}
	ptype := b[i]
	i++
	if enc == 1 || enc == 2 { // descrição em UTF-16 termina com 00 00
		for i+1 < len(b) && !(b[i] == 0 && b[i+1] == 0) {
			i += 2
		}
		i += 2
	} else {
		j := bytes.IndexByte(b[i:], 0)
		if j < 0 {
			return nil, 0
		}
		i += j + 1
	}
	if i >= len(b) {
		return nil, 0
	}
	data := b[i:]
	return &picture{mime: http.DetectContentType(data), data: data}, ptype
}

func readID3v1(r io.ReadSeeker, size int64, m *Meta) {
	if size < 128 {
		return
	}
	b := make([]byte, 128)
	r.Seek(size-128, io.SeekStart)
	if _, err := io.ReadFull(r, b); err != nil || string(b[:3]) != "TAG" {
		return
	}
	trim := func(x []byte) string { return strings.TrimSpace(strings.TrimRight(latin1(x), "\x00 ")) }
	setField(m, "TITLE", trim(b[3:33]))
	setField(m, "ARTIST", trim(b[33:63]))
	setField(m, "ALBUM", trim(b[63:93]))
	setField(m, "YEAR", trim(b[93:97]))
	if b[125] == 0 && b[126] != 0 { // ID3v1.1: faixa
		setField(m, "TRACKNUMBER", strconv.Itoa(int(b[126])))
	}
}

// Duração do MP3: usa o cabeçalho Xing/Info/VBRI (VBR) ou calcula pelo bitrate (CBR).
func mp3Duration(r io.ReadSeeker, audioStart, fileSize int64) float64 {
	r.Seek(audioStart, io.SeekStart)
	buf := make([]byte, 64*1024)
	n, _ := io.ReadFull(r, buf)
	buf = buf[:n]
	for i := 0; i+4 <= len(buf); i++ {
		if buf[i] != 0xFF || buf[i+1]&0xE0 != 0xE0 {
			continue
		}
		h := buf[i : i+4]
		verBits := (h[1] >> 3) & 3 // 0=MPEG2.5, 2=MPEG2, 3=MPEG1
		layer := (h[1] >> 1) & 3   // 1 = Layer III
		brIdx, srIdx := h[2]>>4, (h[2]>>2)&3
		if verBits == 1 || layer != 1 || brIdx == 0 || brIdx == 15 || srIdx == 3 {
			continue
		}
		sr := [3]int{44100, 48000, 32000}[srIdx]
		spf := 1152
		var br int
		if verBits == 3 {
			br = [15]int{0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320}[brIdx]
		} else {
			br = [15]int{0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160}[brIdx]
			spf = 576
			if verBits == 2 {
				sr /= 2
			} else {
				sr /= 4
			}
		}
		mono := h[3]>>6 == 3
		side := 32
		switch {
		case verBits == 3 && mono:
			side = 17
		case verBits != 3 && mono:
			side = 9
		case verBits != 3:
			side = 17
		}
		if x := i + 4 + side; x+12 <= len(buf) {
			if t := string(buf[x : x+4]); t == "Xing" || t == "Info" {
				if binary.BigEndian.Uint32(buf[x+4:x+8])&1 != 0 {
					if frames := binary.BigEndian.Uint32(buf[x+8 : x+12]); frames > 0 {
						return float64(frames) * float64(spf) / float64(sr)
					}
				}
			}
		}
		if v := i + 4 + 32; v+18 <= len(buf) && string(buf[v:v+4]) == "VBRI" {
			if frames := binary.BigEndian.Uint32(buf[v+14 : v+18]); frames > 0 {
				return float64(frames) * float64(spf) / float64(sr)
			}
		}
		audio := fileSize - (audioStart + int64(i))
		return float64(audio) * 8 / float64(br*1000)
	}
	return 0
}

// ---------- FLAC ----------

func parseFLAC(r io.ReadSeeker, start int64, m *Meta, wantCover bool) *picture {
	magic := make([]byte, 4)
	r.Seek(start, io.SeekStart)
	if _, err := io.ReadFull(r, magic); err != nil || string(magic) != "fLaC" {
		return nil
	}
	var pic *picture
	picIsFront := false
	hdr := make([]byte, 4)
	for {
		if _, err := io.ReadFull(r, hdr); err != nil {
			break
		}
		last, typ := hdr[0]&0x80 != 0, hdr[0]&0x7F
		n := int64(hdr[1])<<16 | int64(hdr[2])<<8 | int64(hdr[3])
		read := func() []byte {
			b := make([]byte, n)
			if _, err := io.ReadFull(r, b); err != nil {
				return nil
			}
			return b
		}
		switch {
		case typ == 0: // STREAMINFO
			if b := read(); len(b) >= 18 {
				sr := int(b[10])<<12 | int(b[11])<<4 | int(b[12])>>4
				total := int64(b[13]&0x0F)<<32 | int64(binary.BigEndian.Uint32(b[14:18]))
				if sr > 0 {
					m.Duration = float64(total) / float64(sr)
				}
			}
		case typ == 4 && n < 16<<20: // VORBIS_COMMENT
			parseVorbis(read(), m)
		case typ == 6: // PICTURE
			m.HasCover = true
			if wantCover && !picIsFront {
				if p, t := parseFLACPicture(read()); p != nil {
					pic, picIsFront = p, t == 3
				}
			} else if _, err := r.Seek(n, io.SeekCurrent); err != nil {
				return pic
			}
		default:
			if _, err := r.Seek(n, io.SeekCurrent); err != nil {
				return pic
			}
		}
		if last {
			break
		}
	}
	return pic
}

func parseVorbis(b []byte, m *Meta) {
	u32 := func(i int) (int, bool) {
		if i < 0 || i+4 > len(b) {
			return 0, false
		}
		return int(binary.LittleEndian.Uint32(b[i:])), true
	}
	vl, ok := u32(0)
	if !ok {
		return
	}
	i := 4 + vl
	cnt, ok := u32(i)
	if !ok {
		return
	}
	i += 4
	for k := 0; k < cnt; k++ {
		l, ok := u32(i)
		if !ok {
			return
		}
		i += 4
		if l < 0 || i+l > len(b) {
			return
		}
		kv := string(b[i : i+l])
		i += l
		if eq := strings.IndexByte(kv, '='); eq > 0 {
			setField(m, strings.ToUpper(kv[:eq]), kv[eq+1:])
		}
	}
}

func parseFLACPicture(b []byte) (*picture, uint32) {
	i := 0
	u32 := func() (uint32, bool) {
		if i+4 > len(b) {
			return 0, false
		}
		v := binary.BigEndian.Uint32(b[i:])
		i += 4
		return v, true
	}
	typ, ok := u32()
	if !ok {
		return nil, 0
	}
	ml, ok := u32()
	if !ok || i+int(ml) > len(b) {
		return nil, 0
	}
	i += int(ml)
	dl, ok := u32()
	if !ok || i+int(dl) > len(b) {
		return nil, 0
	}
	i += int(dl) + 16 // largura, altura, profundidade, cores
	n, ok := u32()
	if !ok || i+int(n) > len(b) {
		return nil, 0
	}
	data := b[i : i+int(n)]
	return &picture{mime: http.DetectContentType(data), data: data}, typ
}

// ---------- WAV ----------

func parseWAV(r io.ReadSeeker, fileSize int64, m *Meta, wantCover bool) *picture {
	h := make([]byte, 12)
	r.Seek(0, io.SeekStart)
	if _, err := io.ReadFull(r, h); err != nil || string(h[:4]) != "RIFF" || string(h[8:12]) != "WAVE" {
		return nil
	}
	var byteRate, dataSize int64
	var pic *picture
	ch := make([]byte, 8)
	pos := int64(12)
	for pos+8 <= fileSize {
		r.Seek(pos, io.SeekStart)
		if _, err := io.ReadFull(r, ch); err != nil {
			break
		}
		id := string(ch[:4])
		n := int64(binary.LittleEndian.Uint32(ch[4:]))
		body := pos + 8
		switch id {
		case "fmt ":
			b := make([]byte, 16)
			if _, err := io.ReadFull(r, b); err == nil {
				byteRate = int64(binary.LittleEndian.Uint32(b[8:12]))
			}
		case "data":
			dataSize = n
			if body+n > fileSize || n == 0xFFFFFFFF {
				dataSize = fileSize - body
			}
		case "LIST":
			if n >= 4 && n < 1<<20 {
				b := make([]byte, n)
				if _, err := io.ReadFull(r, b); err == nil && string(b[:4]) == "INFO" {
					for i := 4; i+8 <= len(b); {
						sid := string(b[i : i+4])
						sl := int(binary.LittleEndian.Uint32(b[i+4:]))
						i += 8
						if i+sl > len(b) {
							break
						}
						setField(m, sid, string(b[i:i+sl]))
						i += sl + sl%2
					}
				}
			}
		case "id3 ", "ID3 ":
			if p, _, _ := parseID3v2(r, body, m, wantCover); p != nil {
				pic = p
			}
		}
		pos = body + n + n%2
	}
	if byteRate > 0 && dataSize > 0 {
		m.Duration = float64(dataSize) / float64(byteRate)
	}
	return pic
}
