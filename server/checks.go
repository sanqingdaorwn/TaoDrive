package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"taodrive/internal/storage"
	"time"
)

// One persistent, independently controllable job per library. No requests,
// credentials or phone media are held by the worker.
type checkInfo struct {
	Current, Repairing                                              string
	Repaired, OriginalErrors, BackupErrors                          int
	Run, Status, Note                                               string
	Total, Done, Safe, Single, Failed, Skipped, Unavailable, Reused int
	Started, Finished                                               int64
	Full                                                            bool
}
type checkFile struct {
	checkInfo
	Rows []storage.ReviewRow
}
type replicaJob struct {
	mu          sync.Mutex
	disk        sync.Mutex
	state       checkFile
	dir, member string
	owner       *storage.Manager
	auditing    bool
	active      bool
	stopping    bool
}

var heavyRequests atomic.Int32
var lastDemand atomic.Int64
var reviewSlots = make(chan struct{}, 1)
var closing atomic.Bool

func (j *replicaJob) file() string { return filepath.Join(j.dir, "Catalog", "CopyCheck-v1.json") }
func (d *Drive) initCheck(owner *storage.Manager) {
	j := &d.check
	j.dir = d.root
	j.member = d.memberID
	j.owner = owner
	j.state.Status = "idle"
	if err := os.MkdirAll(filepath.Dir(j.file()), 0700); err != nil {
		j.state.Note = "无法创建检查记录目录"
		return
	}
	raw, e := os.ReadFile(j.file())
	if os.IsNotExist(e) {
		return
	}
	var last checkFile
	if e != nil || json.Unmarshal(raw, &last) != nil || last.Done != len(last.Rows) || last.Total < last.Done || !valid.MatchString(last.Run) {
		j.state.Note = "上次的进度无法读取，请重新检查"
		return
	}
	// 0.9.4 did not distinguish the two sides. Only recover a more
	// specific diagnosis when the earlier report explicitly named that item.
	if j.member == "" && last.Failed > 0 && last.OriginalErrors+last.BackupErrors == 0 {
		if b, err := os.ReadFile(filepath.Join(j.dir, "Integrity.txt")); err == nil {
			failed := map[string]bool{}
			for _, line := range strings.Split(string(b), "\n") {
				if strings.Contains(line, "在库文件的备份 · ") {
					fields := strings.Fields(line)
					if len(fields) > 0 {
						failed[fields[len(fields)-1]] = true
					}
				}
			}
			for i, row := range last.Rows {
				if row.State == "error" && failed[row.ID] {
					last.Rows[i].State = "backup_error"
					last.BackupErrors++
				}
			}
		}
	}
	j.state = last
	if last.Status == "running" {
		j.state.Status = "paused"
		j.state.Current = ""
		j.state.Repairing = ""
		if !d.disabled {
			go func() {
				for !closing.Load() {
					time.Sleep(10 * time.Second)
					h := j.owner.Health()
					if h.At == 0 {
						continue
					}
					if h.Risk {
						return
					}
					_ = j.command("resume", last.Run)
					return
				}
			}()
		}
	}
}
func (j *replicaJob) info() checkInfo { j.mu.Lock(); defer j.mu.Unlock(); return j.state.checkInfo }
func (j *replicaJob) save() error {
	j.disk.Lock()
	defer j.disk.Unlock()
	// Completed rows are immutable; only the slice header changes on append.
	j.mu.Lock()
	v := j.state
	j.mu.Unlock()
	data, err := json.Marshal(v)
	if err != nil {
		return err
	}
	return durable(j.file(), data)
}
func (j *replicaJob) command(op, run string) error {
	if j.owner != nil && op != "pause" && op != "cancel" {
		h := j.owner.Health()
		if h.Risk || h.At == 0 {
			return errors.New(h.Warning)
		}
	}
	j.mu.Lock()
	if j.stopping || closing.Load() {
		j.mu.Unlock()
		return errors.New("服务正在退出")
	}
	if run != j.state.Run {
		j.mu.Unlock()
		return errors.New("检查状态已变化，请刷新")
	}
	status := j.state.Status
	switch op {
	case "pause", "cancel":
		if status != "running" && !(op == "cancel" && status == "paused") {
			j.mu.Unlock()
			return errors.New("没有对应的任务")
		}
		j.state.Current = ""
		j.state.Repairing = ""
		if op == "pause" {
			j.state.Status = "paused"
		} else {
			j.state.Status = "cancelled"
			j.state.Finished = time.Now().UnixMilli()
		}
		j.mu.Unlock()
		if j.save() != nil {
			return errors.New("无法保存进度，请检查磁盘空间")
		}
		return nil
	case "start", "full", "resume":
		if j.active || j.auditing || status == "running" {
			j.mu.Unlock()
			return errors.New("上一项操作尚未结束，请稍后再试")
		}
		if op == "resume" && status != "paused" && status != "failed" {
			j.mu.Unlock()
			return errors.New("当前没有暂停的检查")
		}
	default:
		j.mu.Unlock()
		return errors.New("不支持的副本检查指令")
	}
	prior := j.state
	full := op == "full" || op == "resume" && prior.Full
	started := time.Now().UnixMilli()
	if op == "resume" {
		started = prior.Started
	}
	if op == "resume" {
		// Retain the last durable checkpoint until the new work list is ready.
		j.state.Status = "running"
		j.state.Finished = 0
		j.state.Note = "正在核对上次进度"
	} else {
		j.state = checkFile{checkInfo: checkInfo{Run: token(), Status: "running", Started: started, Full: full, Note: "正在读取归档和备份索引"}}
	}
	j.active = true
	j.mu.Unlock()
	if j.save() != nil {
		j.mu.Lock()
		j.active = false
		j.state = prior
		j.mu.Unlock()
		return errors.New("无法写入进度，请检查服务目录和磁盘空间")
	}
	go j.worker(prior, op == "resume")
	return nil
}
func acquireReview() bool {
	select {
	case reviewSlots <- struct{}{}:
		return true
	case <-time.After(180 * time.Millisecond):
		return false
	}
}
func (j *replicaJob) proceed() bool {
	j.mu.Lock()
	ok := !j.stopping && j.state.Status == "running"
	j.mu.Unlock()
	return ok && !closing.Load()
}
func (s *checkFile) appendRow(row storage.ReviewRow, reused bool) {
	s.Rows = append(s.Rows, row)
	s.Done++
	if row.Repaired {
		s.Repaired++
	}
	if row.State == "backup_error" {
		s.BackupErrors++
	}
	if row.State == "original_error" {
		s.OriginalErrors++
	}
	switch row.State {
	case "safe":
		s.Safe++
	case "single":
		s.Single++
	case "unavailable":
		s.Unavailable++
	case "absent":
		s.Skipped++
	default:
		s.Failed++
	}
	if reused {
		s.Reused++
	}
}
func (j *replicaJob) worker(prior checkFile, resume bool) {
	defer func() {
		j.mu.Lock()
		j.state.Current = ""
		j.state.Repairing = ""
		j.mu.Unlock()
		if j.save() != nil {
			j.mu.Lock()
			j.state.Status = "failed"
			j.state.Note = "无法保存检查结果，请检查剩余空间"
			j.mu.Unlock()
		}
		j.mu.Lock()
		j.active = false
		j.mu.Unlock()
	}()
	fail := func(note string) {
		j.mu.Lock()
		defer j.mu.Unlock()
		if j.state.Status == "running" {
			j.state.Status = "failed"
			j.state.Note = note
		}
	}
	info := j.info()
	previous := make(map[string]storage.ReviewRow)
	if !info.Full || resume {
		for _, v := range prior.Rows {
			if !info.Full || v.At >= info.Started {
				previous[v.ID] = v
			}
		}
	}
	entries, e := os.ReadDir(filepath.Join(j.dir, "Archive"))
	if e != nil {
		fail("无法列出归档目录")
		return
	}
	ids := make([]string, 0, len(entries)/2)
	for _, f := range entries {
		if id, ok := strings.CutSuffix(f.Name(), ".json"); ok && valid.MatchString(id) {
			ids = append(ids, id)
		}
	}
	if !j.proceed() {
		return
	}
	src := j.owner.Review(j.member)
	src.Repairing = func(id string) { j.mu.Lock(); j.state.Repairing = id; j.mu.Unlock() }
	rebuilt := checkFile{checkInfo: checkInfo{Run: info.Run, Status: "running", Started: info.Started, Full: info.Full, Total: len(ids), Note: src.Note}}
	if resume {
		rebuilt.Run = token()
		// Validate metadata before publishing a new cursor. A pause or power
		// loss while walking these entries leaves the previous rows intact.
		pending := make([]string, 0, len(ids))
		for _, id := range ids {
			if !j.proceed() {
				return
			}
			if old, ok := previous[id]; ok {
				if row, reused := src.Check(j.dir, id, old, nil, j.proceed); reused {
					rebuilt.appendRow(row, true)
					continue
				}
			}
			pending = append(pending, id)
		}
		ids = pending
	}
	j.mu.Lock()
	if j.state.Status != "running" || j.stopping || closing.Load() {
		j.mu.Unlock()
		return
	}
	j.state = rebuilt
	j.mu.Unlock()
	if resume && j.save() != nil {
		fail("保存续跑记录失败，请检查剩余空间")
		return
	}
	last := time.Now()
	buf := make([]byte, 512<<10)
	permit := func() bool {
		if !j.proceed() {
			return false
		}
		if j.owner != nil && j.owner.Health().Risk {
			fail("检测到硬盘故障，检查已停止")
			return false
		}
		if heavyRequests.Load() > 0 || time.Now().UnixMilli()-lastDemand.Load() < 800 || (j.owner != nil && j.owner.Active()) {
			time.Sleep(24 * time.Millisecond)
		}
		return j.proceed()
	}
	for i, id := range ids {
		if !j.proceed() {
			return
		}
		// Only one background digest reads the disk at a time, across accounts.
		for !acquireReview() {
			if !j.proceed() {
				return
			}
		}
		if !j.proceed() {
			<-reviewSlots
			return
		}
		if heavyRequests.Load() > 0 {
			time.Sleep(8 * time.Millisecond)
		}
		if j.owner != nil && j.owner.Health().Risk {
			<-reviewSlots
			fail("硬盘告警，任务已停止")
			return
		}
		j.mu.Lock()
		j.state.Current = id
		j.mu.Unlock()
		row, reused := src.Check(j.dir, id, previous[id], buf, permit)
		<-reviewSlots
		j.mu.Lock()
		if j.state.Status != "running" || j.stopping || closing.Load() {
			j.mu.Unlock()
			return
		}
		j.state.Current = ""
		j.state.appendRow(row, reused)
		j.mu.Unlock()
		if (i+1)%max(64, len(ids)/40) == 0 || time.Since(last) > 4*time.Second {
			if j.save() != nil {
				fail("保存进度失败，请检查硬盘后继续")
				return
			}
			last = time.Now()
		}
	}
	j.mu.Lock()
	if j.state.Status == "running" && !closing.Load() {
		j.state.Status = "done"
		j.state.Finished = time.Now().UnixMilli()
	}
	j.mu.Unlock()
}
func (j *replicaJob) serve(w http.ResponseWriter, r *http.Request) {
	if r.Method == "POST" {
		var q struct{ Op, Run string }
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 1024)).Decode(&q) != nil {
			bad(w, 400)
			return
		}
		if e := j.command(q.Op, q.Run); e != nil {
			send(w, map[string]string{"Error": e.Error()})
			return
		}
	} else if r.Method != "GET" {
		bad(w, 405)
		return
	}
	q := r.URL.Query()
	offset, _ := strconv.Atoi(q.Get("offset"))
	j.mu.Lock()
	s := j.state
	if q.Get("run") != s.Run || offset < 0 || offset > s.Done {
		offset = 0
	}
	end := min(s.Done, offset+384)
	// Never hold the job lock while sending a page over the network.
	j.mu.Unlock()
	type visible struct {
		ID, State string
		At        int64
	}
	rows := make([]visible, 0, end-offset)
	for _, x := range s.Rows[offset:end] {
		rows = append(rows, visible{x.ID, x.State, x.At})
	}
	health := j.owner.Health()
	if j.member != "" {
		health.Main = ""
		health.Target = ""
		health.Allowed = false
	}
	send(w, struct {
		DiskHealth storage.DiskReport
		checkInfo
		Rows         []visible
		Offset, Next int
		Now          int64
	}{health, s.checkInfo, rows, offset, end, time.Now().UnixMilli()})
}

