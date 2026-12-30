package storage

import (
	"crypto/sha256"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"taodrive/internal/pool"
	"time"
)

var lastSnap struct {
	sync.Mutex
	file     string
	data     snapshot
	modified time.Time
}

func latest(dir, id string) (snapshot, error) {
	lastSnap.Lock()
	defer lastSnap.Unlock()
	list, e := names(dir, stampPattern)
	if e != nil || len(list) == 0 {
		return snapshot{}, fmt.Errorf("备份尚未完成")
	}
	file := join(dir, list[0])
	st, e := regular(file)
	if e != nil {
		return snapshot{}, e
	}
	if file != lastSnap.file || st.ModTime() != lastSnap.modified {
		s, e := unpack(file, id)
		if e != nil {
			return snapshot{}, e
		}
		lastSnap.file = file
		lastSnap.data = s
		lastSnap.modified = st.ModTime()
	}
	return lastSnap.data, nil
}
func matches(path, id string) bool {
	before, e := regular(path)
	if e != nil {
		return false
	}
	f, e := os.Open(path)
	if e != nil {
		return false
	}
	defer f.Close()
	h := sha256.New()
	n, e := io.Copy(h, f)
	after, err := f.Stat()
	return e == nil && err == nil && n == before.Size() && before.ModTime() == after.ModTime() && fmt.Sprintf("%x", h.Sum(nil)) == id
}

// Fresh hashes of the live object and an independently located, restorable backup.
func (m *Manager) Safety(ids []string, fresh bool) map[string]string {
	m.Lock()
	cfg := m.settings
	m.Unlock()
	res := map[string]string{}
	if h := m.Health(); h.Hold || fresh && !h.Allowed {
		return res
	}
	all, e := m.volumes(fresh)
	versions, objects, err := repoPaths(cfg, all)
	var s snapshot
	if e == nil && err == nil {
		if fresh {
			// A cleanup decision must use a newly read index, never a cached trash entry.
			var files []string
			files, err = names(versions, stampPattern)
			if err == nil && len(files) > 0 {
				s, err = unpack(join(versions, files[0]), cfg.Vault)
			}
		} else {
			s, err = latest(versions, cfg.Vault)
		}
	}
	for _, id := range ids {
		if m.Health().Hold {
			return map[string]string{}
		}
		if !fileID.MatchString(id) {
			continue
		}
		base := join(vault, "Archive", id)
		if _, e := regular(base + ".json"); e != nil {
			res[id] = "absent"
			continue
		}
		if !matches(pool.Path(base+".data"), id) {
			res[id] = "error"
			continue
		}
		if e != nil || err != nil {
			res[id] = "single"
			continue
		}
		if _, ok := s.items[id]; !ok || s.base(id) != "Archive/"+id {
			res[id] = "single"
			continue
		}
		if !matches(join(objects, id+".data"), id) {
			res[id] = "error"
			continue
		}
		if _, e := regular(base + ".json"); e != nil {
			res[id] = "absent"
			continue
		}
		if h := m.Health(); h.Hold || fresh && !h.Allowed {
			return map[string]string{}
		}
		res[id] = "safe"
	}
	return res
}

