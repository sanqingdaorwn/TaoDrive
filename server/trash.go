package main

import (
	"encoding/json"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"taodrive/internal/pool"
	"time"
)

const retention = 30 * 24 * time.Hour

type deletion struct {
	ID                   string
	DeletedAt, ExpiresAt int64
}
type trashRow struct {
	Item
	DeletedAt, ExpiresAt int64
	Source
}
type change struct {
	ID              string
	When, DeletedAt int64
}

func missing(path string) bool {
	_, err := os.Lstat(pool.Path(path))
	return os.IsNotExist(err)
}
func pairItem(base, id string) (Item, bool) {
	var item Item
	b, err := os.ReadFile(base + ".json")
	if err != nil || json.Unmarshal(b, &item) != nil || item.ID != id || item.Size < 1 {
		return item, false
	}
	s, err := os.Lstat(pool.Path(base + ".data"))
	return item, err == nil && s.Mode().IsRegular() && s.Size() == item.Size
}
func readDeletion(base, id string) (deletion, bool) {
	var t deletion
	b, err := os.ReadFile(base + ".stamp")
	if err != nil || json.Unmarshal(b, &t) != nil {
		return t, false
	}
	return t, t.ID == id && t.DeletedAt > 0 &&
		t.ExpiresAt > t.DeletedAt && t.ExpiresAt-t.DeletedAt == retention.Milliseconds()
}
func markDeletion(base, id string) bool {
	now := time.Now()
	b, _ := json.Marshal(deletion{id, now.UnixMilli(), now.Add(retention).UnixMilli()})
	f, err := os.CreateTemp(filepath.Dir(base), "pending-*.tmp")
	if err != nil {
		return false
	}
	defer os.Remove(f.Name())
	_, err = f.Write(b)
	if err == nil {
		err = f.Sync()
	}
	closeErr := f.Close()
	return err == nil && closeErr == nil && missing(base+".stamp") && os.Rename(f.Name(), base+".stamp") == nil
}

// The .data rename commits a move. A restart can undo an interrupted
// metadata rename by looking at which directory owns the sole .data file.
func movePair(src, dst string) bool {
	if !missing(dst+".json") || !missing(dst+".data") || os.Rename(src+".json", dst+".json") != nil {
		return false
	}
	if os.Rename(pool.Path(src+".data"), pool.Path(dst+".data")) != nil {
		if missing(src + ".json") {
			_ = os.Rename(dst+".json", src+".json")
		}
		return false
	}
	return true
}
func (d *Drive) moveOne(req change, restore bool) bool {
	id := req.ID
	a := filepath.Join(d.root, "Archive", id)
	b := filepath.Join(d.root, "Trash", id)
	active, live := pairItem(a, id)
	t, marked := readDeletion(b, id)
	saved, trashed := pairItem(b, id)
	if restore {
		if live && missing(b+".data") {
			return active.When == req.When
		}
		if !marked || !trashed || saved.When != req.When || req.DeletedAt != t.DeletedAt ||
			time.Now().UnixMilli() >= t.ExpiresAt || !movePair(b, a) {
			return false
		}
		_ = os.Remove(b + ".stamp")
		_ = os.Remove(b + ".skip")
		d.stats.count.Add(1)
		d.stats.size.Add(saved.Size)
		return true
	}
	if trashed && marked && missing(a+".data") {
		return saved.When == req.When
	}
	if !live || active.When != req.When || !missing(b+".data") || !missing(b+".json") ||
		!missing(b+".stamp") || !markDeletion(b, id) {
		return false
	}
	if !movePair(a, b) {
		if _, ok := pairItem(a, id); ok {
			_ = os.Remove(b + ".stamp")
		}
		return false
	}
	d.stats.count.Add(-1)
	d.stats.size.Add(-active.Size)
	return true
}
func (d *Drive) changeTrash(w http.ResponseWriter, r *http.Request) {
	var batch []change
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 128<<10))
	restore := r.URL.Path == "/restore"
	if err != nil || json.Unmarshal(data, &batch) != nil || len(batch) == 0 || len(batch) > 256 {
		bad(w, 400)
		return
	}
	seen := map[string]bool{}
	for _, req := range batch {
		if !valid.MatchString(req.ID) || seen[req.ID] || req.When <= 0 || restore != (req.DeletedAt > 0) {
			bad(w, 400)
			return
		}
		seen[req.ID] = true
	}
	d.upload.Lock()
	d.bins.Lock()
	failed := []string{}
	for _, req := range batch {
		if !d.moveOne(req, restore) {
			failed = append(failed, req.ID)
		}
	}
	d.bins.Unlock()
	d.upload.Unlock()
	send(w, map[string]any{"Changed": len(batch) - len(failed), "Failed": failed})
}

