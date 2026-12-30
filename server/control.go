package main

import (
	"crypto/subtle"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

type device struct {
	ID, Name, Address string
	Seen              int64
}

func (d *Drive) devicePath(id string) string { return filepath.Join(d.root, "Devices", id+".json") }
func (d *Drive) authorize(w http.ResponseWriter, r *http.Request) bool {
	id := hash([]byte(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")))
	legacy, _ := os.ReadFile(filepath.Join(d.root, "device"))
	primary := subtle.ConstantTimeCompare(legacy, []byte(id)) == 1
	if !primary {
		if _, e := os.Stat(d.devicePath(id)); e != nil {
			bad(w, 401)
			return false
		}
	}
	if d.devices == nil {
		d.devices = map[string]device{}
	}
	x, known := d.devices[id]
	now := time.Now().UnixMilli()
	if !known || now-x.Seen >= 30000 {
		if !known {
			if b, e := os.ReadFile(d.devicePath(id)); e == nil {
				json.Unmarshal(b, &x)
			}
		}
		x.ID = id
		if x.Name == "" {
			x.Name = "已配对手机"
		}
		x.Address, _, _ = net.SplitHostPort(r.RemoteAddr)
		if !known || now-x.Seen >= 600000 {
			if f, e := os.OpenFile(filepath.Join(d.root, "Access.log"), os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0600); e == nil {
				fmt.Fprintf(f, "%s   %s   %s\n", time.Now().Format("2006-01-02 15:04"), id[:10], x.Address)
				f.Close()
			}
		}
		x.Seen = now
		d.devices[id] = x
		if !primary {
			b, _ := json.Marshal(x)
			_ = durable(d.devicePath(id), b)
		}
	}
	return true
}
func (d *Drive) addDevice(key, name string) error {
	id := hash([]byte(key))
	if len(name) > 80 {
		name = ""
	}
	if name == "" {
		name = "手机 " + id[:6]
	}
	b, _ := json.Marshal(device{ID: id, Name: name, Seen: time.Now().UnixMilli()})
	if _, e := os.Stat(filepath.Join(d.root, "device")); d.memberID == "" && os.IsNotExist(e) {
		return durable(filepath.Join(d.root, "device"), []byte(id))
	}
	if e := os.MkdirAll(filepath.Join(d.root, "Devices"), 0700); e != nil {
		return e
	}
	return durable(d.devicePath(id), b)
}
func (d *Drive) members() []device {
	d.mu.Lock()
	defer d.mu.Unlock()
	out := []device{}
	if b, e := os.ReadFile(filepath.Join(d.root, "device")); e == nil && valid.Match(b) {
		out = append(out, device{ID: string(b), Name: "主设备"})
	}
	rows, _ := os.ReadDir(filepath.Join(d.root, "Devices"))
	for _, r := range rows {
		id := strings.TrimSuffix(r.Name(), ".json")
		if !valid.MatchString(id) {
			continue
		}
		data, e := os.ReadFile(d.devicePath(id))
		var x device
		if e == nil && json.Unmarshal(data, &x) == nil && x.ID == id {
			out = append(out, x)
		}
	}
	for i, x := range out {
		if seen, ok := d.devices[x.ID]; ok {
			out[i] = seen
		}
		out[i].ID = x.ID[:12]
	}
	return out
}
func (d *Drive) revoke(prefix string) error {
	if len(prefix) != 12 {
		return fmt.Errorf("设备编号无效")
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	file := filepath.Join(d.root, "device")
	if b, e := os.ReadFile(file); e == nil && strings.HasPrefix(string(b), prefix) {
		delete(d.devices, string(b))
		return os.Remove(file)
	}
	rows, _ := os.ReadDir(filepath.Join(d.root, "Devices"))
	for _, r := range rows {
		if strings.HasPrefix(r.Name(), prefix) && valid.MatchString(strings.TrimSuffix(r.Name(), ".json")) {
			delete(d.devices, strings.TrimSuffix(r.Name(), ".json"))
			return os.Remove(filepath.Join(d.root, "Devices", r.Name()))
		}
	}
	return fmt.Errorf("设备未找到")
}
func addresses(port string) []string {
	var local, public []string
	aa, _ := net.InterfaceAddrs()
	for _, a := range aa {
		ip, _, _ := net.ParseCIDR(a.String())
		if !ip.IsGlobalUnicast() {
			continue
		}
		h := net.JoinHostPort(ip.String(), port)
		if ip.To4() != nil && ip.IsPrivate() {
			local = append(local, h)
		} else if ip.To4() == nil && ip[0]&0xe0 == 0x20 && !strings.HasPrefix(h, "[2001:0:") {
			public = append(public, h)
		}
	}
	return append(local[:min(6, len(local))], public[:min(6, len(public))]...)
}

type limiter struct {
	sync.Mutex
	rate int64
	next time.Time
}

func (l *limiter) set(value string) {
	n, e := strconv.Atoi(value)
	if e != nil || n < 0 || n > 10000 {
		return
	}
	l.Lock()
	l.rate = int64(n) * 1000000
	l.next = time.Now()
	l.Unlock()
}
func (l *limiter) wait(n int) {
	l.Lock()
	if l.rate == 0 {
		l.Unlock()
		return
	}
	now := time.Now()
	if now.After(l.next) {
		l.next = now
	}
	until := l.next
	l.next = l.next.Add(time.Second * time.Duration(n) / time.Duration(l.rate))
	l.Unlock()
	if until.After(now) {
		time.Sleep(time.Until(until))
	}
}
