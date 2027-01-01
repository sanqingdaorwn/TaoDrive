package storage

import (
	"archive/zip"
	"bytes"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"taodrive/internal/pool"
	"time"
)

type media struct {
	ID, Name string
	Size     int64
}
type snapshot struct {
	meta  map[string][]byte
	items map[string]media
}

func newSnapshot() snapshot { return snapshot{map[string][]byte{}, map[string]media{}} }
func (s snapshot) add(k string, b []byte) error {
	if _, ok := s.meta[k]; ok {
		return fmt.Errorf("重复记录 %s", k)
	}
	switch k {
	case "identity.pem", "device", "Catalog/index-v1.json":
		if len(b) == 0 || (strings.HasSuffix(k, ".json") && !json.Valid(b)) {
			return fmt.Errorf("无法读取 %s", k)
		}
	default:
		a := strings.Split(k, "/")
		if len(a) != 2 || (a[0] != "Archive" && a[0] != "Trash") {
			return fmt.Errorf("无效目录 %s", k)
		}
		ext := filepath.Ext(k)
		id := strings.TrimSuffix(a[1], ext)
		if !fileID.MatchString(id) {
			return fmt.Errorf("无效文件 %s", k)
		}
		if ext == ".json" {
			var m media
			if json.Unmarshal(b, &m) != nil || m.ID != id || m.Name == "" || m.Size <= 0 {
				return fmt.Errorf("无效原件记录 %s", k)
			}
			if _, ok := s.items[id]; ok {
				return fmt.Errorf("原库正在变化，请稍后重试")
			}
			s.items[id] = m
		} else if a[0] != "Trash" || (ext != ".stamp" && ext != ".skip") {
			return fmt.Errorf("无效条目 %s", k)
		}
	}
	s.meta[k] = b
	return nil
}
func (s snapshot) base(id string) string {
	if _, ok := s.meta["Archive/"+id+".json"]; ok {
		return "Archive/" + id
	}
	return "Trash/" + id
}
func (s snapshot) valid() error {
	if len(s.meta["identity.pem"]) == 0 {
		return fmt.Errorf("原库为空或缺少身份信息")
	}
	return s.validMedia()
}
func (s snapshot) validMedia() error {
	if len(s.items) == 0 {
		return fmt.Errorf("原库为空")
	}
	for id := range s.items {
		if s.base(id) == "Trash/"+id {
			var t struct {
				ID                   string
				DeletedAt, ExpiresAt int64
			}
			if json.Unmarshal(s.meta["Trash/"+id+".stamp"], &t) != nil || t.ID != id || t.DeletedAt <= 0 || t.ExpiresAt <= t.DeletedAt {
				return fmt.Errorf("回收记录异常 %s", id)
			}
		}
	}
	for k := range s.meta {
		if strings.HasSuffix(k, ".stamp") && s.meta[strings.TrimSuffix(k, ".stamp")+".json"] == nil {
			return fmt.Errorf("回收站正在变化，请稍后重试")
		}
	}
	return nil
}
func (s snapshot) read(k string) error {
	b, e := loadFile(join(vault, k))
	if e != nil {
		return e
	}
	return s.add(k, b)
}
func capture() (snapshot, error) {
	s := newSnapshot()
	for _, k := range []string{"identity.pem", "device", "Catalog/index-v1.json"} {
		if strings.HasPrefix(k, "Catalog/") {
			if e := folder(join(vault, "Catalog"), false); os.IsNotExist(e) {
				continue
			} else if e != nil {
				return s, e
			}
		}
		if e := s.read(k); e != nil && (k == "identity.pem" || !os.IsNotExist(e)) {
			return s, e
		}
	}
	return captureMedia(vault, s)
}
func captureMedia(baseDir string, s snapshot) (snapshot, error) {
	for _, dir := range []string{"Archive", "Trash"} {
		base := join(baseDir, dir)
		if e := folder(base, false); dir == "Trash" && os.IsNotExist(e) {
			continue
		} else if e != nil {
			return s, e
		}
		entries, e := pool.Entries(base)
		if e != nil {
			return s, e
		}
		for _, f := range entries {
			name := f.Name()
			ext := filepath.Ext(name)
			if !fileID.MatchString(strings.TrimSuffix(name, ext)) {
				continue
			}
			if ext == ".json" || ext == ".stamp" || ext == ".skip" {
				b, err := loadFile(join(base, name))
				if err != nil {
					return s, err
				}
				if e = s.add(dir+"/"+name, b); e != nil {
					return s, e
				}
			}
		}
		for _, f := range entries {
			id, ok := strings.CutSuffix(f.Name(), ".data")
			if ok && fileID.MatchString(id) && s.meta[dir+"/"+id+".json"] == nil {
				return s, fmt.Errorf("原件缺少索引或正在写入 %s", id)
			}
		}
	}
	if baseDir == vault {
		return s, s.valid()
	}
	return s, s.validMedia()
}
func (s snapshot) pack() ([]byte, error) {
	var buf bytes.Buffer
	z := zip.NewWriter(&buf)
	keys := make([]string, 0, len(s.meta))
	for k := range s.meta {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		w, e := z.Create(k)
		if e != nil {
			return nil, e
		}
		if _, e = w.Write(s.meta[k]); e != nil {
			return nil, e
		}
	}
	if e := z.Close(); e != nil {
		return nil, e
	}
	return buf.Bytes(), nil
}
func (m *Manager) backup(c config, all []volume, guard copyGuard) error {
	v, repo, e := dest(c, all)
	if e != nil {
		return e
	}
	objects, versions := join(repo, "Objects"), join(repo, "Snapshots")
	fmt.Printf("\n%s 正在读取归档 → %s\n", time.Now().Format("2006-01-02 15:04:05"), repo)
	for _, dir := range []string{filepath.Dir(repo), repo, objects, versions} {
		if e = folder(dir, true); e != nil {
			return e
		}
	}
	m.freeze(true)
	s, e := capture()
	m.freeze(false)
	if e != nil {
		return e
	}
	if sum(s.meta["identity.pem"])[:16] != c.Vault {
		return fmt.Errorf("归档身份已变化，请停止操作并核对原库")
	}
	return m.saveSnapshot(s, v, objects, versions, vault, guard)
}
func (m *Manager) saveSnapshot(s snapshot, v volume, objects, versions, baseDir string, guard copyGuard) error {
	b, e := s.pack()
	if e != nil {
		return e
	}
	var todo []string
	var total, need int64
	m.beginScan(len(s.items))
	for id, item := range s.items {
		if err := guard.backupPermit(); err != nil {
			return err
		}
		st, err := regular(pool.Path(join(baseDir, s.base(id)+".data")))
		if err != nil {
			return err
		}
		if st.Size() != item.Size {
			return fmt.Errorf("原件长度异常 %s", item.Name)
		}
		total += item.Size
		f, err := regular(join(objects, id+".data"))
		if os.IsNotExist(err) {
			need += item.Size
			todo = append(todo, id)
			m.scannedItem(s.base(id) == "Trash/"+id, false)
			continue
		}
		if err != nil {
			return err
		}
		_, risk := guard.(riskRun)
		if f.Size() != item.Size || ((baseDir != vault || risk) && !matches(join(objects, id+".data"), id)) {
			return fmt.Errorf("备份文件校验异常，已停止以保护旧副本 %s", id)
		}
		m.scannedItem(s.base(id) == "Trash/"+id, true)
	}
	fmt.Printf("共 %d 个原件（%.2f GiB），本次新增 %d 个（%.2f GiB），可用 %.2f GiB\n", len(s.items), gi(total), len(todo), gi(need), gi(v.Free))
	if v.Free < need+int64(len(b))+(64<<20) {
		return fmt.Errorf("备份盘空间不足，请至少留出 %.2f GiB", gi(need+int64(len(b))+(64<<20)))
	}
	m.plan(len(s.items), len(todo), need)
	var n int64
	for i, id := range todo {
		if e = m.copyData(pool.Path(join(baseDir, s.base(id)+".data")), join(objects, id+".data"), id, guard); e != nil {
			return e
		}
		if _, risk := guard.(riskRun); risk {
			m.phase("readback", "正在读回新副本")
			path := join(objects, id+".data")
			if !matches(path, id) {
				return fmt.Errorf("备份盘写后重读不符，未生成新版本，原件保留")
			}
			if e = os.Chmod(path, 0400); e != nil {
				return e
			}
		}
		m.finishedFile()
		n += s.items[id].Size
		if i%50 == 0 || i+1 == len(todo) || s.items[id].Size > 64<<20 {
			fmt.Printf("已复制 %d/%d  %.2f GiB\n", i+1, len(todo), gi(n))
		}
	}
	if err := guard.backupPermit(); err != nil {
		return err
	}
	files, e := names(versions, stampPattern)
	if e != nil {
		return e
	}
	sig := sum(b)[:16]
	if len(files) > 0 && strings.HasSuffix(files[0], "-"+sig+".zip") {
		old, err := loadFile(join(versions, files[0]))
		if err != nil {
			return err
		}
		if bytes.Equal(b, old) {
			m.committed(files[0])
			return nil
		}
	}
	name := time.Now().Format("20060102-150405") + "-" + sig + ".zip"
	if err := guard.backupPermit(); err != nil {
		return err
	}
	if e = atomic(join(versions, name), bytes.NewReader(b), "", false); e != nil {
		return e
	}
	m.committed(name)
	return nil
}
