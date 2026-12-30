package storage

import (
	"archive/zip"
	"bytes"
	"fmt"
	"io"
	"os"
	"strings"
	"time"
)

func unpack(path, id string) (snapshot, error) {
	return unpackFor(path, id, "")
}
func unpackFor(path, id, member string) (snapshot, error) {
	s := newSnapshot()
	b, e := loadFile(path)
	if e != nil {
		return s, e
	}
	if !strings.HasSuffix(path, "-"+sum(b)[:16]+".zip") {
		return s, fmt.Errorf("版本索引不完整")
	}
	z, e := zip.NewReader(bytes.NewReader(b), int64(len(b)))
	if e != nil {
		return s, e
	}
	var size uint64
	for _, f := range z.File {
		if f.UncompressedSize64 > 256<<20 {
			return s, fmt.Errorf("版本索引过大")
		}
		size += f.UncompressedSize64
		if size > 512<<20 {
			return s, fmt.Errorf("版本索引过大")
		}
		r, e := f.Open()
		if e != nil {
			return s, e
		}
		v, e := io.ReadAll(r)
		r.Close()
		if e != nil {
			return s, e
		}
		if member != "" {
			if f.Name == "member.id" && string(v) == id+"/"+member && s.meta[f.Name] == nil {
				s.meta[f.Name] = v
				continue
			}
			if !strings.HasPrefix(f.Name, "Archive/") && !strings.HasPrefix(f.Name, "Trash/") {
				return s, fmt.Errorf("用户备份索引异常")
			}
		}
		if e = s.add(f.Name, v); e != nil {
			return s, e
		}
	}
	if member != "" {
		if s.meta["member.id"] == nil {
			return s, fmt.Errorf("备份用户不匹配")
		}
		delete(s.meta, "member.id")
		return s, s.validMedia()
	}
	if sum(s.meta["identity.pem"])[:16] != id {
		return s, fmt.Errorf("备份身份与目录不符")
	}
	return s, s.valid()
}
func (m *Manager) restore(s snapshot, objects string, dst volume) error {
	return m.restoreFor(s, objects, dst, "")
}
func (m *Manager) restoreFor(s snapshot, objects string, dst volume, member string) error {
	var err error
	var need int64
	for id, m := range s.items {
		st, e := regular(join(objects, id+".data"))
		if e != nil {
			return e
		}
		if st.Size() != m.Size {
			return fmt.Errorf("备份长度异常 %s", id)
		}
		need += m.Size
	}
	for _, b := range s.meta {
		need += int64(len(b))
	}
	if dst.Free < need+64<<20 {
		return fmt.Errorf("恢复盘可用空间不足")
	}
	out := join(home, "Recovered-"+time.Now().Format("20060102-150405"))
	if member != "" {
		out = join(home, "Recovered-"+member+"-"+time.Now().Format("20060102-150405.000"))
	}
	partial := out + "-incomplete"
	if err = os.Mkdir(partial, 0700); err != nil {
		return err
	}
	base := join(partial, "TaoVault")
	if member != "" {
		base = join(partial, member)
	}
	for _, p := range []string{base, join(base, "Archive"), join(base, "Trash"), join(base, "Catalog")} {
		if err = os.Mkdir(p, 0700); err != nil {
			return err
		}
	}
	m.plan(len(s.items), len(s.items), need)
	n := 0
	for id := range s.items {
		if err = m.copyData(join(objects, id+".data"), join(base, s.base(id)+".data"), id); err != nil {
			return err
		}
		m.finishedFile()
		n++
		if n%100 == 0 {
			fmt.Printf("已恢复 %d/%d\n", n, len(s.items))
		}
	}
	for k, b := range s.meta {
		if err = atomic(join(base, k), bytes.NewReader(b), "", false); err != nil {
			return err
		}
	}
	if err = os.Rename(partial, out); err != nil {
		return err
	}
	m.note("恢复副本已保存到 " + out)
	return nil
}

// Selected files are exported into a fresh folder. Never interpret a phone
// filename as a path, or replace existing Archive/Trash entries.
func (m *Manager) recoverFiles(s snapshot, objects string, dst volume, ids []string) error {
	var need int64
	seen := map[string]bool{}
	for _, id := range ids {
		x, ok := s.items[id]
		if !ok || seen[id] {
			return fmt.Errorf("文件已变化，请重新选择")
		}
		seen[id] = true
		st, e := regular(join(objects, id+".data"))
		if e != nil {
			return e
		}
		if st.Size() != x.Size {
			return fmt.Errorf("原件长度异常 %s", id)
		}
		need += x.Size
	}
	if dst.Free < need+(64<<20) {
		return fmt.Errorf("主盘空间不足，恢复需 %.2f GiB", gi(need))
	}
	out := join(home, "Recovered-"+time.Now().Format("20060102-150405"))
	tmp := out + "-incomplete"
	if e := os.Mkdir(tmp, 0700); e != nil {
		return e
	}
	m.plan(len(ids), len(ids), need)
	for i, id := range ids {
		name := strings.Map(func(r rune) rune {
			if r < 32 || strings.ContainsRune("<>:\"/\\|?*", r) {
				return '_'
			}
			return r
		}, s.items[id].Name)
		name = strings.TrimRight(name, " .")
		runes := []rune(name)
		if len(runes) > 100 {
			name = string(runes[len(runes)-100:])
		}
		to := join(tmp, fmt.Sprintf("%05d-%s", i+1, name))
		if e := m.copyData(join(objects, id+".data"), to, id); e != nil {
			return e
		}
		m.finishedFile()
	}
	if e := os.Rename(tmp, out); e != nil {
		return e
	}
	m.note(fmt.Sprintf("已取回 %d 个文件到 %s", len(ids), out))
	return nil
}
