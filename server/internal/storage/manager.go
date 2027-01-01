package storage

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"taodrive/internal/pool"
	"time"
)

type task struct {
	ReadBackRequired                          bool
	Running                                   bool
	Kind, Stage, Note                         string
	Started, Bytes, Total, Speed              int64
	Count, Pending, Done                      int
	Phase, Version, Hint                      string
	Scanned, Reused, Archive, Trash, ReadBack int
}
type entry struct {
	At         int64
	Kind, Text string
	OK         bool
	Hint       string `json:",omitempty"`
	Summary    *task  `json:",omitempty"`
}
type history struct {
	Serial, Vault string
	Last, Next    int64
	Records       []entry
	LastCount     int
	LastVersion   string `json:",omitempty"`
}
type Manager struct {
	inventory  indexCache
	health     monitorState
	wakeHealth chan struct{}
	sync.Mutex
	ops             sync.Mutex
	checkingObjects bool // protected by ops, prevents relocating objects during a scrub
	freeze          func(bool)
	settings        config
	stats           task
	log             history
	copyStart       time.Time
	lastRequest     string
	cache           []volume
	scanned         time.Time
	warning         string
}
type command struct {
	Action, Letter, Serial, Version, Clock, Request string
	Hours                                           int
	IDs                                             []string
}

