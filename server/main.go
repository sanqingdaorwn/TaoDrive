package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"fmt"
	qr "github.com/skip2/go-qrcode"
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
	"taodrive/internal/storage"
	"time"
)

type Item struct {
	ID   string
	Name string
	Size int64
	When int64
}
type Drive struct {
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
	a := r.Header.Get("Authorization")
	if !strings.HasPrefix(a, "Bearer ") {
		bad(w, 401)
		return false
	}
	t := strings.TrimPrefix(a, "Bearer ")
	if r.URL.Path == "/pair" && r.Method == "POST" {
		if time.Now().Before(d.until) && d.code != "" && subtle.ConstantTimeCompare([]byte(t), []byte(d.code)) == 1 {
			key := token()
			if os.WriteFile(filepath.Join(d.root, "device"), []byte(hash([]byte(key))), 0600) != nil {
				bad(w, 500)
				return false
			}
			d.code = ""
			os.Remove(filepath.Join(d.root, "Pair.html"))
			send(w, map[string]string{"key": key})
			log.Print("手机已配对 / paired")
			return false
		}
		bad(w, 403)
		return false
	}
	b, e := os.ReadFile(filepath.Join(d.root, "device"))
	if e != nil || subtle.ConstantTimeCompare(b, []byte(hash([]byte(t)))) != 1 {
		bad(w, 401)
		return false
	}
	return true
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
	if r.URL.Path == "/storage" && d.storage != nil {
		d.storage.ServeHTTP(w, r)
		return
	}
	if r.Method == "POST" && (r.URL.Path == "/trash" || r.URL.Path == "/restore") {
		d.changeTrash(w, r)
		return
	}
	if r.Method == "POST" && r.URL.Path == "/sources" {
		d.bins.RLock()
		defer d.bins.RUnlock()
		d.recordSources(w, r)
		return
	}
	store := filepath.Join(d.root, "Archive")
	if r.URL.Path == "/list" && r.Method == "GET" {
		d.bins.RLock()
		defer d.bins.RUnlock()
		files, e := os.ReadDir(store)
		if e != nil {
			bad(w, 500)
			return
		}
		items := []Item{}
		for _, f := range files {
			if !strings.HasSuffix(f.Name(), ".json") {
				continue
			}
			b, e := os.ReadFile(filepath.Join(store, f.Name()))
			var x Item
			if e == nil && json.Unmarshal(b, &x) == nil && valid.MatchString(x.ID) {
				if s, e := os.Stat(filepath.Join(store, x.ID+".data")); e == nil && s.Size() == x.Size {
					items = append(items, x)
				}
			}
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
	file := base + ".data"
	part := base + ".part"
	if r.Method == "GET" && r.URL.Path == "/thumb" {
		if q.Get("bin") == "1" {
			bin := filepath.Join(d.root, "Trash", id)
			t, ok := readDeletion(bin, id)
			if !ok || t.ExpiresAt <= time.Now().UnixMilli() {
				bad(w, 404)
				return
			}
			file = bin + ".data"
		}
		if q.Get("poster") == "1" {
			if _, e := os.Stat(file); e != nil {
				bad(w, 404)
				return
			}
			if !d.poster(id, file, true) {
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
	bin := filepath.Join(d.root, "Trash", id)
	if !missing(bin+".stamp") || !missing(bin+".data") || !missing(bin+".json") ||
		(q.Get("scheduled") == "1" && !missing(bin+".skip")) {
		bad(w, 409)
		return
	}
	var n int64
	done := false
	if s, e := os.Stat(file); e == nil {
		if s.Size() != size {
			bad(w, 409)
			return
		}
		done = true
		n = size
	} else if s, e := os.Stat(part); e == nil {
		n = s.Size()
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
		if streamed != id {
			os.Remove(part)
			bad(w, 422)
			return
		}
		if os.Rename(part, file) != nil {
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
			d.stats.count.Add(1)
			d.stats.size.Add(size)
			select {
			case d.warm <- Item{id, name, size, time.Now().UnixMilli()}:
			default:
			}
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
		check(audit(dir, os.Stdout))
		return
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
	k := cert(dir)
	d := &Drive{root: dir, code: token(), until: time.Now().Add(10 * time.Minute)}
	listen := ":24483"
	if len(os.Args) > 1 && os.Args[1] == "--local-test" {
		listen = "127.0.0.1:24483"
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
	ips, _ := net.Interfaces()
	var lan, v6 []string
	for _, i := range ips {
		if i.Flags&net.FlagUp == 0 {
			continue
		}
		aa, _ := i.Addrs()
		for _, a := range aa {
			ip, _, _ := net.ParseCIDR(a.String())
			if !ip.IsGlobalUnicast() {
				continue
			}
			s := net.JoinHostPort(ip.String(), "24483")
			if ip.To4() != nil && ip.IsPrivate() {
				lan = append(lan, s)
			} else if ip.To4() == nil && ip[0]&0xe0 == 0x20 && !strings.HasPrefix(s, "[2001:0:") {
				v6 = append(v6, s)
			}
		}
	}
	if len(v6) > 6 {
		v6 = v6[:6]
	}
	hosts := append(lan, v6...)
	if listen != ":24483" {
		hosts = append([]string{listen}, hosts...)
	}
	if len(hosts) == 0 {
		hosts = []string{"127.0.0.1:24483"}
	}
	b, _ := json.Marshal(map[string]any{"pin": hash(k.Certificate[0]), "hosts": hosts, "pair": d.code})
	img, e := qr.Encode(string(b), qr.Medium, 600)
	check(e)
	page := "<meta charset=utf-8><title>桃夭云盘</title><style>body{text-align:center;background:#f0f6f4;color:#154638;font:18px Microsoft YaHei;padding:4vh}img{width:min(60vh,92vw);border-radius:16px}</style><h1>桃夭云盘 · 连接手机</h1><p>用桃夭云盘扫码。10 分钟内有效，配对后旧手机将失效。请勿分享。</p><img src='data:image/png;base64," + base64.StdEncoding.EncodeToString(img) + "'><p>仅限直连 · 归档端口 TCP 24483 · 保持服务窗口运行</p>"
	check(os.WriteFile(filepath.Join(dir, "Pair.html"), []byte(page), 0600))
	time.AfterFunc(10*time.Minute, func() { os.Remove(filepath.Join(dir, "Pair.html")) })
	log.Print("TaoDrive P2P / TCP 24483. Open TaoVault/Pair.html within 10 minutes. Keep running.")
	log.Print(hosts)
	srv := http.Server{Handler: d, ReadHeaderTimeout: 8 * time.Second, ReadTimeout: 2 * time.Minute, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 16384}
	d.begin(&srv)
	err := srv.Serve(tls.NewListener(measuredListener{ln, &d.stats}, &tls.Config{Certificates: []tls.Certificate{k}, MinVersion: tls.VersionTLS12}))
	if err != http.ErrServerClosed {
		check(err)
	} else {
		<-d.stats.stopped
	}
}
