package main

import (
	"bytes"
	"context"
	"image/jpeg"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"syscall"
	"taodrive/internal/pool"
	"time"
)

func durable(file string, data []byte) error {
	f, e := os.CreateTemp(filepath.Dir(file), "save-*.tmp")
	if e != nil {
		return e
	}
	defer os.Remove(f.Name())
	_, e = f.Write(data)
	if e == nil {
		e = f.Sync()
	}
	if err := f.Close(); e == nil {
		e = err
	}
	if e != nil {
		return e
	}
	return os.Rename(f.Name(), file)
}
func (d *Drive) encoder() string {
	path := filepath.Join(d.programDir(), "tools", "ffmpeg.exe")
	if s, e := os.Stat(path); e == nil && s.Mode().IsRegular() {
		return path
	}
	return ""
}

var posterSlot = make(chan struct{}, 1)
var durationLine = regexp.MustCompile("Duration: ([0-9]+):([0-9]+):([0-9]+)[.]([0-9]{2})")

func (d *Drive) poster(parent context.Context, id, path string, foreground bool) bool {
	dir := filepath.Join(d.root, "Thumbs")
	dst := filepath.Join(dir, id+".jpg")
	if !missing(dst) {
		return true
	}
	tool := d.encoder()
	if tool == "" {
		return false
	}
	if foreground {
		select {
		case posterSlot <- struct{}{}:
		case <-parent.Done():
			return false
		case <-time.After(4 * time.Second):
			return !missing(dst)
		}
	} else {
		select {
		case posterSlot <- struct{}{}:
		default:
			return false
		}
	}
	defer func() { <-posterSlot }()
	if !missing(dst) {
		return true
	}
	if os.MkdirAll(dir, 0700) != nil {
		return false
	}
	ctx, cancel := context.WithTimeout(parent, 12*time.Second)
	defer cancel()
	frame := func(seek bool) ([]byte, string) {
		args := []string{"-nostdin", "-hide_banner", "-loglevel", "info", "-threads", "1", "-protocol_whitelist", "file", "-format_whitelist", "mov,matroska,webm,avi,mpegts,mpeg,flv,asf", "-i", path, "-map", "0:v:0", "-frames:v", "1", "-vf", "scale=384:384:force_original_aspect_ratio=decrease", "-an", "-sn", "-threads", "1", "-q:v", "4", "-vcodec", "mjpeg", "-f", "image2pipe", "pipe:1"}
		if seek {
			for i, arg := range args {
				if arg == "-i" {
					args = append(args[:i:i], append([]string{"-ss", "0.75"}, args[i:]...)...)
					break
				}
			}
		}
		cmd := exec.CommandContext(ctx, tool, args...)
		cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		var log bytes.Buffer
		cmd.Stderr = &log
		data, e := cmd.Output()
		if e != nil || len(data) == 0 || len(data) > 1<<20 {
			return nil, ""
		}
		return data, log.String()
	}
	data, details := frame(true)
	if len(data) == 0 && ctx.Err() == nil {
		data, details = frame(false)
	}
	if len(data) == 0 || missing(path) || ctx.Err() != nil {
		return false
	}
	if _, e := jpeg.DecodeConfig(bytes.NewReader(data)); e != nil {
		return false
	}
	if match := durationLine.FindStringSubmatch(details); len(match) > 0 {
		num := func(i int) int { n, _ := strconv.Atoi(match[i]); return n }
		ms := ((num(1)*60+num(2))*60+num(3))*1000 + num(4)*10
		_ = durable(filepath.Join(dir, id+".ms"), []byte(strconv.Itoa(ms)))
	}
	return durable(dst, data) == nil
}

type sink struct{ io.Writer }

func (sink) Header() http.Header { return http.Header{} }
func (sink) WriteHeader(int)     {}
func (d *Drive) prepare(x Item) {
	if !valid.MatchString(x.ID) {
		return
	}
	path := pool.Path(filepath.Join(d.root, "Archive", x.ID+".data"))
	if !missing(filepath.Join(d.root, "Thumbs", x.ID+".jpg")) || missing(path) {
		return
	}
	switch strings.ToLower(filepath.Ext(x.Name)) {
	case ".jpg", ".jpeg", ".gif", ".png", ".webp", ".bmp":
		d.thumbnail(sink{io.Discard}, &http.Request{}, x.ID, path)
	case ".mov", ".mp4", ".mkv", ".3gp", ".webm", ".avi", ".ts", ".m4v":
		d.poster(context.Background(), x.ID, path, false)
	default:
		return
	}
	if !missing(filepath.Join(d.root, "Thumbs", x.ID+".jpg")) {
		d.stats.created.Add(1)
	}
	time.Sleep(70 * time.Millisecond)
}
func (d *Drive) warmup() {
	// The single background worker yields to recent uploads.
	for {
		dir := filepath.Join(d.root, "Archive")
		list, _ := pool.Entries(dir)
		var count, total int64
		for _, f := range list {
			if strings.HasSuffix(f.Name(), ".data") {
				if st, e := f.Info(); e == nil {
					count++
					total += st.Size()
				}
			}
		}
		d.stats.count.Store(count)
		d.stats.size.Store(total)
		for _, f := range list {
			for !d.due("thumbHour") {
				select {
				case x := <-d.warm:
					d.prepare(x)
				case <-time.After(time.Minute):
				}
			}
			select {
			case x := <-d.warm:
				d.prepare(x)
			default:
			}
			id, ok := strings.CutSuffix(f.Name(), ".json")
			if !ok || !valid.MatchString(id) || !missing(filepath.Join(d.root, "Thumbs", id+".jpg")) {
				continue
			}
			if x, ok := pairItem(filepath.Join(dir, id), id); ok {
				d.prepare(x)
			}
		}
		tick := time.NewTimer(6 * time.Hour)
	wait:
		for {
			select {
			case x := <-d.warm:
				d.prepare(x)
			case <-tick.C:
				break wait
			}
		}
	}
}
