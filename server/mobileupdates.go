package main

import (
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// Only the local Windows console can change these pointers. Objects are
// immutable and selected solely from a validated channel + content ID.
type mobileRelease struct {
	Package, Name, Notes, SHA256 string
	Signature                    string `json:",omitempty"`
	Version                      int
	Size                         int64
}

func mobilePackage(channel string) string {
	switch channel {
	case "stable":
		return "cn.taodrive"
	case "preview":
		return "cn.taodrive.preview091"
	}
	return ""
}
func (d *Drive) updates(w http.ResponseWriter, r *http.Request) {
	dir := filepath.Join(d.programDir(), "Updates")
	q := r.URL.Query()
	channel := q.Get("channel")
	legacy := !q.Has("channel")
	if legacy {
		// Older clients have no package discriminator. Never guess a channel.
		b, e := os.ReadFile(filepath.Join(dir, "legacy-channel.txt"))
		if os.IsNotExist(e) {
			d.legacyUpdates(w, r)
			return
		}
		if e != nil {
			bad(w, 503)
			return
		}
		channel = strings.TrimSpace(string(b))
		if channel == "off" {
			send(w, map[string]int{"Version": 0})
			return
		}
	}
	pkg := mobilePackage(channel)
	extension, contentType := ".apk", "application/vnd.android.package-archive"
	windows := !legacy && channel == "windows"
	if windows {
		pkg, extension, contentType = "cn.taodrive.windows.x64", ".exe", "application/octet-stream"
	}
	if pkg == "" {
		bad(w, 400)
		return
	}
	data, err := os.ReadFile(filepath.Join(dir, channel+".json"))
	if os.IsNotExist(err) && !q.Has("get") {
		send(w, map[string]int{"Version": 0})
		return
	}
	var v mobileRelease
	if err != nil || len(data) > 65536 || json.Unmarshal(data, &v) != nil || v.Package != pkg || v.Version <= 0 || v.Size <= 0 || v.Size > 512<<20 || !valid.MatchString(v.SHA256) || (windows && (v.Size > 128<<20 || len(v.Signature) != 512)) {
		bad(w, 503)
		return
	}
	path := filepath.Join(dir, channel, v.SHA256+extension)
	st, e := os.Lstat(path)
	if e != nil || !st.Mode().IsRegular() || st.Size() != v.Size {
		bad(w, 503)
		return
	}
	if !q.Has("get") {
		send(w, v)
		return
	}
	if q.Get("get") != strconv.Itoa(v.Version) || (!legacy && q.Get("sha") != v.SHA256) {
		bad(w, 412)
		return
	}
	f, e := os.Open(path)
	if e != nil {
		bad(w, 503)
		return
	}
	defer f.Close()
	w.Header().Set("Content-Type", contentType)
	w.Header().Set("Cache-Control", "private, no-store")
	w.Header().Set("ETag", "\""+v.SHA256+"\"")
	heavyRequests.Add(1)
	defer func() { heavyRequests.Add(-1); lastDemand.Store(time.Now().UnixMilli()) }()
	http.ServeContent(w, r, channel+extension, st.ModTime(), f)
}
