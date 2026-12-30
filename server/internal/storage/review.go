package storage

import (
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"os"
	"path/filepath"
	"regexp"
	"syscall"
	"taodrive/internal/pool"
	"time"
)

// Review is a read-only view of one account's latest committed backup.
// It never hands out permission to remove anything from the phone.
type Review struct {
	m                       *Manager
	member, serial, version string
	Repairing               func(string)
	objects                 string
	snapshot                snapshot
	scope                   string
	Note                    string
	unavailable             bool
}

func (m *Manager) Review(member string) *Review {
	r := &Review{Note: "未设置备份盘，已检查归档原件"}
	if m == nil {
		return r
	}
	m.Lock()
	c := m.settings
	m.Unlock()
	r.m = m
	r.serial = c.Serial
	r.member = member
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
	r.version = files[0]
	r.snapshot = s
	r.unavailable = false
	r.Note = ""
	return r
}

type ReviewRow struct {
	Repaired  bool
	ID, State string
	At        int64
	Stamp     string
}

// Verify a stable file. A short/failed read is never treated as permission
// to replace an object. The function is also used for the read-back check.
func hashStable(path, id string, st os.FileInfo, buf []byte, proceed func() bool) (bool, error) {
	f, e := os.Open(path)
	if e != nil {
		return false, e
	}
	defer f.Close()
	h := sha256.New()
	var total int64
	for {
		if !proceed() {
			return false, errPaused
		}
		n, e := f.Read(buf)
		if n > 0 {
			h.Write(buf[:n])
			total += int64(n)
		}
		if e == io.EOF {
			break
		}
		if e != nil {
			return false, e
		}
	}
	after, e := regular(path)
	if e != nil {
		return false, e
	}
	if total != st.Size() || after.Size() != total || !st.ModTime().Equal(after.ModTime()) || !os.SameFile(st, after) {
		return false, io.ErrUnexpectedEOF
	}
	return fmt.Sprintf("%x", h.Sum(nil)) == id, nil
}

var errPaused = errors.New("任务已暂停")

func (r *Review) Check(dir, id string, prev ReviewRow, buf []byte, proceed func() bool) (ReviewRow, bool) {
	row := ReviewRow{ID: id, At: time.Now().UnixMilli(), State: "original_error"}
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
	missing := false
	state := "single"
	if r.unavailable {
		state = "unavailable"
	}
	if item, ok := r.snapshot.items[id]; ok && r.snapshot.base(id) == "Archive/"+id {
		path = join(r.objects, id+".data")
		other, err = regular(path)
		missing = os.IsNotExist(err)
		state = "backup_error"
		if item.Size != x.Size {
			state = "unavailable"
		} else if err != nil && (!missing || folder(r.objects, false) != nil) {
			state = "unavailable"
		} else if other != nil && other.Size() == x.Size {
			stamp += fmt.Sprintf("/%s/%d", path, other.ModTime().UnixNano())
			state = "safe"
		}
	}
	row.Stamp = sum([]byte(stamp))
	if prev.ID == id && prev.State == state && (state == "safe" || state == "single") && prev.Stamp == row.Stamp && prev.At <= row.At && row.At-prev.At < 86400000 {
		prev.Repaired = false
		return prev, true
	}
	if len(buf) == 0 {
		return row, false
	}
	if ok, e := hashStable(src, id, original, buf, proceed); ok && e == nil {
		row.State = state
		if state == "safe" {
			same, e := hashStable(path, id, other, buf, proceed)
			if e != nil {
				row.State = "backup_error"
				if errors.Is(e, syscall.Errno(23)) || errors.Is(e, syscall.Errno(1117)) {
					r.m.fault(r.serial)
				}
				return row, false
			}
			if !same {
				row.State = "backup_error"
			}
		}
		if row.State == "backup_error" && (other != nil || missing) && proceed() && r.m.Health().Allowed {
			if r.Repairing != nil {
				r.Repairing(id)
				defer r.Repairing("")
			}
			if e := r.rebuild(src, path, id, base, original, other, buf, proceed); e == nil {
				row.State = "safe"
				row.Repaired = true
				row.Stamp = ""
			} else if !errors.Is(e, errPaused) {
				log.Printf("副本未修复 %s: %v", id, e)
			}
		}
	}
	if _, e := regular(base + ".json"); os.IsNotExist(e) {
		row.State = "absent"
	}
	row.At = time.Now().UnixMilli()
	return row, false
}

