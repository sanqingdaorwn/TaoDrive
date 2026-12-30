package storage

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"taodrive/internal/pool"
	"time"
)

// Review is a read-only view of one account's latest committed backup.
// It never hands out permission to remove anything from the phone.
type Review struct {
	objects     string
	snapshot    snapshot
	scope       string
	Note        string
	unavailable bool
}

func (m *Manager) Review(member string) *Review {
	r := &Review{Note: "未设置备份盘，已检查归档原件"}
	if m == nil {
		return r
	}
	m.Lock()
	c := m.settings
	m.Unlock()
	if c.Letter == "" {
		return r
	}
	r.unavailable = true
	r.Note = "备份盘不可用，已检查归档原件"
	all, err := m.volumes(true)
	if err != nil {
		return r
	}
	_, root, err := dest(c, all)
	if err != nil {
		return r
	}
	dirs := []string{filepath.Dir(root), root}
	if member != "" {
		if !regexp.MustCompile("^[0-9a-f]{32}$").MatchString(member) {
			return r
		}
		root = join(root, "Members", member)
		dirs = append(dirs, filepath.Dir(root), root)
	}
	versions := join(root, "Snapshots")
	for _, dir := range append(dirs, versions) {
		if err = folder(dir, false); os.IsNotExist(err) {
			r.Note = "此用户尚无备份版本"
			r.unavailable = false
			return r
		} else if err != nil {
			return r
		}
	}
	files, err := names(versions, stampPattern)
	if err != nil {
		return r
	}
	if len(files) == 0 {
		r.Note = "此用户尚无备份版本"
		r.unavailable = false
		return r
	}
	r.Note = "备份索引不可用，请检查备份盘"
	s, err := unpackFor(join(versions, files[0]), c.Vault, member)
	if err != nil {
		return r
	}
	objects := join(root, "Objects")
	if folder(objects, false) != nil {
		r.Note = "备份对象目录不可读"
		return r
	}
	r.scope = c.Vault + "-" + c.Serial + "-" + member
	r.objects = objects
	r.snapshot = s
	r.unavailable = false
	r.Note = ""
	return r
}

type ReviewRow struct {
	ID, State string
	At        int64
	Stamp     string
}

func (r *Review) Check(dir, id string, prev ReviewRow, buf []byte, proceed func() bool) (ReviewRow, bool) {
	row := ReviewRow{ID: id, At: time.Now().UnixMilli(), State: "error"}
	base := join(dir, "Archive", id)
	b, err := loadFile(base + ".json")
	if os.IsNotExist(err) {
		row.State = "absent"
		return row, false
	}
	var x media
	if err != nil || json.Unmarshal(b, &x) != nil || x.ID != id || x.Size <= 0 {
		return row, false
	}
	src := pool.Path(base + ".data")
	original, err := regular(src)
	if err != nil || original.Size() != x.Size {
		if _, e := regular(base + ".json"); os.IsNotExist(e) {
			row.State = "absent"
		}
		return row, false
	}
	stamp := fmt.Sprintf("%s/%s/%d/%d", r.scope, src, x.Size, original.ModTime().UnixNano())
	var other os.FileInfo
	var path string
	state := "single"
	if r.unavailable {
		state = "unavailable"
	}
	if item, ok := r.snapshot.items[id]; ok && r.snapshot.base(id) == "Archive/"+id {
		path = join(r.objects, id+".data")
		if other, err = regular(path); err != nil || item.Size != x.Size || other.Size() != item.Size {
			if err != nil && folder(r.objects, false) != nil {
				r.unavailable = true
				r.snapshot = snapshot{}
				state = "unavailable"
				other = nil
			} else {
				if _, e := regular(base + ".json"); os.IsNotExist(e) {
					row.State = "absent"
				}
				return row, false
			}
		}
		if other != nil {
			stamp += fmt.Sprintf("/%s/%d", path, other.ModTime().UnixNano())
			state = "safe"
		}
	}
	row.Stamp = sum([]byte(stamp))
	// Keep the true hash time even when reusing a recent, unchanged result.
	if prev.ID == id && prev.State == state && state != "unavailable" && prev.Stamp == row.Stamp && prev.At <= row.At && row.At-prev.At < 86400000 {
		return prev, true
	}
	// A nil buffer requests only the cheap comparison used on resume.
	if len(buf) == 0 {
		return row, false
	}
	verify := func(path string, st os.FileInfo) bool {
		f, e := os.Open(path)
		if e != nil {
			return false
		}
		defer f.Close()
		h := sha256.New()
		var total int64
		for {
			if !proceed() {
				return false
			}
			n, e := f.Read(buf)
			if n > 0 {
				h.Write(buf[:n])
				total += int64(n)
			}
			if e == io.EOF {
				break
			}
			if e != nil || total > st.Size() {
				return false
			}
		}
		after, e := regular(path)
		return e == nil && st.Size() == total && after.Size() == total && st.ModTime().Equal(after.ModTime()) && os.SameFile(st, after) && fmt.Sprintf("%x", h.Sum(nil)) == id
	}
	if verify(src, original) && (other == nil || verify(path, other)) {
		row.State = state
	}
	if _, err = regular(base + ".json"); os.IsNotExist(err) {
		row.State = "absent"
	}
	row.At = time.Now().UnixMilli()
	return row, false
}
