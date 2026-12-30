package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	"io"
	"log"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"sync"
	"taodrive/internal/pool"
	"taodrive/internal/storage"
	"time"
)

const serviceBuild = 21

type Item struct {
	ID   string
	Name string
	Size int64
	When int64
}
type Drive struct {
	check           replicaJob
	originals       replicaJob
	admissionReview sync.Mutex
	pages           pages
	devices         map[string]device
	port            string
	users           *accounts // Only on the original library. Management uses local stdin.
	memberID        string
	disabled        bool // protected by mu
	indexMu         sync.Mutex
	encode          chan struct{}

	storage    *storage.Manager
	root, code string
	until      time.Time
	mu         sync.Mutex
	upload     sync.RWMutex
	lanes      [64]sync.Mutex
	stats      monitor
	warm       chan Item
	bins       sync.RWMutex
	catalog    Catalog
}

func token() string {
	b := make([]byte, 32)
	if _, e := rand.Read(b); e != nil {
		panic(e)
	}
	return hex.EncodeToString(b)
}
func hash(b []byte) string { return fmt.Sprintf("%x", sha256.Sum256(b)) }
func check(e error) {
	if e != nil {
		log.Fatal(e)
	}
}
func cert(dir string) tls.Certificate {
	path := filepath.Join(dir, "identity.pem")
	if _, e := os.Stat(path); os.IsNotExist(e) {
		k, e := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		check(e)
		c := &x509.Certificate{SerialNumber: big.NewInt(time.Now().UnixNano()), NotBefore: time.Now().Add(-24 * time.Hour), NotAfter: time.Now().AddDate(10, 0, 0), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, DNSNames: []string{"taodrive.local"}}
		der, e := x509.CreateCertificate(rand.Reader, c, c, &k.PublicKey, k)
		check(e)
		priv, e := x509.MarshalECPrivateKey(k)
		check(e)
		data := append(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: priv})...)
		check(os.WriteFile(path, data, 0600))
	}
	k, e := tls.LoadX509KeyPair(path, path)
	check(e)
	return k
}
func send(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(v)
}
func bad(w http.ResponseWriter, n int) { http.Error(w, http.StatusText(n), n) }

var valid = regexp.MustCompile("^[a-f0-9]{64}$")

