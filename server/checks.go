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
	Full, Protected                                                 bool
}
type checkFile struct {
	checkInfo
	Scope   string
	Rows    []storage.ReviewRow
	History []storage.ReviewRow `json:",omitempty"`
}
type replicaJob struct {
	originalOnly       bool
	peer               *replicaJob
	admission          *sync.Mutex
	mu                 sync.Mutex
	disk               sync.Mutex
	state              checkFile
	dir, member, epoch string
	owner              *storage.Manager
	auditing           bool
	active             bool
	stopping           bool
}

var heavyRequests atomic.Int32
var lastDemand atomic.Int64
var reviewSlots = make(chan struct{}, 1)
var closing atomic.Bool

func (j *replicaJob) file() string {
	name := "CopyCheck-v1.json"
	if j.originalOnly {
		name = "OriginalCheck-v1.json"
	}
	return filepath.Join(j.dir, "Catalog", name)
}
func (j *replicaJob) blocked() bool {
	if j.owner == nil {
		return j.originalOnly
	}
	report := j.owner.Health()
	if j.originalOnly {
		return !report.OriginalAllowed || report.MainRisk || report.At == 0
	}
	return report.Hold || report.At == 0
}
func (d *Drive) initCheck(owner *storage.Manager) {
	if d.memberID == "" {
		d.originals.originalOnly = true
		d.originals.peer = &d.check
		d.check.peer = &d.originals
		d.initJob(owner, &d.originals)
	}
	d.initJob(owner, &d.check)
}
func (d *Drive) initJob(owner *storage.Manager, j *replicaJob) {
	j.admission = &d.admissionReview
	j.epoch = token()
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
		if j.member == "" && !j.originalOnly {
			mergeReport(j.dir, &j.state)
		}
		return
	}
	var last checkFile
	if e != nil || json.Unmarshal(raw, &last) != nil || last.Done != len(last.Rows) || last.Total < last.Done || !valid.MatchString(last.Run) {
		j.state.Note = "上次的进度无法读取，请重新检查"
		return
	}
	if j.member == "" && !j.originalOnly {
		mergeReport(j.dir, &last)
	}
	if last.Status == "failed" && (strings.Contains(last.Note, "硬盘告警") || strings.Contains(last.Note, "检测到硬盘故障")) {
		last.Protected = true
	}
	j.state = last
	if last.Status == "running" {
		j.state.Status = "paused"
		j.state.Current = ""
		j.state.Repairing = ""
		if !d.disabled && !j.originalOnly {
			go func() {
				for !closing.Load() {
					time.Sleep(10 * time.Second)
					h := j.owner.Health()
					if h.At == 0 {
						continue
					}
					if h.Hold {
						continue
					}
					if j.info().Status == "paused" {
						_ = j.command("resume", last.Run)
					}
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
	if j.admission != nil {
		j.admission.Lock()
		defer j.admission.Unlock()
	}
	if op != "pause" && op != "cancel" {
		if j.blocked() {
			if j.originalOnly {
				return errors.New("主盘或扩展盘的健康信息未通过，已暂停原件核验")
			}
			return errors.New(j.owner.Health().Warning)
		}
		if j.peer != nil {
			j.peer.mu.Lock()
			busy := j.peer.active || j.peer.auditing || j.peer.state.Status == "running"
			j.peer.mu.Unlock()
			if busy {
				return errors.New("已有原件或副本核验正在运行，请先暂停或等待完成")
			}
		}
		if j.originalOnly && j.owner.Active() {
			return errors.New("备份或恢复任务运行中，请稍后再查")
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
	full := j.originalOnly || op == "full" || op == "resume" && prior.Full
	started := time.Now().UnixMilli()
	if op == "resume" {
		started = prior.Started
	}
	if op == "resume" {
		// Retain the last durable checkpoint until the new work list is ready.
		j.state.Status = "running"
		j.state.Protected = false
		j.state.Finished = 0
		j.state.Note = "正在核对上次进度"
	} else {
		j.state = checkFile{History: carryHistory(prior), checkInfo: checkInfo{Run: token(), Status: "running", Started: started, Full: full, Note: "正在读取归档和备份索引"}}
	}
	if j.originalOnly {
		j.state.Note = "只核对归档原件，保留副本检查结果"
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
		held := j.blocked()
		if held {
			note = "磁盘保护，已保留进度。保护解除后自动续查"
			if j.originalOnly {
				note = "原件所在磁盘健康状态未通过。已保存进度，恢复后请手动继续"
			}
		}
		j.mu.Lock()
		defer j.mu.Unlock()
		if j.state.Status == "running" {
			j.state.Protected = held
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
	if j.blocked() {
		fail("磁盘保护，已保留进度")
		return
	}
	// In originals mode there is deliberately no storage manager, backup
	// directory, snapshot or repair hook passed into Review.Check.
	scope := ""
	if !j.originalOnly {
		scope = j.owner.ReviewScope(j.member)
	}
	unchanged := func() bool { return j.originalOnly || scope == j.owner.ReviewScope(j.member) }
	src := &storage.Review{Note: "只核对归档原件，不读取或修复备份，不能据此清理手机"}
	if !j.originalOnly {
		src = j.owner.Review(j.member)
		src.Repairing = func(id string) { j.mu.Lock(); j.state.Repairing = id; j.mu.Unlock() }
	}
	rebuilt := checkFile{Scope: scope, History: j.historyForRestart(prior, resume, ids), checkInfo: checkInfo{Run: info.Run, Status: "running", Started: info.Started, Full: info.Full, Total: len(ids), Note: src.Note}}
	if resume {
		rebuilt.Run = token()
		// Validate metadata before publishing a new cursor. A pause or power
		// loss while walking these entries leaves the previous rows intact.
		pending := make([]string, 0, len(ids))
		for _, id := range ids {
			if !j.proceed() {
				return
			}
			if j.blocked() {
				fail("磁盘保护，已保留进度")
				return
			}
			if !unchanged() {
				fail("备份位置或版本发生变化，请重新核对")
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
		if !unchanged() {
			fail("备份位置或版本发生变化，请重新核对")
			return false
		}
		if !j.proceed() {
			return false
		}
		if j.blocked() {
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
		if !unchanged() {
			<-reviewSlots
			fail("备份位置或版本发生变化，请重新核对")
			return
		}
		if j.blocked() {
			<-reviewSlots
			fail("硬盘告警，任务已停止")
			return
		}
		j.mu.Lock()
		j.state.Current = id
		j.mu.Unlock()
		row, reused := src.Check(j.dir, id, previous[id], buf, permit)
		<-reviewSlots
		if !unchanged() {
			fail("备份位置或版本发生变化，请重新核对")
			return
		}
		if j.blocked() {
			fail("磁盘保护，已保留进度")
			return
		}
		if j.originalOnly && row.State != "single" && row.State != "absent" && row.State != "original_error" {
			fail("原件检查返回异常，未更新副本结论")
			return
		}
		j.mu.Lock()
		if j.state.Status != "running" || j.stopping || closing.Load() {
			j.mu.Unlock()
			return
		}
		j.state.Current = ""
		j.state.appendRow(row, reused)
		j.mu.Unlock()
		if j.blocked() {
			fail("检测到硬盘故障，检查已停止")
			return
		}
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
	past := 0
	timeline := q.Get("view") == "timeline"
	if timeline {
		past = len(s.History)
	}
	count := s.Done + past
	if q.Get("run") != s.Run || offset < 0 || offset > count || timeline && q.Get("epoch") != j.epoch {
		offset = 0
	}
	end := min(count, offset+384)
	// Never hold the job lock while sending a page over the network.
	j.mu.Unlock()
	type visible struct {
		ID, State string
		At        int64
	}
	rows := make([]visible, 0, end-offset)
	for i := offset; i < end; i++ {
		if i < past {
			x := s.History[i]
			rows = append(rows, visible{x.ID, "past_" + x.State, x.At})
			continue
		}
		x := s.Rows[i-past]
		rows = append(rows, visible{x.ID, x.State, x.At})
	}
	health := j.owner.Health()
	changed := !j.originalOnly && s.Done > 0 && (s.Scope == "" || s.Scope != j.owner.ReviewScope(j.member))
	if !j.originalOnly && j.member == "" && s.Safe > 0 && j.owner != nil {
		available, mismatch := j.owner.IndexStatus()
		health.Allowed = health.Allowed && available
		changed = changed || mismatch
	}
	if changed {
		health.Allowed = false
	}
	if j.member != "" {
		health.Main = ""
		health.Target = ""
		health.Allowed = false
		health.OriginalAllowed = false
	}
	send(w, struct {
		OriginalCheck bool
		OriginalOnly  bool
		ScopeChanged  bool
		DiskHealth    storage.DiskReport
		checkInfo
		Rows                         []visible
		Offset, Next, Count, History int
		Epoch                        string
		Now                          int64
	}{j.member == "", j.originalOnly, changed, health, s.checkInfo, rows, offset, end, count, past, j.epoch, time.Now().UnixMilli()})
}

func (a *accounts) checkpointJobs() {
	closing.Store(true)
	a.RLock()
	defer a.RUnlock()
	for _, u := range a.entries {
		for _, j := range []*replicaJob{&u.drive.check, &u.drive.originals} {
			if j.dir == "" {
				continue
			}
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
		if h.At == 0 || h.Hold || d.storage.Active() || d.stats.busy.Load() {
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
			if s.Protected && s.Status == "failed" {
				_ = j.command("resume", s.Run)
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
