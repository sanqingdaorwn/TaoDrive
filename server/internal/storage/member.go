package storage

import (
	"fmt"
	"path/filepath"
	"regexp"
	"time"
)

// Local console only. Reserve the physical disk task slot, keeping member
// details and counters out of the owner HTTP status and backup history.
func (m *Manager) Member(id string, restore bool, freeze func(bool)) (string, error) {
	if !regexp.MustCompile("^[0-9a-f]{32}$").MatchString(id) {
		return "", fmt.Errorf("用户编号无效")
	}
	m.ops.Lock()
	m.Lock()
	c := m.settings
	if m.stats.Running || c.Serial == "" {
		m.Unlock()
		m.ops.Unlock()
		return "", fmt.Errorf("请先设置备份盘，并等待其他硬盘任务结束")
	}
	previous := m.stats
	m.stats = task{Running: true, Kind: "本机维护", Stage: "处理中", Started: time.Now().UnixMilli()}
	m.Unlock()
	m.ops.Unlock()
	defer func() { m.Lock(); m.stats = previous; m.scanned = time.Time{}; m.Unlock() }()
	all, e := diskList()
	if e != nil {
		return "", e
	}
	if h := m.Health(); !restore && h.backupBlocked() {
		return "", fmt.Errorf("备份盘故障或检测中")
	}
	v, repo, e := dest(c, all)
	if e != nil {
		return "", e
	}
	members := join(repo, "Members")
	dir := join(members, id)
	objects, versions := join(dir, "Objects"), join(dir, "Snapshots")
	for _, path := range []string{filepath.Dir(repo), repo, members, dir, objects, versions} {
		if e = folder(path, !restore); e != nil {
			return "", e
		}
	}
	work := &Manager{}
	if restore {
		files, err := names(versions, stampPattern)
		if err != nil {
			return "", err
		}
		if len(files) == 0 {
			return "", fmt.Errorf("该用户还没有备份版本")
		}
		s, err := unpackFor(join(versions, files[0]), c.Vault, id)
		if err != nil {
			return "", err
		}
		dst, _, err := source(all)
		if err != nil {
			return "", err
		}
		if err = work.restoreFor(s, objects, dst, id); err != nil {
			return "", err
		}
		return fmt.Sprintf("恢复成功，共 %d 个原件。%s", len(s.items), work.stats.Note), nil
	}
	userRoot := join(home, "TaoUsers", id)
	for _, path := range []string{filepath.Dir(userRoot), userRoot, join(userRoot, "Trash")} {
		if e = folder(path, false); e != nil {
			return "", e
		}
	}
	freeze(true)
	s, e := captureMedia(userRoot, newSnapshot())
	freeze(false)
	if e != nil {
		return "", e
	}
	s.meta["member.id"] = []byte(c.Vault + "/" + id)
	var guard copyGuard = m
	if c.riskEnabled() {
		guard = riskRun{m, c}
	}
	if e = guard.backupPermit(); e != nil {
		return "", e
	}
	if e = work.saveSnapshot(s, v, objects, versions, userRoot, guard); e != nil {
		return "", e
	}
	m.health.lastMember.Store(id, time.Now().UnixMilli())
	return fmt.Sprintf("备份成功，共 %d 个原件，新增 %d 个。%s · %s", len(s.items), work.stats.Done, work.stats.Note, dir), nil
}
