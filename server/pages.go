package main

import (
	"encoding/json"
	"net/http"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// One cache per authenticated account. Snapshots are rebuilt under this lock,
// never while writing the response over a slow connection.
type pages struct {
	sync.Mutex
	dirty          atomic.Uint64
	revision       uint64
	expires        time.Time
	index, compact []byte
	tag            string
	parts          map[string][]byte
}

// Content-defined page boundaries keep most page hashes stable across inserts.
// Bound large metadata rows too, so the phone can cache a page in one SQLite row.
func packRows[T any](parts map[string][]byte, rows []T, id func(T) string) ([]string, error) {
	keys := []string{}
	var add func([]T) error
	add = func(group []T) error {
		b, err := json.Marshal(group)
		if err != nil {
			return err
		}
		if len(b) > 384<<10 && len(group) > 1 {
			mid := len(group) / 2
			if err := add(group[:mid]); err != nil {
				return err
			}
			return add(group[mid:])
		}
		key := hash(b)
		parts[key] = b
		keys = append(keys, key)
		return nil
	}
	start := 0
	for i, x := range rows {
		n := i - start + 1
		if n >= 96 || n > 24 && strings.HasSuffix(id(x), "0") || i == len(rows)-1 {
			if err := add(rows[start : i+1]); err != nil {
				return nil, err
			}
			start = i + 1
		}
	}
	return keys, nil
}

func (d *Drive) pageData() (listedCatalog, error) {
	d.bins.RLock()
	defer d.bins.RUnlock()
	items, err := d.indexed(filepath.Join(d.root, "Archive"))
	if err != nil {
		return listedCatalog{}, err
	}
	// Keep /list ordering intact for older clients. Sort this independent slice.
	sort.Slice(items, func(i, j int) bool { return items[i].ID < items[j].ID })
	return d.makeCatalog(items)
}

func (d *Drive) refreshPages(p *pages, now time.Time, rev uint64) error {
	data, err := d.pageData()
	if err != nil {
		return err
	}
	parts := make(map[string][]byte)
	keys, err := packRows(parts, data.Items, func(x Listed) string { return x.ID })
	if err != nil {
		return err
	}
	bin, err := packRows(parts, data.Trash, func(x trashRow) string { return x.ID })
	if err != nil {
		return err
	}
	skipped, err := packRows(parts, data.Excluded, func(x string) string { return x })
	if err != nil {
		return err
	}
	info := map[string]any{"Pages": keys, "RetentionDays": data.RetentionDays, "Pending": data.Pending, "VideoPosters": data.VideoPosters,
		"TrashPages": bin, "ExcludedPages": skipped, "Format": 2}
	compact, err := json.Marshal(info)
	if err != nil {
		return err
	}
	delete(info, "TrashPages")
	delete(info, "ExcludedPages")
	delete(info, "Format")
	info["Trash"] = data.Trash
	info["Excluded"] = data.Excluded
	index, err := json.Marshal(info)
	if err != nil {
		return err
	}
	p.index, p.compact, p.tag = index, compact, "\""+hash(compact)+"\""
	p.parts, p.revision = parts, rev
	p.expires = now.Add(5 * time.Minute)
	if data.Pending > 0 {
		p.expires = now.Add(5 * time.Second)
	}
	for _, x := range data.Trash {
		if expiry := time.UnixMilli(x.ExpiresAt); expiry.Before(p.expires) {
			p.expires = expiry
		}
	}
	return nil
}
func (d *Drive) page(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	p := &d.pages
	p.Lock()
	var b []byte
	var tag string
	if key := q.Get("part"); key != "" {
		b = p.parts[key]
	} else {
		now := time.Now()
		rev := p.dirty.Load()
		if rev != p.revision || now.After(p.expires) || p.index == nil {
			if err := d.refreshPages(p, now, rev); err != nil {
				p.Unlock()
				bad(w, 503)
				return
			}
		}
		b = p.index
		if q.Get("format") == "2" {
			b = p.compact
			tag = p.tag
		}
	}
	p.Unlock()
	if len(b) == 0 {
		bad(w, 409)
		return
	}
	if tag != "" {
		w.Header().Set("X-Tao-Small-Put", "1")
		w.Header().Set("ETag", tag)
		if r.Header.Get("If-None-Match") == tag {
			w.WriteHeader(http.StatusNotModified)
			return
		}
	}
	w.Header().Set("Content-Type", "application/json")
	w.Write(b)
}
