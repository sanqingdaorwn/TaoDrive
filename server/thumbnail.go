package main

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/color"
	_ "image/gif"
	"image/jpeg"
	_ "image/png"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"sync"

	_ "golang.org/x/image/bmp"
	"golang.org/x/image/draw"
	_ "golang.org/x/image/webp"
)

// Only one full resolution decode at a time. Neither cached derivatives nor
// .part files are used for archival verification or included in /list.
var thumbnailLock sync.Mutex

func (d *Drive) thumbnail(w http.ResponseWriter, r *http.Request, id, path string) {
	f, e := os.Open(path)
	if e != nil {
		bad(w, 404)
		return
	}
	defer f.Close()
	dir := filepath.Join(d.root, "Thumbs")
	cache := filepath.Join(dir, id+".jpg")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	hd := r.URL != nil && r.URL.Path == "/preview"
	if !hd && serveCached(w, cache) {
		return
	}
	thumbnailLock.Lock()
	locked := true
	defer func() {
		if locked {
			thumbnailLock.Unlock()
		}
	}()
	if r.Context().Err() != nil {
		return
	}
	if !hd && !missing(cache) {
		thumbnailLock.Unlock()
		locked = false
		if serveCached(w, cache) {
			return
		}
		thumbnailLock.Lock()
		locked = true
	}
	info, e := f.Stat()
	if e != nil || info.Size() > 96<<20 {
		bad(w, 415)
		return
	}
	cfg, format, e := image.DecodeConfig(f)
	if e != nil || cfg.Width <= 0 || cfg.Height <= 0 || cfg.Width > 65536 || cfg.Height > 65536 || int64(cfg.Width)*int64(cfg.Height) > 52000000 {
		bad(w, 415)
		return
	}
	orientation := 1
	if format == "jpeg" {
		header := make([]byte, min(256<<10, info.Size()))
		n, _ := f.ReadAt(header, 0)
		orientation = jpegOrientation(header[:n])
	}
	if _, e = f.Seek(0, io.SeekStart); e != nil {
		bad(w, 500)
		return
	}
	original, _, e := image.Decode(f)
	if e != nil {
		bad(w, 415)
		return
	}
	if r.Context().Err() != nil {
		return
	}
	edge, quality := 448, 81
	if hd {
		edge, quality = 2048, 87
	}
	scaled := fitPreview(original, orientation, edge)
	var b bytes.Buffer
	if jpeg.Encode(&b, scaled, &jpeg.Options{Quality: quality}) != nil {
		bad(w, 500)
		return
	}
	if !hd && os.MkdirAll(dir, 0700) == nil {
		// A failed cache write should not prevent viewing the photo.
		temp, e := os.CreateTemp(dir, "thumb-*.tmp")
		if e == nil {
			_, writeErr := temp.Write(b.Bytes())
			closeErr := temp.Close()
			if writeErr != nil || closeErr != nil || os.Rename(temp.Name(), cache) != nil {
				os.Remove(temp.Name())
			}
		}
	}
	thumbnailLock.Unlock()
	locked = false
	if r.Context().Err() != nil {
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Content-Length", strconv.Itoa(b.Len()))
	w.Write(b.Bytes())
}
func serveCached(w http.ResponseWriter, name string) bool {
	f, e := os.Open(name)
	if e != nil {
		return false
	}
	defer f.Close()
	s, e := f.Stat()
	if e != nil || s.Size() == 0 || s.Size() > 1<<20 {
		return false
	}
	w.Header().Set("Content-Type", "image/jpeg")
	io.Copy(w, f)
	return true
}
func makeThumb(src image.Image, rotation int) image.Image { return fitPreview(src, rotation, 448) }
func fitPreview(src image.Image, rotation, edge int) image.Image {
	w, h := src.Bounds().Dx(), src.Bounds().Dy()
	if m := max(w, h); m > edge {
		w = max(1, w*edge/m)
		h = max(1, h*edge/m)
	}
	out := image.NewRGBA(image.Rect(0, 0, w, h))
	draw.Draw(out, out.Bounds(), image.NewUniform(color.White), image.Point{}, draw.Src)
	draw.ApproxBiLinear.Scale(out, out.Bounds(), src, src.Bounds(), draw.Over, nil)
	if rotation < 2 || rotation > 8 {
		return out
	}
	rect := out.Bounds()
	if rotation >= 5 {
		rect = image.Rect(0, 0, h, w)
	}
	result := image.NewRGBA(rect)
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			i, j := x, y
			switch rotation {
			case 2:
				i = w - 1 - x
			case 3:
				i, j = w-1-x, h-1-y
			case 4:
				j = h - 1 - y
			case 5:
				i, j = y, x
			case 6:
				i, j = h-1-y, x
			case 7:
				i, j = h-1-y, w-1-x
			case 8:
				i, j = y, w-1-x
			}
			result.SetRGBA(i, j, out.RGBAAt(x, y))
		}
	}
	return result
}

// Inspect only the orientation field of the first JPEG EXIF directory.
func jpegOrientation(header []byte) int {
	for i := 2; i+4 <= len(header) && header[i] == 0xff; {
		mark := header[i+1]
		if mark == 0xda || mark == 0xd9 {
			return 1
		}
		end := i + 2 + int(binary.BigEndian.Uint16(header[i+2:]))
		if end <= i+4 || end > len(header) {
			return 1
		}
		segment := header[i+4 : end]
		i = end
		if mark != 0xe1 || !bytes.HasPrefix(segment, []byte("Exif\x00\x00")) || len(segment) < 14 {
			continue
		}
		t := segment[6:]
		var order binary.ByteOrder = binary.BigEndian
		if string(t[:2]) == "II" {
			order = binary.LittleEndian
		} else if string(t[:2]) != "MM" {
			return 1
		}
		if order.Uint16(t[2:]) != 42 {
			return 1
		}
		offset := int(order.Uint32(t[4:]))
		if offset < 8 || offset > len(t)-2 {
			return 1
		}
		n := int(order.Uint16(t[offset:]))
		offset += 2
		for k := 0; k < n && offset+12 <= len(t); k++ {
			entry := t[offset : offset+12]
			offset += 12
			if order.Uint16(entry) == 0x112 && order.Uint16(entry[2:]) == 3 && order.Uint32(entry[4:]) == 1 {
				return int(order.Uint16(entry[8:]))
			}
		}
	}
	return 1
}