func Start(dir string, lock func(bool)) *Manager {
	home = filepath.Dir(dir)
	if p, e := filepath.EvalSymlinks(home); e == nil {
		home = p
	}
	vault = join(home, "TaoVault")
	configPath = join(home, "TaoBackup.json")
	m := &Manager{freeze: lock}
	c, e := readConfig()
	if e == nil {
		m.settings = c
		if b, e := loadFile(join(home, "TaoBackup-state.json")); e == nil {
			var h history
			if json.Unmarshal(b, &h) == nil && h.Serial == c.Serial && h.Vault == c.Vault {
				m.log = h
			}
		}
		if !validPlan(c.Hours, c.Clock) {
			m.settings.Hours = 0
			m.warning = "时间设置无效，请重新设置备份频率"
		}
		if m.log.Next == 0 || m.settings.Hours == 0 {
			m.reschedule()
		}
	} else if _, e := os.Stat(configPath); !os.IsNotExist(e) {
		m.warning = "读取备份配置失败，请核对后重新选盘"
	}
	m.wakeHealth = make(chan struct{}, 1)
	go m.watchHealth()
	go m.ticker()
	return m
}
func validPlan(h int, clock string) bool {
	if h == 0 || h == 1 || h == 6 {
		return true
	}
	_, err := time.Parse("15:04", clock)
	return h == 24 && err == nil
}
func (m *Manager) reschedule() {
	c := m.settings
	m.log.Next = 0
	now := time.Now()
	switch c.Hours {
	case 1, 6:
		m.log.Next = now.Add(time.Duration(c.Hours) * time.Hour).UnixMilli()
	case 24:
		t, e := time.Parse("15:04", c.Clock)
		if e != nil {
			return
		}
		next := time.Date(now.Year(), now.Month(), now.Day(), t.Hour(), t.Minute(), 0, 0, now.Location())
		if !next.After(now) {
			next = next.AddDate(0, 0, 1)
		}
		m.log.Next = next.UnixMilli()
	}
}
func (m *Manager) saveLog() {
	m.log.Serial = m.settings.Serial
	m.log.Vault = m.settings.Vault
	b, _ := json.Marshal(m.log)
	if e := atomic(join(home, "TaoBackup-state.json"), bytes.NewReader(b), "", true); e != nil {
		m.warning = "无法保存任务记录，请检查服务目录写入权限"
	}
}
func (m *Manager) ticker() {
	t := time.NewTicker(15 * time.Second)
	defer t.Stop()
	for now := range t.C {
		if h := m.Health(); h.backupBlocked() {
			continue
		}
		m.Lock()
		due := m.log.Next > 0 && now.UnixMilli() >= m.log.Next && !m.stats.Running
		m.Unlock()
		if due {
			m.ops.Lock()
			m.Lock()
			if m.log.Next > 0 && now.UnixMilli() >= m.log.Next && !m.stats.Running {
				m.launch(command{Action: "auto"})
			}
			m.Unlock()
			m.ops.Unlock()
		}
	}
}
func (m *Manager) plan(total, pending int, size int64) {
	m.Lock()
	defer m.Unlock()
	m.stats.Count = total
	m.stats.Pending = pending
	m.stats.Total = size
	m.copyStart = time.Now()
	m.stats.Stage = "正在复制"
	m.stats.Phase = "copy"
	if pending == 0 {
		m.stats.Stage = "正在保存版本"
		m.stats.Phase = "commit"
	}
}
func (m *Manager) Write(b []byte) (int, error) {
	m.Lock()
	m.stats.Bytes += int64(len(b))
	if d := time.Since(m.copyStart); d >= time.Second {
		m.stats.Speed = int64(float64(m.stats.Bytes) / d.Seconds())
	}
	m.Unlock()
	return len(b), nil
}
func (m *Manager) finishedFile() {
	m.Lock()
	defer m.Unlock()
	m.stats.Done++
	if m.stats.ReadBackRequired {
		m.stats.ReadBack++
	}
	m.stats.Phase = "copy"
	m.stats.Stage = "正在复制"
	if m.stats.Done == m.stats.Pending {
		m.stats.Stage = "正在保存索引"
		m.stats.Phase = "commit"
	}
}
func (m *Manager) note(s string) { m.Lock(); m.stats.Note = s; m.Unlock() }
func (m *Manager) launch(q command) {
	c := m.settings
	kind := "手动备份"
	if q.Action == "auto" {
		kind = "自动备份"
	}
	if q.Action == "manual-risk" {
		kind = "风险盘单次备份"
	}
	if q.Action == "restore" {
		kind = "恢复副本"
	}
	guarded := q.Action == "manual-risk" || c.riskEnabled() && q.Action != "restore"
	m.stats = task{Running: true, ReadBackRequired: guarded, Kind: kind, Stage: "正在核对磁盘与原件", Started: time.Now().UnixMilli()}
	go func() {
		err := m.run(c, q)
		if err == nil && q.Action != "restore" && !guarded {
			m.phase("protect", "正在设置只读保护")
			if e := m.Protect(); e != nil {
				m.note("备份已写入，但只读保护设置失败")
			}
		}
		m.Lock()
		defer m.Unlock()
		m.scanned = time.Time{}
		s := &m.stats
		s.Running = false
		now := time.Now().UnixMilli()
		s.Stage = "已完成"
		if err != nil {
			s.Stage = "未完成"
			s.Note = err.Error()
		} else if q.Action != "restore" {
			m.log.Last = now
			m.log.LastVersion = s.Version
			m.log.LastCount = s.Count
			s.Note = fmt.Sprintf("共 %d 个，新增 %d 个 · %s", s.Count, s.Done, s.Note)
			if guarded {
				s.Note += " · 已回读，不能据此清理原件"
			}
		}
		if q.Action != "restore" && (q.Action == "auto" || m.settings.Hours != 24) {
			m.reschedule()
		}
		s.Hint = failureHint(err, s.Phase)
		report := *s
		report.Note = ""
		report.Hint = ""
		m.log.Records = append([]entry{{At: now, Kind: s.Kind, Text: s.Note, OK: err == nil, Hint: s.Hint, Summary: &report}}, m.log.Records...)
		if len(m.log.Records) > 50 {
			m.log.Records = m.log.Records[:50]
		}
		m.saveLog()
		fmt.Println("TaoDrive", kind, s.Stage, s.Note)
	}()
}
func repoPaths(c config, all []volume) (string, string, error) {
	_, path, err := dest(c, all)
	if err != nil {
		return "", "", err
	}
	versions, objects := join(path, "Snapshots"), join(path, "Objects")
	for _, p := range []string{filepath.Dir(path), path, versions, objects} {
		if e := folder(p, false); e != nil {
			return "", "", fmt.Errorf("尚无可读取的备份，或备份目录不可用")
		}
	}
	return versions, objects, nil
}
func (m *Manager) run(c config, q command) error {
	all, e := diskList()
	if e != nil {
		return e
	}
	if q.Action == "manual-risk" || c.riskEnabled() && q.Action != "restore" {
		guard := riskRun{m, c}
		if e := guard.backupPermit(); e != nil {
			return e
		}
		return m.backup(c, all, guard)
	}
	if q.Action != "restore" {
		if h := m.Health(); h.backupBlocked() {
			return fmt.Errorf("备份盘故障或正在检测，请更换或核对硬盘")
		}
		return m.backup(c, all, m)
	}
	versions, objects, e := repoPaths(c, all)
	if e != nil {
		return e
	}
	s, e := unpack(join(versions, q.Version), c.Vault)
	if e != nil {
		return e
	}
	dst, e := lookup(all, letter(home))
	if e != nil {
		return e
	}
	if len(q.IDs) > 0 {
		return m.recoverFiles(s, objects, dst, q.IDs)
	}
	return m.restore(s, objects, dst)
}
func (m *Manager) volumes(force bool) ([]volume, error) {
	m.Lock()
	cache, age := m.cache, time.Since(m.scanned)
	m.Unlock()
	if !force && len(cache) > 0 && age < 25*time.Second {
		return cache, nil
	}
	all, e := diskList()
	if e == nil {
		m.Lock()
		m.cache = all
		m.scanned = time.Now()
		m.Unlock()
	}
	return all, e
}
func (m *Manager) status(force bool) map[string]any {
	all, e := m.volumes(force)
	health := m.Health()
	m.Lock()
	c, h, t, warn := m.settings, m.log, m.stats, m.warning
	m.Unlock()
	root := ""
	out := map[string]any{"IgnoreBackupRisk": c.riskEnabled(), "DiskHealth": health, "Letter": c.Letter, "Serial": c.Serial, "Hours": c.Hours, "Clock": c.Clock, "Task": t, "Log": h, "Warning": warn}
	defer func() { out["Overview"] = m.view(c, h, t, health, root, force) }()
	if e != nil {
		out["Warning"] = e.Error()
		return out
	}
	src, id, e := source(all)
	if e != nil {
		out["Warning"] = e.Error()
		return out
	}
	out["Main"] = src
	if src.Disk < 0 {
		out["Warning"] = "主盘编号未知，暂时仅显示容量。请检查 Windows 磁盘管理"
	}
	choices := []volume{}
	for _, v := range all {
		if src.Disk >= 0 && v.Disk >= 0 && v.Disk != src.Disk && v.Serial != src.Serial && v.Size > 0 && (v.Format == "NTFS" || v.Format == "exFAT" || v.Format == "ReFS") {
			choices = append(choices, v)
		}
	}
	out["Choices"] = choices
	out["Pool"] = pool.List()
	if src.Health == "Warning" || src.Health == "Unhealthy" {
		out["Warning"] = "Windows 报告主盘健康状态异常，请及时备份"
	}
	if c.Letter != "" {
		if v, path, e := dest(c, all); e == nil && c.Vault == id {
			root = path
			out["Target"] = v
			if v.Health == "Warning" || v.Health == "Unhealthy" {
				out["Warning"] = "Windows 报告备份盘健康状态异常，请检查硬盘"
			}
		} else if e != nil {
			out["Warning"] = e.Error()
		}
	}
	if health.Warning != "" {
		out["Warning"] = health.Warning + " " + warn
	}
	return out
}
func (m *Manager) act(q command) error {
	m.Lock()
	if q.Request != "" && q.Request == m.lastRequest {
		m.Unlock()
		return nil
	}
	if m.stats.Running {
		m.Unlock()
		return fmt.Errorf("已有任务运行中，请等待完成")
	}
	c := m.settings
	m.Unlock()
	if q.Request == "" || len(q.Request) > 80 {
		return fmt.Errorf("无效的任务编号")
	}
	switch q.Action {
	case "choose":
		if m.checkingObjects {
			return fmt.Errorf("备份盘正在核验，请完成后再换盘")
		}
		all, e := m.volumes(true)
		if e != nil {
			return e
		}
		_, id, e := source(all)
		if e != nil {
			return e
		}
		v, e := lookup(all, q.Letter)
		if e != nil || v.Serial != q.Serial {
			return fmt.Errorf("磁盘信息已改变，请刷新后重新选择")
		}
		c = config{Letter: v.Letter, Serial: v.Serial, Vault: id}
		if _, _, e = dest(c, all); e != nil {
			return e
		}
	case "risk-on", "risk-off":
		if c.Serial == "" || q.Serial != c.Serial || q.Letter != c.Letter {
			return fmt.Errorf("备份目标已改变，请刷新后确认")
		}
		if q.Action == "risk-on" {
			all, err := m.volumes(true)
			if err != nil {
				return err
			}
			if _, _, err = dest(c, all); err != nil {
				return err
			}
			c.RiskVolume = c.Letter + "-" + c.Serial
		} else {
			c.RiskVolume = ""
		}
	case "schedule", "backup", "restore":
		if q.Action == "backup" {
			if h := m.Health(); h.backupBlocked() {
				return fmt.Errorf("备份已暂停 · %s", h.Warning)
			}
		}
		if c.Serial == "" || c.Serial != q.Serial || c.Letter != q.Letter {
			return fmt.Errorf("请刷新并确认当前备份盘")
		}
		if q.Action == "schedule" {
			if !validPlan(q.Hours, q.Clock) {
				return fmt.Errorf("无效的备份频率")
			}
			c.Hours = q.Hours
			c.Clock = q.Clock
		}
		if q.Action == "restore" {
			if !stampPattern.MatchString(q.Version) {
				return fmt.Errorf("版本编号无效")
			}
			for _, id := range q.IDs {
				if !fileID.MatchString(id) {
					return fmt.Errorf("原件编号无效")
				}
			}
		}
	default:
		return fmt.Errorf("未知操作")
	}
	m.Lock()
	defer m.Unlock()
	policy := q.Action == "risk-on" || q.Action == "risk-off"
	if policy || q.Action == "choose" || q.Action == "schedule" {
		b, _ := json.MarshalIndent(c, "", "  ")
		if e := atomic(configPath, bytes.NewReader(b), "", true); e != nil {
			return fmt.Errorf("无法保存设置，请检查程序目录写入权限")
		}
		if m.settings.Serial != c.Serial || m.settings.Vault != c.Vault {
			m.log = history{}
			m.stats = task{}
		}
		m.settings = c
		select {
		case m.wakeHealth <- struct{}{}:
		default:
		}
		m.warning = ""
		// Toggling risk handling must not discard a due backup.
		if !policy {
			m.reschedule()
			m.saveLog()
		}
	} else {
		m.launch(q)
	}
	m.lastRequest = q.Request
	return nil
}
func (m *Manager) api(r *http.Request) (any, error) {
	m.ops.Lock()
	defer m.ops.Unlock()
	if r.Method == "POST" {
		var q command
		b, e := io.ReadAll(io.LimitReader(r.Body, 2<<20))
		if e != nil || len(b) >= 2<<20 || json.Unmarshal(b, &q) != nil {
			return nil, fmt.Errorf("请求无效或选择过多")
		}
		if e = m.act(q); e != nil {
			return nil, e
		}
	} else if r.Method != "GET" {
		return nil, fmt.Errorf("不支持的请求")
	}
	query := r.URL.Query()
	if query.Get("versions") == "1" {
		all, e := m.volumes(true)
		if e != nil {
			return nil, e
		}
		m.Lock()
		c := m.settings
		m.Unlock()
		dir, _, e := repoPaths(c, all)
		if e != nil {
			return nil, e
		}
		if name := query.Get("name"); name != "" {
			if !stampPattern.MatchString(name) {
				return nil, fmt.Errorf("无效版本")
			}
			s, e := unpack(join(dir, name), c.Vault)
			if e != nil {
				return nil, e
			}
			return map[string]any{"Items": s.items}, nil
		}
		versions, e := names(dir, stampPattern)
		if e != nil {
			return nil, e
		}
		return map[string]any{"Versions": versions}, nil
	}
	return m.status(query.Get("refresh") == "1"), nil
}
func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	data, e := m.api(r)
	if e != nil {
		data = map[string]string{"Error": e.Error()}
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(data)
}