// Retain an independent recovery window. No backup object is unlinked automatically.
func (m *Manager) Rotate(keep int) error {
	if h := m.Health(); h.At == 0 || h.Hold {
		return fmt.Errorf("硬盘风险或正在检测，暂停备份盘维护")
	}
	if keep < 1 || keep > 9999 {
		return fmt.Errorf("保留版本数无效")
	}
	m.ops.Lock()
	defer m.ops.Unlock()
	if m.checkingObjects {
		return fmt.Errorf("备份盘正在核验，请完成后再整理版本")
	}
	m.Lock()
	c := m.settings
	busy := m.stats.Running
	m.Unlock()
	if busy {
		return fmt.Errorf("有任务运行中")
	}
	all, e := m.volumes(true)
	if e != nil {
		return e
	}
	versions, objects, e := repoPaths(c, all)
	if e != nil {
		return e
	}
	files, e := names(versions, stampPattern)
	if e != nil {
		return e
	}
	if len(files) <= keep {
		return nil
	}
	used := map[string]bool{}
	for i, name := range files {
		s, e := unpack(join(versions, name), c.Vault)
		if e != nil {
			return e
		}
		if i < keep {
			for id := range s.items {
				used[id] = true
			}
		}
	}
	dst := join(filepath.Dir(objects), "Retired", time.Now().Format("20060102-150405"))
	if e = os.MkdirAll(join(dst, "Snapshots"), 0700); e != nil {
		return e
	}
	if e = os.Mkdir(join(dst, "Objects"), 0700); e != nil {
		return e
	}
	for _, name := range files[keep:] {
		if e = os.Rename(join(versions, name), join(dst, "Snapshots", name)); e != nil {
			return e
		}
	}
	rows, e := os.ReadDir(objects)
	if e != nil {
		return e
	}
	for _, r := range rows {
		id, ok := strings.CutSuffix(r.Name(), ".data")
		if !ok || !fileID.MatchString(id) || used[id] {
			continue
		}
		if e = os.Rename(join(objects, r.Name()), join(dst, "Objects", r.Name())); e != nil {
			return e
		}
	}
	return nil
}
func (m *Manager) Protect() error {
	if h := m.Health(); h.At == 0 || h.Hold {
		return fmt.Errorf("硬盘风险或正在检测，暂停备份盘维护")
	}
	m.Lock()
	c := m.settings
	m.Unlock()
	all, e := m.volumes(true)
	if e != nil {
		return e
	}
	versions, objects, e := repoPaths(c, all)
	if e != nil {
		return e
	}
	for _, dir := range []string{versions, objects} {
		rows, e := os.ReadDir(dir)
		if e != nil {
			return e
		}
		for _, r := range rows {
			if err := m.backupPermit(); err != nil {
				return err
			}
			if !stampPattern.MatchString(r.Name()) && !fileID.MatchString(strings.TrimSuffix(r.Name(), ".data")) {
				continue
			}
			path := join(dir, r.Name())
			if _, e := regular(path); e != nil {
				return e
			}
			if e = os.Chmod(path, 0400); e != nil {
				return e
			}
		}
	}
	return nil
}

func (m *Manager) UndoRotate() error {
	if h := m.Health(); h.At == 0 || h.Hold {
		return fmt.Errorf("硬盘风险或正在检测，暂停备份盘维护")
	}
	m.ops.Lock()
	defer m.ops.Unlock()
	if m.checkingObjects {
		return fmt.Errorf("备份盘正在核验，请完成后再整理版本")
	}
	m.Lock()
	cfg := m.settings
	busy := m.stats.Running
	m.Unlock()
	if busy {
		return fmt.Errorf("请等待备份完成")
	}
	vs, e := m.volumes(true)
	if e != nil {
		return e
	}
	versions, objects, e := repoPaths(cfg, vs)
	if e != nil {
		return e
	}
	dir := join(filepath.Dir(versions), "Retired")
	bundles, e := os.ReadDir(dir)
	if e != nil {
		return e
	}
	for _, part := range []string{objects, versions} {
		for _, r := range bundles {
			if _, e := time.Parse("20060102-150405", r.Name()); e != nil {
				continue
			}
			path := join(dir, r.Name(), filepath.Base(part))
			if folder(path, false) != nil {
				continue
			}
			items, e := os.ReadDir(path)
			if e != nil {
				return e
			}
			for _, f := range items {
				name := f.Name()
				if part == objects && (!strings.HasSuffix(name, ".data") || !fileID.MatchString(strings.TrimSuffix(name, ".data"))) {
					continue
				}
				if part == versions && !stampPattern.MatchString(name) {
					continue
				}
				from, to := join(path, name), join(part, name)
				if _, e := regular(from); e != nil {
					return e
				}
				if _, e := os.Lstat(to); os.IsNotExist(e) {
					if e = os.Rename(from, to); e != nil {
						return e
					}
				}
			}
		}
	}
	return nil
}
