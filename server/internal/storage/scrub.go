package storage

import (
	"crypto/sha256"
	"fmt"
	"io"
	"os"
	"strings"
	"time"
)

// Objects is content-addressed and shared by retained snapshots. A backup
// object's existence alone says nothing about the item's current location.
type ObjectIssue struct {
	ID, Name, Reason  string
	InLatest, InTrash bool
}

type ScrubResult struct {
	Current            map[string]bool
	Enabled            bool
	Version            string
	Checked, Recovered int
}

// Return a stable diagnosis. Retry an interrupted read or a changing object
// once, but do not repeatedly hammer a disk that reports a bad checksum.
var YieldToForeground func()

type scanReader struct{ io.Reader }

func (r scanReader) Read(b []byte) (int, error) {
	if YieldToForeground != nil {
		YieldToForeground()
	}
	return r.Reader.Read(b)
}
func inspectObject(path, id string, size int64) (string, bool) {
	st, err := regular(path)
	if os.IsNotExist(err) {
		return "找不到备份文件", true
	}
	if err != nil {
		return "无法读取文件信息 · " + err.Error(), true
	}
	if size > 0 && st.Size() != size {
		return fmt.Sprintf("长度不同 · 版本记录 %d 字节，实际 %d 字节", size, st.Size()), false
	}
	f, err := os.Open(path)
	if err != nil {
		return "打开失败 · " + err.Error(), true
	}
	defer f.Close()
	h := sha256.New()
	n, err := io.CopyBuffer(h, scanReader{f}, make([]byte, 512<<10))
	if err != nil {
		return "读取中断 · " + err.Error(), true
	}
	after, err := regular(path)
	if err != nil {
		return "读取后无法获取文件信息 · " + err.Error(), true
	}
	if n != st.Size() || n != after.Size() || !after.ModTime().Equal(st.ModTime()) || !os.SameFile(st, after) {
		return "读取期间文件发生变化，请稍后重查", true
	}
	actual := fmt.Sprintf("%x", h.Sum(nil))
	if actual != id {
		return "SHA-256 与文件编号不一致 · 实际 " + actual, false
	}
	return "", false
}

func (m *Manager) CheckObjects(progress func(int), report func(ObjectIssue)) (result ScrubResult, err error) {
	// Snapshot rotation and volume changes move the files we are reading.
	// Only reserve these operations. Phone status requests and ordinary
	// immutable, append-only backups must not wait on a complete disk read.
	m.ops.Lock()
	if m.checkingObjects {
		m.ops.Unlock()
		return result, fmt.Errorf("备份盘核验正在进行")
	}
	m.checkingObjects = true
	m.ops.Unlock()
	defer func() { m.ops.Lock(); m.checkingObjects = false; m.ops.Unlock() }()
	m.Lock()
	c, warning := m.settings, m.warning
	m.Unlock()
	if c.Letter == "" {
		if warning != "" {
			return result, fmt.Errorf("备份配置不可用 · %s", warning)
		}
		return result, nil
	}
	if h := m.Health(); h.Hold {
		return result, fmt.Errorf("检查暂停 · %s", h.Warning)
	}
	result.Enabled = true
	vs, e := m.volumes(true)
	if e != nil {
		return result, e
	}
	versions, objects, e := repoPaths(c, vs)
	if e != nil {
		return result, e
	}
	files, e := names(versions, stampPattern)
	if e != nil {
		return result, e
	}
	if len(files) == 0 {
		return result, fmt.Errorf("未找到备份版本")
	}
	result.Version = files[0]
	snap, e := unpack(join(versions, files[0]), c.Vault)
	if e != nil {
		return result, fmt.Errorf("最新版本索引不可读 · %w", e)
	}
	rows, e := os.ReadDir(objects)
	if e != nil {
		return result, e
	}
	result.Current = make(map[string]bool)
	check := func(id string) {
		item, latest := snap.items[id]
		result.Checked++
		progress(result.Checked)
		path := join(objects, id+".data")
		reason, retry := inspectObject(path, id, item.Size)
		if retry && !readFault(reason) && !m.Health().Hold {
			time.Sleep(100 * time.Millisecond)
			reason, _ = inspectObject(path, id, item.Size)
			if reason == "" {
				result.Recovered++
			}
		}
		if latest && snap.base(id) == "Archive/"+id {
			result.Current[id] = reason == ""
		}
		if readFault(reason) {
			m.fault(c.Serial)
		}
		if reason != "" {
			report(ObjectIssue{ID: id, Name: item.Name, Reason: reason, InLatest: latest, InTrash: latest && snap.base(id) == "Trash/"+id})
		}
		// unpack returns a private snapshot. Count a missing entry once,
		// not once for a size difference and again for its digest.
		delete(snap.items, id)
	}
	for _, row := range rows {
		id, ok := strings.CutSuffix(row.Name(), ".data")
		if ok && fileID.MatchString(id) {
			if m.Health().Hold {
				return result, fmt.Errorf("已检测到硬盘风险，终止读取")
			}
			check(id)
		}
	}
	// Objects still referenced by the newest snapshot but absent on disk.
	for id := range snap.items {
		if m.Health().Hold {
			return result, fmt.Errorf("磁盘不可用，停止检查")
		}
		check(id)
	}
	return result, nil
}

func AuditDigest(path string) string {
	f, e := os.Open(path)
	if e != nil {
		return ""
	}
	defer f.Close()
	h := sha256.New()
	if _, e = io.CopyBuffer(h, scanReader{f}, make([]byte, 512<<10)); e != nil {
		return ""
	}
	return fmt.Sprintf("%x", h.Sum(nil))
}

func readFault(s string) bool {
	s = strings.ToLower(s)
	return strings.Contains(s, "cyclic redundancy") || strings.Contains(s, "循环冗余") || strings.Contains(s, "i/o device error") || strings.Contains(s, "i/o 设备错误")
}