func (m *Manager) Dashboard() map[string]any { return m.status(false) }
func (m *Manager) Active() bool              { m.Lock(); defer m.Unlock(); return m.stats.Running }
func (m *Manager) Manual() error {
	m.ops.Lock()
	defer m.ops.Unlock()
	m.Lock()
	c := m.settings
	m.Unlock()
	return m.act(command{Action: "backup", Letter: c.Letter, Serial: c.Serial, Request: time.Now().String()})
}

func (m *Manager) Expand(letter string) error {
	m.ops.Lock()
	defer m.ops.Unlock()
	if m.checkingObjects {
		return fmt.Errorf("备份盘正在核验，请完成后再扩容")
	}
	vs, e := diskList()
	if e != nil {
		return e
	}
	src, id, e := source(vs)
	if e != nil {
		return e
	}
	v, e := lookup(vs, letter)
	if e != nil {
		return e
	}
	m.Lock()
	c := m.settings
	busy := m.stats.Running
	m.Unlock()
	if busy || src.Disk < 0 || v.Disk < 0 || v.Disk == src.Disk || v.Format != "NTFS" {
		return fmt.Errorf("需要空闲的独立 NTFS 盘")
	}
	if c.Serial != "" {
		b, _, err := dest(c, vs)
		if err != nil || b.Disk == v.Disk {
			return fmt.Errorf("请检查备份盘，不能与扩展盘共用")
		}
	}
	for _, ext := range pool.List() {
		for _, d := range vs {
			if d.Serial == ext.Serial && d.Disk == v.Disk {
				return fmt.Errorf("磁盘已加入")
			}
		}
	}
	return pool.Add(letter, v.Serial, id)
}