func (a *accounts) checkpointJobs() {
	closing.Store(true)
	a.RLock()
	defer a.RUnlock()
	for _, u := range a.entries {
		j := &u.drive.check
		j.mu.Lock()
		j.stopping = true
		save := j.active
		j.mu.Unlock()
		if save {
			if err := j.save(); err != nil {
				log.Print(fmt.Errorf("保存检查进度: %w", err))
			}
		}
	}
}

func yieldDisk() {
	if heavyRequests.Load() > 0 || time.Now().UnixMilli()-lastDemand.Load() < 800 {
		time.Sleep(24 * time.Millisecond)
	}
}

// Backup completion is persisted by the owner history. Member callbacks are isolated.
func (d *Drive) autoReview() {
	for !closing.Load() {
		time.Sleep(time.Minute)
		h := d.storage.Health()
		if h.At == 0 || h.Risk || d.storage.Active() || d.stats.busy.Load() {
			continue
		}
		d.users.RLock()
		list := []*Drive{}
		for _, u := range d.users.entries {
			if !u.profile.Disabled {
				list = append(list, u.drive)
			}
		}
		d.users.RUnlock()
		for _, user := range list {
			j := &user.check
			s := j.info()
			if s.Status == "paused" || s.Status == "running" {
				continue
			}
			last := d.storage.LastBackup(j.member)
			now := time.Now().UnixMilli()
			if s.Status == "failed" && now-s.Started < 3600000 {
				continue
			}
			if now-max(s.Started, s.Finished) >= 86400000 || last > s.Started && s.Status != "cancelled" || s.Status == "cancelled" && last > s.Finished {
				_ = j.command("start", s.Run)
			}
		}
	}
}
