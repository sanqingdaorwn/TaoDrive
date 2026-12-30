package main

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"taodrive/internal/pool"
	"time"
)

var policy struct {
	sync.RWMutex
	fields map[string]int
}

func (d *Drive) applyPolicy() {
	b, _ := os.ReadFile(filepath.Join(filepath.Dir(d.root), "Policy.json"))
	next := map[string]int{}
	if len(b) > 0 && json.Unmarshal(b, &next) != nil {
		log.Print("策略配置损坏")
		return
	}
	policy.Lock()
	policy.fields = next
	policy.Unlock()
	d.stats.inbound.set(strconv.Itoa(next["in"]))
	d.stats.outbound.set(strconv.Itoa(next["out"]))
}
func option(key string) int { policy.RLock(); defer policy.RUnlock(); return policy.fields[key] }
func (d *Drive) due(key string) bool {
	hour := option(key)
	return hour <= 0 || hour == 1+time.Now().Hour()
}
func (d *Drive) rotate() {
	if n := option("keep"); n > 0 {
		if e := d.storage.Rotate(n); e != nil {
			log.Print("历史版本整理失败 ", e)
		} else {
			log.Print("已整理历史版本，旧资料在 Retired 目录")
		}
	}
}
func (d *Drive) legacyUpdates(w http.ResponseWriter, r *http.Request) {
	dir := filepath.Join(d.programDir(), "Updates")
	entries, _ := os.ReadDir(dir)
	v := 9
	for _, e := range entries {
		var code int
		if _, err := fmt.Sscanf(e.Name(), "TaoDrive-%d.apk", &code); err == nil && code > v && e.Name() == fmt.Sprintf("TaoDrive-%d.apk", code) && !e.IsDir() {
			v = code
		}
	}
	if r.URL.Query().Get("get") == strconv.Itoa(v) && v > 9 {
		http.ServeFile(w, r, filepath.Join(dir, fmt.Sprintf("TaoDrive-%d.apk", v)))
		return
	}
	send(w, map[string]int{"Version": v})
}
func (d *Drive) organize(w http.ResponseWriter, r *http.Request) {
	var q struct {
		IDs                []string
		Action, Name, From string
	}
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 2<<20)).Decode(&q) != nil || len(q.IDs) < 1 || len(q.IDs) > 16000 {
		bad(w, 400)
		return
	}
	name := strings.TrimSpace(q.Name)
	if name == "" || strings.ContainsAny(name, "\x00\r\n\\:*?\"<>|") || len(name) > 220 || strings.Contains(name, "..") {
		bad(w, 400)
		return
	}
	d.upload.Lock()
	defer d.upload.Unlock()
	d.bins.Lock()
	defer d.bins.Unlock()
	defer d.pages.dirty.Add(1)
	for _, id := range q.IDs {
		if !valid.MatchString(id) || missing(filepath.Join(d.root, "Archive", id+".json")) {
			bad(w, 404)
			return
		}
	}
	if q.Action == "rename" && len(q.IDs) == 1 && !strings.Contains(name, "/") {
		base := filepath.Join(d.root, "Archive", q.IDs[0])
		x, ok := pairItem(base, q.IDs[0])
		if !ok {
			bad(w, 404)
			return
		}
		x.Name = name
		b, _ := json.Marshal(x)
		if durable(base+".json", b) != nil {
			bad(w, 500)
			return
		}
	} else if q.Action == "copy" || q.Action == "move" {
		c := &d.catalog
		c.Lock()
		defer c.Unlock()
		if d.loadCatalog() != nil {
			bad(w, 500)
			return
		}
		next := map[string]Source{}
		for k, v := range c.Sources {
			next[k] = v
		}
		for _, id := range q.IDs {
			row := next[id]
			folders := []string{name}
			for _, f := range row.Folders {
				if f != name && (q.Action != "move" || (q.From != "" && f != q.From)) {
					folders = append(folders, f)
				}
			}
			row.Organized = true
			row.Folders = folders
			next[id] = row
		}
		if d.saveCatalog(next) != nil {
			bad(w, 500)
			return
		}
		c.Sources = next
	} else {
		bad(w, 400)
		return
	}
	send(w, map[string]int{"Changed": len(q.IDs)})
}

type playbackJob struct {
	seen    atomic.Int64
	through atomic.Int64
	failed  atomic.Bool
	total   int64
}

var transcoding sync.Map // one active conversion per file; no media payloads
func (j *playbackJob) update(w http.ResponseWriter) {
	j.seen.Store(time.Now().UnixMilli())
	size := int64(0)
	if j.failed.Load() {
		size = -1
	}
	send(w, map[string]int64{"Size": size, "Through": j.through.Load(), "Duration": j.total})
}