// Called only on the final path into a process shutdown. Hold the same
// admission lock used by the periodic backup until the old process exits.
func (m *Manager) ReserveUpdate() bool {
	if !m.ops.TryLock() {
		return false
	}
	if m.Active() || m.checkingObjects {
		m.ops.Unlock()
		return false
	}
	return true
}

// Guarded copies are limited to a local one-shot or the selected volume's
// opt-in policy. Repairs, rotation, cleanup and release never use it.
type copyGuard interface{ backupPermit() error }
type riskRun struct {
	m *Manager
	c config
}

func (r riskRun) backupPermit() error {
	h := r.m.Health()
	r.m.Lock()
	same := r.c == r.m.settings
	r.m.Unlock()
	if !same || h.At == 0 || h.TargetOffline || h.MainRisk || h.Main == "主盘不可识别" || strings.Contains(h.Main, "离线") || time.Since(time.UnixMilli(h.At)) > 12*time.Minute || time.Since(time.UnixMilli(h.At)) < 0 || (h.Hold && !h.TargetRisk) {
		return fmt.Errorf("磁盘已变化或原库不可用，已停止本次备份")
	}
	return nil
}
func (m *Manager) ManualRisk(letter, serial string) error {
	m.ops.Lock()
	defer m.ops.Unlock()
	m.Lock()
	c := m.settings
	active := m.stats.Running || m.checkingObjects
	m.Unlock()
	if active || letter == "" || serial == "" || c.Serial != serial || c.Letter != letter {
		return fmt.Errorf("当前盘或任务有变化，请重新确认")
	}
	h := m.Health()
	if !h.TargetRisk || h.TargetOffline || h.MainRisk {
		return fmt.Errorf("磁盘状态有变化，请刷新后重新确认")
	}
	if e := (riskRun{m, c}).backupPermit(); e != nil {
		return e
	}
	m.Lock()
	defer m.Unlock()
	if m.stats.Running || c != m.settings {
		return fmt.Errorf("已有任务或配置已改变")
	}
	m.launch(command{Action: "manual-risk"})
	return nil
}

func (m *Manager) BackupRisk(letter, serial string, enabled bool) error {
	m.ops.Lock()
	defer m.ops.Unlock()
	action := "risk-off"
	if enabled {
		action = "risk-on"
	}
	return m.act(command{Action: action, Letter: letter, Serial: serial, Request: time.Now().String()})
}
