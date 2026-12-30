package main

import (
	"bytes"
	"encoding/binary"
	"io"
	"math"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

// Probe only a bounded header or fixed-size movie atoms. Never modify media.
type Derived struct {
	Taken  int64     `json:",omitempty"`
	Origin string    `json:",omitempty"`
	Place  []float64 `json:",omitempty"`
}

func plausible(ms int64) bool {
	return ms > 0 && ms < time.Now().AddDate(1, 0, 0).UnixMilli()
}
func coarse(gps []float64) []float64 {
	if len(gps) != 2 || math.Abs(gps[0]) > 90 || math.Abs(gps[1]) > 180 || math.IsNaN(gps[0]) || math.IsNaN(gps[1]) {
		return nil
	}
	return []float64{math.Round(gps[0]*100) / 100, math.Round(gps[1]*100) / 100}
}

var namePattern = regexp.MustCompile("(?:^|[^0-9])((?:19|20)[0-9]{2})[-_.]?([01][0-9])[-_.]?([0-3][0-9])(?:[T _.-]?([0-2][0-9])[-.:]?([0-5][0-9])[-.:]?([0-5][0-9]))?(?:[^0-9]|$)")

func fromName(name string) int64 {
	g := namePattern.FindStringSubmatch(name)
	if g == nil {
		return 0
	}
	date := strings.Join(g[1:4], "")
	clock := strings.Join(g[4:], "")
	if clock == "" {
		clock = "000000"
	}
	t, e := time.ParseInLocation("20060102150405", date+clock, time.Local)
	if e != nil || !plausible(t.UnixMilli()) {
		return 0
	}
	return t.UnixMilli()
}
func probe(file, name string) (d Derived) {
	f, e := os.Open(file)
	if e != nil {
		return
	}
	defer f.Close()
	switch strings.ToLower(filepath.Ext(name)) {
	case ".mp4", ".mov", ".m4v", ".3gp":
		if st, err := f.Stat(); err == nil {
			if ms := movieDate(f, 0, st.Size(), false); plausible(ms) {
				d.Taken = ms
				d.Origin = "video"
			}
		}
	case ".jpeg", ".jpg", ".png", ".webp", ".heic", ".heif", ".avif", ".dng", ".tif", ".tiff":
		head, _ := io.ReadAll(io.LimitReader(f, 256<<10))
		for _, magic := range [][]byte{[]byte("II*\x00"), []byte("MM\x00*")} {
			if n := bytes.Index(head, magic); n >= 0 {
				d = readTIFF(head[n:])
				if d.Taken != 0 || d.Place != nil {
					break
				}
			}
		}
	}
	if d.Taken == 0 {
		if ms := fromName(name); ms > 0 {
			d.Taken = ms
			d.Origin = "filename"
		}
	}
	return
}
func movieDate(f io.ReaderAt, start, end int64, inside bool) int64 {
	var buf [32]byte
	be := binary.BigEndian
	for i := 0; i < 160 && start+8 <= end; i++ {
		n, _ := f.ReadAt(buf[:], start)
		if n < 8 {
			return 0
		}
		size, h := int64(be.Uint32(buf[:])), int64(8)
		if size == 1 && n >= 16 {
			size = int64(be.Uint64(buf[8:]))
			h = 16
		}
		if size == 0 {
			size = end - start
		}
		if size < h || size > end-start {
			return 0
		}
		tag := string(buf[4:8])
		if tag == "moov" && !inside {
			return movieDate(f, start+h, start+size, true)
		}
		if tag == "mvhd" && inside && size >= h+8 && int64(n) >= h+8 {
			secs := uint64(be.Uint32(buf[h+4:]))
			if buf[h] == 1 {
				if size < h+12 || int64(n) < h+12 {
					return 0
				}
				secs = be.Uint64(buf[h+4:])
			}
			if secs > 2082844800 && secs < 9000000000 {
				return (int64(secs) - 2082844800) * 1000
			}
			return 0
		}
		start += size
	}
	return 0
}

func readTIFF(b []byte) (d Derived) {
	if len(b) < 8 {
		return
	}
	var order binary.ByteOrder = binary.LittleEndian
	if string(b[:2]) == "MM" {
		order = binary.BigEndian
	}
	u16, u32 := order.Uint16, order.Uint32
	at := func(v []byte) int {
		if len(v) < 4 {
			return 0
		}
		return int(u32(v))
	}
	// IFD entries are 12 bytes, with values larger than four bytes at an offset.
	directory := func(offset int) map[uint16][]byte {
		if offset < 8 || offset > len(b)-2 {
			return nil
		}
		n := int(u16(b[offset:]))
		offset += 2
		if n > 1024 || n > (len(b)-offset)/12 {
			return nil
		}
		m := make(map[uint16][]byte)
		for i := 0; i < n; i++ {
			a := b[offset : offset+12]
			offset += 12
			size := at(a[4:])
			if size < 1 || size > 128 {
				continue
			}
			switch u16(a[2:]) {
			case 2:
			case 4:
				size *= 4
			case 5:
				size *= 8
			default:
				continue
			}
			value := a[8:]
			if size > 4 {
				pos := at(value)
				if pos < 8 || pos > len(b)-size {
					continue
				}
				value = b[pos : pos+size]
			}
			m[u16(a)] = value[:size]
		}
		return m
	}
	root := directory(at(b[4:]))
	exif := directory(at(root[0x8769]))
	str := func(v []byte) string { return strings.TrimSpace(strings.TrimRight(string(v), "\x00")) }
	for _, pair := range [][2]uint16{{0x9003, 0x9011}, {0x9004, 0x9012}} {
		dt, zone := str(exif[pair[0]]), str(exif[pair[1]])
		ts, err := time.ParseInLocation("2006:01:02 15:04:05", dt, time.Local)
		if zone != "" {
			if t, e := time.Parse("2006:01:02 15:04:05-07:00", dt+zone); e == nil {
				ts = t
				err = nil
			}
		}
		if err == nil && plausible(ts.UnixMilli()) {
			d.Taken = ts.UnixMilli()
			d.Origin = "exif"
			break
		}
	}
	gps := directory(at(root[0x8825]))
	coord := func(tag uint16, plus, minus string) float64 {
		nums := gps[tag]
		ref := str(gps[tag-1])
		if len(nums) != 24 || (ref != plus && ref != minus) {
			return math.NaN()
		}
		x := 0.0
		for i, div := range []float64{1, 60, 3600} {
			pair := nums[i*8:]
			den := u32(pair[4:])
			if den == 0 {
				return math.NaN()
			}
			x += float64(u32(pair)) / float64(den) / div
		}
		if ref == minus {
			x = -x
		}
		return x
	}
	d.Place = coarse([]float64{coord(2, "N", "S"), coord(4, "E", "W")})
	return
}