// Deleted IDs stay excluded from scheduled backup even after expiry.
// An explicit new upload after expiry removes the hash-only .skip file.
func (d *Drive) trashList() ([]trashRow, []string, error) {
	rows := []trashRow{}
	excluded := []string{}
	dir := filepath.Join(d.root, "Trash")
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, nil, err
	}
	now := time.Now().UnixMilli()
	for _, f := range entries {
		ext := filepath.Ext(f.Name())
		id := strings.TrimSuffix(f.Name(), ext)
		if !valid.MatchString(id) {
			continue
		}
		if ext == ".skip" {
			excluded = append(excluded, id)
			continue
		}
		if ext != ".stamp" {
			continue
		}
		base := filepath.Join(dir, id)
		t, ok := readDeletion(base, id)
		if !ok || t.ExpiresAt <= now {
			excluded = append(excluded, id)
			continue
		}
		item, ok := pairItem(base, id)
		if !ok {
			excluded = append(excluded, id)
			continue
		}
		rows = append(rows, trashRow{Item: item, DeletedAt: t.DeletedAt, ExpiresAt: t.ExpiresAt})
	}
	return rows, excluded, nil
}

func repairMove(a, b, id string) {
	// Never overwrite a conflicting copy, even when its size is wrong.
	src, dst := a, b
	if missing(b+".data") && !missing(a+".data") {
		src, dst = b, a
	}
	if !missing(src+".data") || missing(dst+".data") {
		return
	}
	if missing(dst+".json") && !missing(src+".json") {
		if err := os.Rename(src+".json", dst+".json"); err != nil {
			return
		}
	}
	if dst == a && missing(b+".json") {
		if _, ok := pairItem(a, id); ok {
			_ = os.Remove(b + ".stamp")
		}
	}
}

func (d *Drive) sweepTrash(startup bool) {
	dir := filepath.Join(d.root, "Trash")
	entries, err := os.ReadDir(dir)
	if err != nil {
		log.Print("Trash unavailable: ", err)
		return
	}
	expired := []string{}
	for _, f := range entries {
		id, found := strings.CutSuffix(f.Name(), ".stamp")
		if !found || !valid.MatchString(id) {
			continue
		}
		b := filepath.Join(dir, id)
		t, ok := readDeletion(b, id)
		if !ok {
			continue
		}
		if startup {
			repairMove(filepath.Join(d.root, "Archive", id), b, id)
		}
		if time.Now().UnixMilli() >= t.ExpiresAt {
			expired = append(expired, id)
		}
	}
	for len(expired) > 0 {
		n := min(256, len(expired))
		d.purgeExpired(expired[:n])
		expired = expired[n:]
	}
}
func (d *Drive) purgeExpired(ids []string) {
	d.upload.Lock()
	defer d.upload.Unlock()
	d.bins.Lock()
	defer d.bins.Unlock()
	c := &d.catalog
	c.Lock()
	defer c.Unlock()
	if d.loadCatalog() != nil {
		return
	}
	removed := []string{}
	for _, id := range ids {
		a := filepath.Join(d.root, "Archive", id)
		b := filepath.Join(d.root, "Trash", id)
		t, ok := readDeletion(b, id)
		if !ok || time.Now().UnixMilli() < t.ExpiresAt || !missing(a+".data") || !missing(a+".json") {
			continue
		}
		if !missing(b + ".data") {
			if _, ok := pairItem(b, id); !ok {
				continue
			}
			// Keep the original if the backup exclusion cannot be recorded.
			if os.WriteFile(b+".skip", nil, 0600) != nil || os.Remove(pool.Path(b+".data")) != nil {
				log.Print("Unable to expire trash item ", id[:10])
				continue
			}
		}
		if missing(b + ".skip") {
			continue
		}
		delete(c.Sources, id)
		delete(c.Found, id)
		removed = append(removed, id)
	}
	if len(removed) > 0 {
		d.pages.dirty.Add(1)
	}
	if len(removed) == 0 || d.saveCatalog(c.Sources) != nil {
		return
	}
	for _, id := range removed {
		b := filepath.Join(d.root, "Trash", id)
		for _, file := range []string{filepath.Join(d.root, "Thumbs", id+".jpg"), filepath.Join(d.root, "Thumbs", id+".ms"), b + ".json", b + ".stamp"} {
			if err := os.Remove(file); err != nil && !os.IsNotExist(err) {
				break
			}
		}
	}
}
func (d *Drive) maintainTrash() {
	ticker := time.NewTicker(time.Hour)
	defer ticker.Stop()
	for range ticker.C {
		d.sweepTrash(false)
	}
}
