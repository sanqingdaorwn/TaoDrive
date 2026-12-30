package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

type pages struct {
	sync.Mutex
	dirty    atomic.Uint64
	revision uint64
	expires  time.Time
	index    []byte
	parts    map[string][]byte
}
type response struct {
	bytes.Buffer
	status int
}

func (x *response) Header() http.Header { return http.Header{} }
func (x *response) WriteHeader(n int)   { x.status = n }
func (d *Drive) page(w http.ResponseWriter, r *http.Request) {
	p := &d.pages
	p.Lock()
	var b []byte
	if key := r.URL.Query().Get("part"); key != "" {
		b = p.parts[key]
	} else {
		now := time.Now()
		rev := p.dirty.Load()
		if rev != p.revision || now.After(p.expires) || p.index == nil {
			req := r.Clone(r.Context())
			req.URL.Path = "/list"
			req.URL.RawQuery = "catalog=1"
			output := new(response)
			d.ServeHTTP(output, req)
			var payload struct {
				Items                  []Listed
				Trash                  []trashRow
				Excluded               []string
				Pending, RetentionDays int
				VideoPosters           bool
			}
			if output.status >= 400 || json.Unmarshal(output.Bytes(), &payload) != nil {
				p.Unlock()
				bad(w, 503)
				return
			}
			// Content-defined boundaries keep unchanged pages stable across inserts.
			sort.Slice(payload.Items, func(i, j int) bool { return payload.Items[i].ID < payload.Items[j].ID })
			parts := map[string][]byte{}
			keys := []string{}
			var group []Listed
			for i, row := range payload.Items {
				group = append(group, row)
				if len(group) >= 96 || len(group) > 24 && strings.HasSuffix(row.ID, "0") || i == len(payload.Items)-1 {
					data, _ := json.Marshal(group)
					key := hash(data)
					keys = append(keys, key)
					parts[key] = data
					group = nil
				}
			}
			p.index, _ = json.Marshal(map[string]any{"Pages": keys, "Trash": payload.Trash, "Excluded": payload.Excluded, "Pending": payload.Pending, "RetentionDays": payload.RetentionDays, "VideoPosters": payload.VideoPosters})
			p.revision = rev
			p.parts = parts
			p.expires = now.Add(5 * time.Minute)
			if payload.Pending > 0 {
				p.expires = now.Add(5 * time.Second)
			}
		}
		b = p.index
	}
	p.Unlock()
	if len(b) == 0 {
		bad(w, 409)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Write(b)
}