func (d *Drive) auth(w http.ResponseWriter, r *http.Request) bool {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.disabled {
		bad(w, 403)
		return false
	}
	a := r.Header.Get("Authorization")
	if !strings.HasPrefix(a, "Bearer ") {
		bad(w, 401)
		return false
	}
	t := strings.TrimPrefix(a, "Bearer ")
	if r.URL.Path == "/pair" && r.Method == "POST" {
		if time.Now().Before(d.until) && d.code != "" && subtle.ConstantTimeCompare([]byte(t), []byte(d.code)) == 1 {
			if d.memberID != "" && r.Header.Get("X-Tao-Account") != d.memberID {
				// Older phones use the certificate alone as a cache key.
				bad(w, 426)
				return false
			}
			key := d.credential()
			if d.addDevice(key, r.URL.Query().Get("name")) != nil {
				bad(w, 500)
				return false
			}
			d.code = ""
			os.Remove(filepath.Join(d.root, "Pair.html"))
			send(w, map[string]string{"key": key})
			log.Print("设备已配对 / paired")
			return false
		}
		bad(w, 403)
		return false
	}
	return d.authorize(w, r)
}
func digest(path string) string {
	f, e := os.Open(path)
	if e != nil {
		return ""
	}
	defer f.Close()
	h := sha256.New()
	if _, e = io.Copy(h, f); e != nil {
		return ""
	}
	return hex.EncodeToString(h.Sum(nil))
}
func (d *Drive) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	if !d.auth(w, r) {
		return
	}
	if r.URL.Path == "/safety/originals" {
		if d.memberID != "" {
			bad(w, 403)
			return
		}
		d.originals.serve(w, r)
		return
	}
	if r.URL.Path == "/safety/job" {
		d.check.serve(w, r)
		return
	}
	switch r.URL.Path {
	case "/file", "/stream", "/thumb", "/preview", "/upload", "/verify", "/safety":
		heavyRequests.Add(1)
		defer func() { lastDemand.Store(time.Now().UnixMilli()); heavyRequests.Add(-1) }()
	}
	if r.Method == "GET" {
		switch r.URL.Path {
		case "/manifest":
			d.page(w, r)
			return
		case "/addresses":
			send(w, map[string]any{"hosts": addresses(d.port), "version": serviceBuild})
			return
		case "/updates":
			d.updates(w, r)
			return
		}
	}
	if r.Method == "POST" && r.URL.Path == "/safety" {
		var ids []string
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 65536)).Decode(&ids) != nil || len(ids) == 0 || len(ids) > 128 {
			bad(w, 400)
			return
		}
		if d.memberID != "" {
			// The original vault's second disk never proves a member has a backup.
			result := map[string]string{}
			for _, id := range ids {
				if !valid.MatchString(id) {
					continue
				}
				base := filepath.Join(d.root, "Archive", id)
				if missing(base + ".json") {
					result[id] = "absent"
				} else if digest(base+".data") != id {
					result[id] = "error"
				} else {
					result[id] = "single"
				}
			}
			send(w, result)
		} else if d.storage != nil {
			send(w, d.storage.Safety(ids, r.URL.Query().Get("fresh") == "1"))
		} else {
			bad(w, 503)
		}
		return
	}
	if r.Method == "POST" && r.URL.Path == "/organize" {
		d.organize(w, r)
		return
	}
	if r.URL.Path == "/storage" && d.memberID != "" {
		bad(w, 403)
		return
	}
	if r.URL.Path == "/storage" && d.storage != nil {
		d.storage.ServeHTTP(w, r)
		return
	}
	if r.Method == "POST" && (r.URL.Path == "/trash" || r.URL.Path == "/restore") {
		d.changeTrash(w, r)
		d.pages.dirty.Add(1)
		return
	}
	if r.Method == "POST" && r.URL.Path == "/sources" {
		d.bins.RLock()
		defer d.bins.RUnlock()
		d.recordSources(w, r)
		d.pages.dirty.Add(1)
		return
	}
	store := filepath.Join(d.root, "Archive")
	if r.URL.Path == "/list" && r.Method == "GET" {
		d.bins.RLock()
		defer d.bins.RUnlock()
		items, e := d.indexed(store)
		if e != nil {
			bad(w, 500)
			return
		}
		sort.Slice(items, func(i, j int) bool { return items[i].When > items[j].When })
		if r.URL.Query().Get("catalog") == "1" {
			d.catalogList(w, items)
			return
		}
		send(w, items)
		return
	}
	q := r.URL.Query()
	id := q.Get("id")
	if !valid.MatchString(id) {
		bad(w, 400)
		return
	}
	base := filepath.Join(store, id)
	file := pool.Path(base + ".data")
	part := base + ".part"
	if r.Method == "GET" && r.URL.Path == "/preview" {
		d.thumbnail(w, r, id, file)
		return
	}
	if r.Method == "GET" && r.URL.Path == "/thumb" {
		if q.Get("bin") == "1" {
			bin := filepath.Join(d.root, "Trash", id)
			t, ok := readDeletion(bin, id)
			if !ok || t.ExpiresAt <= time.Now().UnixMilli() {
				bad(w, 404)
				return
			}
			file = pool.Path(bin + ".data")
		}
		if q.Get("poster") == "1" {
			if _, e := os.Stat(file); e != nil {
				bad(w, 404)
				return
			}
			if !d.poster(r.Context(), id, file, true) {
				bad(w, 415)
				return
			}
			if ms, e := os.ReadFile(filepath.Join(d.root, "Thumbs", id+".ms")); e == nil && len(ms) < 16 {
				w.Header().Set("X-Tao-Duration", string(ms))
			}
		}
		d.thumbnail(w, r, id, file)
		return
	}
	if r.Method == "GET" && r.URL.Path == "/stream" {
		d.stream(w, r, file, id)
		return
	}
	if r.Method == "GET" && r.URL.Path == "/file" {
		f, e := os.Open(file)
		if e != nil {
			bad(w, 404)
			return
		}
		defer f.Close()
		w.Header().Set("Content-Type", "application/octet-stream")
		http.ServeContent(w, r, "media", time.Time{}, f)
		return
	}
	if r.Method == "GET" && r.URL.Path == "/verify" {
		if digest(file) != id {
			bad(w, 409)
			return
		}
		send(w, map[string]string{"verified": id})
		return
	}
	if r.URL.Path != "/upload" || (r.Method != "PUT" && r.Method != "GET") {
		bad(w, 404)
		return
	}
	size, e := strconv.ParseInt(q.Get("size"), 10, 64)
	name := q.Get("name")
	if e != nil || size < 1 || size > 1<<40 || len(name) < 1 || len(name) > 1024 {
		bad(w, 400)
		return
	}
	lane := &d.lanes[(int(id[0])*17+int(id[1]))%64]
	lane.Lock()
	defer lane.Unlock()
	d.upload.RLock()
	defer d.upload.RUnlock()
	if d.memberID == "" {
		if e := pool.Assign(id, size); e != nil {
			bad(w, 503)
			return
		}
	}
	file = pool.Path(base + ".data")
	part = pool.Path(part)
	bin := filepath.Join(d.root, "Trash", id)
	if !missing(bin+".stamp") || !missing(bin+".data") || !missing(bin+".json") ||
		(q.Get("scheduled") == "1" && !missing(bin+".skip")) {
		bad(w, 409)
		return
	}
	var n int64
	done := false
	if s, e := os.Lstat(file); e == nil {
		if !s.Mode().IsRegular() || s.Size() != size {
			bad(w, 409)
			return
		}
		done = true
		n = size
	} else if !os.IsNotExist(e) {
		bad(w, 503)
		return
	} else if s, e := os.Lstat(part); e == nil {
		if !s.Mode().IsRegular() || s.Size() > size {
			bad(w, 409)
			return
		}
		n = s.Size()
	} else if !os.IsNotExist(e) {
		bad(w, 503)
		return
	}
	var streamed string
	if !done && r.Method == "PUT" {
		off, e := strconv.ParseInt(q.Get("offset"), 10, 64)
		if e != nil || off != n || r.ContentLength <= 0 || r.ContentLength > streamMax || n+r.ContentLength > size {
			bad(w, 409)
			return
		}
		if n == 0 && r.ContentLength == size {
			h := sha256.New()
			r.Body = readCloser{io.TeeReader(r.Body, h), r.Body}
			defer r.Body.Close()
			delta, err := appendSegment(w, r, part, n)
			if err != nil || delta != size {
				bad(w, 500)
				return
			}
			n = delta
			streamed = hex.EncodeToString(h.Sum(nil))
		} else {
			delta, e := appendSegment(w, r, part, n)
			if e != nil || delta != r.ContentLength {
				bad(w, 500)
				return
			}
			n += delta
		}
	}
	if !done && n == size {
		if streamed == "" {
			streamed = digest(part)
		}
		// A read error is not evidence of a wrong digest. Retain the
		// contiguous upload so the next request can finish verification.
		if streamed == "" {
			bad(w, 503)
			return
		}
		if streamed != id {
			if err := rejectUpload(part, id); err != nil {
				log.Printf("无法隔离未通过校验的上传 %s，保留分块", id[:10])
				bad(w, 409)
				return
			}
			bad(w, 422)
			return
		}
		if publishPart(part, file) != nil {
			bad(w, 500)
			return
		}
		done = true
		log.Printf("已归档 / archived %s  %d bytes", id[:10], size)
	}
	if done {
		if _, e := os.Stat(base + ".json"); os.IsNotExist(e) {
			b, _ := json.Marshal(Item{id, name, size, time.Now().UnixMilli()})
			if durable(base+".json", b) != nil {
				bad(w, 500)
				return
			}
			d.pages.dirty.Add(1)
			d.stats.count.Add(1)
			d.stats.size.Add(size)
			select {
			case d.warm <- Item{id, name, size, time.Now().UnixMilli()}:
			default:
			}
		} else if e != nil {
			bad(w, 503)
			return
		}
	}
	if done && !missing(bin+".skip") {
		_ = os.Remove(bin + ".skip")
	}
	send(w, map[string]any{"offset": n, "done": done, "streamMax": streamMax})
}
func main() {
	exe, e := os.Executable()
	check(e)
	dir := filepath.Join(filepath.Dir(exe), "TaoVault")
	if len(os.Args) >= 2 && os.Args[1] == "--check-archive" {
		if len(os.Args) >= 3 && os.Args[2] != "" {
			dir = filepath.Clean(os.Args[2])
			if !strings.EqualFold(filepath.Base(dir), "TaoVault") {
				dir = filepath.Join(dir, "TaoVault")
			}
		}
		check(pool.Init(dir))
		check(audit(dir, os.Stdout))
		return
	}
	if _, err := os.Stat(filepath.Join(dir, "identity.pem")); os.IsNotExist(err) {
		if members, e := os.ReadDir(filepath.Join(filepath.Dir(dir), "TaoUsers")); e == nil && len(members) > 0 {
			log.Fatal("检测到用户库，缺少原服务身份。请先恢复原 TaoVault/identity.pem。")
		}
	}
	if _, err := os.Stat(filepath.Join(dir, "Archive")); err == nil {
		if _, err := os.Stat(filepath.Join(dir, "identity.pem")); os.IsNotExist(err) {
			entries, readErr := os.ReadDir(filepath.Join(dir, "Archive"))
			check(readErr)
			trash, _ := os.ReadDir(filepath.Join(dir, "Trash"))
			if len(entries) > 0 || len(trash) > 0 {
				log.Fatal("Existing archive has no identity.pem. Restore the original TaoVault folder before starting.")
			}
		}
	}
	check(os.MkdirAll(filepath.Join(dir, "Archive"), 0700))
	check(pool.Init(dir))
	k := cert(dir)
	d := &Drive{root: dir}
	d.port = "24483"
	d.encode = make(chan struct{}, 1)
	if b, e := os.ReadFile(filepath.Join(filepath.Dir(dir), "Port.txt")); e == nil {
		n, err := strconv.Atoi(strings.TrimSpace(string(b)))
		if err != nil || n < 24500 || n > 24599 {
			log.Fatal("独立空间端口应为 24500 到 24599")
		}
		d.port = strconv.Itoa(n)
	}
	listen := ":" + d.port
	local := len(os.Args) > 1 && os.Args[1] == "--local-test" || len(os.Args) == 3 && os.Args[1] == "--desktop" && os.Args[2] == "--local-test"
	if local {
		listen = "127.0.0.1:" + d.port
	}
	ln, e := net.Listen("tcp", listen)
	check(e)
	check(os.MkdirAll(filepath.Join(dir, "Trash"), 0700))
	d.sweepTrash(true)
	go d.maintainTrash()
	d.storage = storage.Start(dir, func(lock bool) {
		if lock {
			d.upload.Lock()
			d.bins.Lock()
			d.mu.Lock()
		} else {
			d.mu.Unlock()
			d.bins.Unlock()
			d.upload.Unlock()
		}
	})
	storage.YieldToForeground = yieldDisk
	d.initCheck(d.storage)
	d.users = newAccounts(d, hash(k.Certificate[0]), local)
	check(d.users.invite("owner"))
	log.Print("TaoDrive P2P / TCP " + d.port + ". Open TaoVault/Pair.html within 10 minutes. Keep running.")
	srv := http.Server{Handler: d.users, ReadHeaderTimeout: 8 * time.Second, ReadTimeout: 2 * time.Minute, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 16384}
	d.begin(&srv)
	err := srv.Serve(tls.NewListener(measuredListener{ln, &d.stats}, &tls.Config{Certificates: []tls.Certificate{k}, MinVersion: tls.VersionTLS12}))
	if err != http.ErrServerClosed {
		check(err)
	} else {
		<-d.stats.stopped
	}
}
