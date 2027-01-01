package storage

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"
)

// This is an inventory of commit markers, not an integrity check. Never open
// media, unpack a snapshot, create directories or repair data in the UI poll.
type indexView struct {
	State, Hint, Latest string
	Versions            int
	ReadAt              int64
}
type backupView struct {
	indexView
	Plan, PlanHint string
	Due, Blocked   bool
	Now            int64
}
type indexCache struct {
	sync.Mutex
	settings   config
	last       int64
	view       indexView
	generation uint64
}

func inspectIndex(root string, h history) indexView {
	result := indexView{State: "unknown", Hint: "暂时无法读取备份目录，不能确认当前副本", ReadAt: time.Now().UnixMilli()}
	missing := func() indexView {
		result.State = "empty"
		result.Hint = "当前盘没有找到已保存的备份版本，请保留原件"
		if h.Last > 0 {
			result.State = "missing"
			result.Hint = "曾有备份成功记录，但当前盘未找到版本，请核对硬盘和目录"
		}
		return result
	}
	versions := join(root, "Snapshots")
	for _, path := range []string{filepath.Dir(root), root, versions} {
		if e := folder(path, false); e != nil {
			if os.IsNotExist(e) {
				return missing()
			}
			return result
		}
	}
	rows, e := names(versions, stampPattern)
	if e != nil {
		return result
	}
	if len(rows) == 0 {
		return missing()
	}
	result.Versions = len(rows)
	if e = folder(join(root, "Objects"), false); e != nil {
		result.State = "incomplete"
		result.Hint = "发现版本索引，但副本目录不可用，请保留原件"
		return result
	}
	st, e := regular(join(versions, rows[0]))
	if e != nil || st.Size() < 1 {
		result.State = "incomplete"
		result.Hint = "最新版本索引异常，请先核对备份盘"
		return result
	}
	result.Latest = rows[0][:15]
	if h.LastVersion != "" && rows[0] != h.LastVersion {
		result.State = "changed"
		result.Hint = "当前最新版本与上次备份记录不符，请查看历史版本并复查副本"
		return result
	}
	result.State = "found"
	result.Hint = fmt.Sprintf("找到 %d 个版本索引，文件完整性以副本核验为准", len(rows))
	return result
}

func (m *Manager) view(c config, h history, t task, health DiskReport, root string, refresh bool) backupView {
	now := time.Now().UnixMilli()
	v := backupView{Now: now}
	cache := &m.inventory
	if c.Serial == "" || root == "" {
		v.State = "offline"
		v.Hint = c.Letter + " 盘或原库身份暂时无法确认，请核对硬盘连接"
		if c.Serial == "" {
			v.State = "unset"
			v.Hint = "尚未设置独立备份盘"
		}
		cache.Lock()
		cache.generation++
		cache.view = indexView{}
		cache.Unlock()
	} else {
		cache.Lock()
		age := now - cache.view.ReadAt
		if !refresh && cache.settings == c && cache.last == h.Last && cache.view.ReadAt != 0 && age >= 0 && age < 45000 {
			v.indexView = cache.view
			cache.Unlock()
		} else {
			// A slow disk must not block status and verification pages. Only
			// publish this result if no later inventory request superseded it.
			cache.generation++
			generation := cache.generation
			cache.Unlock()
			v.indexView = inspectIndex(root, h)
			cache.Lock()
			if generation == cache.generation {
				cache.view = v.indexView
				cache.settings = c
				cache.last = h.Last
			}
			cache.Unlock()
		}
	}
	v.Due = c.Hours > 0 && h.Next > 0 && now >= h.Next
	v.Blocked = health.Hold || health.At == 0 || root == ""
	switch {
	case c.Hours == 0:
		v.Plan = "manual"
		v.PlanHint = "未启用自动备份"
	case t.Running && t.Kind == "自动备份":
		v.Plan = "running"
		v.PlanHint = "本次计划正在执行"
	case v.Blocked:
		v.Plan = "blocked"
		v.PlanHint = "自动备份暂停，磁盘保护解除后再执行"
		if root == "" {
			v.PlanHint = "自动备份暂停，等待原备份盘和主库就绪"
		}
		if v.Due {
			v.PlanHint = "计划已到期 · " + v.PlanHint
		}
	case v.Due && t.Running:
		v.Plan = "waiting"
		v.PlanHint = "计划已到期，等待当前任务结束"
	case v.Due:
		v.Plan = "due"
		v.PlanHint = "计划已到期，等待 NAS 调度"
	default:
		v.Plan = "scheduled"
		v.PlanHint = "按 NAS 本地时间执行"
	}
	return v
}

// Lightweight desktop progress, independent of slow volume enumeration.
func (m *Manager) LiveTask() task {
	m.Lock()
	defer m.Unlock()
	return m.stats
}
func (m *Manager) beginScan(count int) {
	m.Lock()
	defer m.Unlock()
	m.stats.Count = count
	m.stats.Phase = "scan"
	m.stats.Stage = "正在盘点已有副本"
}
func (m *Manager) scannedItem(trash, reuse bool) {
	m.Lock()
	defer m.Unlock()
	t := &m.stats
	t.Scanned++
	if trash {
		t.Trash++
	} else {
		t.Archive++
	}
	if reuse {
		t.Reused++
	}
}
func (m *Manager) phase(phase, label string) {
	m.Lock()
	defer m.Unlock()
	m.stats.Phase = phase
	m.stats.Stage = label
}
func (m *Manager) committed(name string) {
	m.Lock()
	defer m.Unlock()
	m.stats.Version = name
	m.stats.Note = "版本 " + name[:15]
}

// A stale or unavailable inventory prevents release of originals. It does
// not by itself prove that the user changed the backup destination.
func (m *Manager) IndexStatus() (available, changed bool) {
	m.Lock()
	c, last := m.settings, m.log.Last
	m.Unlock()
	k := &m.inventory
	k.Lock()
	defer k.Unlock()
	age := time.Since(time.UnixMilli(k.view.ReadAt))
	if c.Serial == "" || k.settings != c || k.last != last || age < 0 || age > 2*time.Minute {
		return false, false
	}
	switch k.view.State {
	case "found":
		return true, false
	case "changed", "missing", "incomplete", "empty":
		return false, true
	}
	return false, false
}
func failureHint(err error, phase string) string {
	if err == nil {
		return ""
	}
	msg := err.Error()
	switch {
	case errors.Is(err, syscall.Errno(112)) || errors.Is(err, syscall.Errno(39)) || strings.Contains(msg, "空间不足"):
		return "目标盘可用空间不足，请检查容量后再试"
	case errors.Is(err, syscall.Errno(23)) || errors.Is(err, syscall.Errno(1117)) || strings.Contains(msg, "重读不符"):
		return "读写或回读校验失败，请保留原件并检查硬盘，不要反复写入"
	case errors.Is(err, os.ErrPermission):
		return "没有读写权限，请检查运行云盘的 Windows 账户和文件夹权限"
	case errors.Is(err, syscall.Errno(32)):
		return "文件正在被占用，请等待使用它的任务结束"
	case strings.Contains(msg, "盘故障") || strings.Contains(msg, "硬盘风险") || strings.Contains(msg, "备份已暂停"):
		return "磁盘保护中，请检查备份目标与主库状态"
	case phase == "commit":
		return "保存版本索引未完成，已写入的对象不能单独作为可恢复版本"
	case phase == "scan":
		return "盘点未完成，请核对主库和备份盘是否在线，保留已有副本"
	}
	return "请保留原件，检查磁盘和上方任务详情后再试"
}