type pacedSource struct {
	f  *os.File
	ok func() bool
}

func (p pacedSource) Read(b []byte) (int, error) {
	if !p.ok() {
		return 0, errPaused
	}
	return p.f.Read(b)
}
func (r *Review) rebuild(src, dst, id, base string, original, other os.FileInfo, buf []byte, proceed func() bool) error {
	m := r.m
	if !m.ops.TryLock() {
		return errors.New("其他硬盘任务运行中")
	}
	defer m.ops.Unlock()
	if m.checkingObjects || m.Active() || !m.Health().Allowed {
		return errors.New("当前禁止修复")
	}
	m.Lock()
	c := m.settings
	m.Unlock()
	if c.Serial != r.serial {
		return errors.New("配置已变化")
	}
	all, e := m.volumes(true)
	if e != nil {
		return e
	}
	disk, root, e := dest(c, all)
	if e != nil {
		return e
	}
	if r.member != "" {
		root = join(root, "Members", r.member)
	}
	if join(root, "Objects") != r.objects || folder(root, false) != nil || folder(r.objects, false) != nil || folder(join(root, "Snapshots"), false) != nil {
		return errors.New("副本路径变化")
	}
	files, e := names(join(root, "Snapshots"), stampPattern)
	if e != nil || len(files) == 0 || files[0] != r.version || disk.Free < 2*original.Size()+(128<<20) {
		return errors.New("备份版本变化或空间不足")
	}
	if _, e = regular(base + ".json"); e != nil {
		return e
	}
	work, e := os.MkdirTemp(join(root), "Repair-")
	if e != nil {
		return e
	}
	stage := join(work, "verified.tmp")
	defer os.Remove(work)
	defer os.Remove(stage)
	f, e := os.Open(src)
	if e != nil {
		return e
	}
	e = atomic(stage, pacedSource{f, proceed}, id, false)
	f.Close()
	if e != nil {
		return e
	}
	fresh, e := regular(stage)
	if e != nil || fresh.Size() != original.Size() {
		return errors.New("新副本长度不符")
	}
	if ok, e := hashStable(stage, id, fresh, buf, proceed); !ok || e != nil {
		return errors.New("新副本复核未通过")
	}
	cur, e := regular(src)
	if e != nil || !os.SameFile(cur, original) || !cur.ModTime().Equal(original.ModTime()) || cur.Size() != original.Size() {
		return errors.New("原件已变化")
	}
	if _, e = regular(base + ".json"); e != nil {
		return e
	}
	if !m.Health().Allowed || !proceed() {
		return errPaused
	}
	if e = os.Chmod(stage, 0400); e != nil {
		return e
	}
	defer func() {
		if _, err := regular(stage); err == nil {
			_ = os.Chmod(stage, 0600)
		}
	}()
	if other == nil {
		from, _ := syscall.UTF16PtrFromString(stage)
		to, _ := syscall.UTF16PtrFromString(dst)
		if e = syscall.MoveFile(from, to); e != nil {
			return e
		}
	} else {
		old, e := regular(dst)
		if e != nil || !os.SameFile(old, other) || !old.ModTime().Equal(other.ModTime()) || old.Size() != other.Size() {
			return errors.New("副本已变化")
		}
		saved := join(work, id+".data")
		// Never unlink the previous bytes. Preserve via a hard link or an
		// independently checked copy on volumes without hard links.
		if e = os.Link(dst, saved); e != nil {
			in, err := os.Open(dst)
			if err != nil {
				return err
			}
			h := sha256.New()
			err = atomic(saved, io.TeeReader(pacedSource{in, proceed}, h), "", false)
			in.Close()
			if err != nil || !matches(saved, fmt.Sprintf("%x", h.Sum(nil))) {
				return errors.New("原副本保存失败，已停止")
			}
		}
		defer os.Chmod(saved, 0400)
		if !proceed() || !m.Health().Allowed {
			return errPaused
		}
		if e = os.Chmod(dst, 0600); e != nil {
			return e
		}
		if e = os.Rename(stage, dst); e != nil {
			_ = os.Chmod(dst, 0400)
			return e
		}
	}
	st, e := regular(dst)
	if e != nil || !os.SameFile(st, fresh) || st.Size() != original.Size() {
		return errors.New("未能确认修复结果")
	}
	log.Printf("已重建并复核备份 %s", id)
	return nil
}