// A client polls every 1.25 s while waiting. Don't tie up the encoder for
// the rest of a long movie when the user has already left the player.
func (j *playbackJob) encode(ctx context.Context, cancel context.CancelFunc, cmd *exec.Cmd) error {
	out, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	if err = cmd.Start(); err != nil {
		return err
	}
	done := make(chan struct{})
	defer close(done)
	go func() {
		tick := time.NewTicker(4 * time.Second)
		defer tick.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-done:
				return
			case <-tick.C:
				if closing.Load() || time.Since(time.UnixMilli(j.seen.Load())) > 32*time.Second {
					cancel()
					return
				}
			}
		}
	}()
	scanner := bufio.NewScanner(out)
	for scanner.Scan() {
		if value, ok := strings.CutPrefix(scanner.Text(), "out_time_us="); ok {
			if us, e := strconv.ParseInt(value, 10, 64); e == nil && us >= 0 {
				j.through.Store(us / 1000)
			}
		}
	}
	if scanner.Err() != nil {
		cancel()
	}
	return cmd.Wait()
}

func (d *Drive) stream(w http.ResponseWriter, r *http.Request, path, id string) {
	h := r.URL.Query().Get("h")
	if (h != "1080" && h != "720" && h != "480") || missing(path) || d.encoder() == "" {
		bad(w, 404)
		return
	}
	dir := filepath.Join(d.root, "Streams")
	if os.MkdirAll(dir, 0700) != nil {
		bad(w, 500)
		return
	}
	file := filepath.Join(dir, id+"-"+h+".mp4")
	if st, e := os.Stat(file); e == nil {
		if r.URL.Query().Has("prepare") {
			send(w, map[string]any{"Size": st.Size()})
			return
		}
		_ = os.Chtimes(file, time.Now(), time.Now())
		http.ServeFile(w, r, file)
		return
	}
	if !r.URL.Query().Has("prepare") {
		bad(w, 404)
		return
	}
	if value, ok := transcoding.Load(file); ok {
		job := value.(*playbackJob)
		job.update(w)
		if job.failed.Load() {
			transcoding.CompareAndDelete(file, job)
		}
		return
	}
	select {
	case d.encode <- struct{}{}:
	default:
		send(w, map[string]any{"Size": 0, "Queued": true})
		return
	}
	// An earlier worker may have completed just before the slot became available.
	if st, e := os.Stat(file); e == nil && st.Size() > 0 {
		<-d.encode
		send(w, map[string]any{"Size": st.Size()})
		return
	}
	job := &playbackJob{}
	if meta, e := os.ReadFile(filepath.Join(d.root, "Thumbs", id+".ms")); e == nil && len(meta) < 16 {
		job.total, _ = strconv.ParseInt(strings.TrimSpace(string(meta)), 10, 64)
	}
	job.seen.Store(time.Now().UnixMilli())
	if value, loaded := transcoding.LoadOrStore(file, job); loaded {
		<-d.encode
		value.(*playbackJob).update(w)
		return
	}
	go func() {
		defer func() { <-d.encode }()
		tmp := file + ".partial"
		defer os.Remove(tmp)
		ctx, cancel := context.WithTimeout(context.Background(), 90*time.Minute)
		defer cancel()
		scale := "scale=w='min(iw," + map[string]string{"1080": "1920", "720": "1280", "480": "854"}[h] + ")':h='min(ih," + h + ")':force_original_aspect_ratio=decrease:force_divisible_by=2"
		cmd := exec.CommandContext(ctx, d.encoder(), "-nostdin", "-loglevel", "error", "-nostats", "-progress", "pipe:1", "-y", "-protocol_whitelist", "file", "-format_whitelist", "mov,matroska,webm,avi,mpegts,mpeg,flv,asf", "-i", path, "-vf", scale, "-threads", "2", "-c:v", "libx264", "-preset", "veryfast", "-crf", "25", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", "-f", "mp4", tmp)
		cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		err := job.encode(ctx, cancel, cmd)
		if ctx.Err() != nil {
			transcoding.CompareAndDelete(file, job)
			return
		}
		st, statErr := os.Stat(tmp)
		if err != nil || statErr != nil || st.Size() <= 0 || missing(path) || os.Rename(tmp, file) != nil {
			job.failed.Store(true)
			time.AfterFunc(time.Minute, func() { transcoding.CompareAndDelete(file, job) })
			return
		}
		transcoding.CompareAndDelete(file, job)
	}()
	send(w, map[string]int{"Size": 0})
}
func (d *Drive) cleanStreams() {
	dir := filepath.Join(d.root, "Streams")
	for {
		entries, _ := os.ReadDir(dir)
		for _, f := range entries {
			id, _, ok := strings.Cut(f.Name(), "-")
			if !ok || !valid.MatchString(id) {
				continue
			}
			if st, e := f.Info(); e == nil && (time.Since(st.ModTime()) > 24*time.Hour || missing(pool.Path(filepath.Join(d.root, "Archive", id+".data")))) {
				_ = os.Remove(filepath.Join(dir, f.Name()))
			}
		}
		time.Sleep(time.Hour)
	}
}
