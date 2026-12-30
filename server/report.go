package main

import (
	"fmt"
	"log"
	"os"
	"path/filepath"
	"strings"
	"taodrive/internal/pool"
	"taodrive/internal/storage"
	"time"
)

type auditSection struct {
	count int
	lines strings.Builder
}

func (s *auditSection) add(msg string) {
	s.count++
	fmt.Fprintf(&s.lines, "%d. %s\r\n", s.count, msg)
}
func (s *auditSection) appendTo(out *strings.Builder, title string) {
	fmt.Fprintf(out, "\r\n【%s · %d 项】\r\n", title, s.count)
	if s.count == 0 {
		out.WriteString("无\r\n")
	} else {
		out.WriteString(s.lines.String())
	}
}

type integrityReport struct {
	faults, bin, history  auditSection
	liveCount, trashCount int
}

func describeItem(name, id string) string {
	if name == "" {
		return id
	}
	return fmt.Sprintf("%q · %s", name, id)
}

// Only a confirmed deletion or a historical-only backup can lower the alert
// class. A restored file takes precedence over a stale Trash snapshot.
func (d *Drive) backupFinding(rep *integrityReport, x storage.ObjectIssue) {
	d.bins.RLock()
	defer d.bins.RUnlock()
	active := filepath.Join(d.root, "Archive", x.ID)
	trash := filepath.Join(d.root, "Trash", x.ID)
	name := x.Name
	reason := func() string {
		return describeItem(name, x.ID) + "\r\n   " + x.Reason
	}
	if !missing(active+".data") || !missing(active+".json") {
		if obj, ok := pairItem(active, x.ID); ok {
			name = obj.Name
		}
		rep.faults.add("在库文件的备份 · " + reason())
		return
	}
	if !missing(trash+".data") || !missing(trash+".json") || !missing(trash+".stamp") {
		obj, paired := pairItem(trash, x.ID)
		del, marked := readDeletion(trash, x.ID)
		if paired && marked {
			name = obj.Name
			expiry := time.UnixMilli(del.ExpiresAt).Format("2006-01-02 15:04")
			rep.bin.add("回收站副本 · " + reason() + "\r\n   回收站到期时间 " + expiry)
		} else {
			rep.faults.add("回收站记录或原件也不完整 · " + reason())
		}
		return
	}
	if st, e := os.Lstat(trash + ".skip"); e == nil && st.Mode().IsRegular() {
		rep.history.add("已清理的回收站项目 · " + reason())
	} else if !x.InLatest {
		rep.history.add("最新快照未引用的备份 · " + reason())
	} else if x.InTrash {
		rep.faults.add("快照曾标为回收站，当前找不到原件或到期标记 · " + reason())
	} else {
		rep.faults.add("最新快照仍在使用，当前找不到原件 · " + reason())
	}
}

func (d *Drive) inspectFiles() {
	if h := d.storage.Health(); h.At == 0 || h.Hold {
		log.Print("已暂停核验 ", h.Warning)
		return
	}
	j := &d.check
	d.admissionReview.Lock()
	d.originals.mu.Lock()
	active := d.originals.active
	d.originals.mu.Unlock()
	j.mu.Lock()
	if closing.Load() || j.active || j.auditing || active {
		j.mu.Unlock()
		d.admissionReview.Unlock()
		log.Print("原件或副本检查正在运行")
		return
	}
	j.auditing = true
	j.mu.Unlock()
	d.admissionReview.Unlock()
	defer func() { j.mu.Lock(); j.auditing = false; j.mu.Unlock() }()
	started := time.Now().UnixMilli()
	live := map[string]storage.ReviewRow{}
	m := &d.stats
	if !m.busy.CompareAndSwap(false, true) {
		return
	}
	defer m.busy.Store(false)
	previous, _ := m.audit.Load().(string)
	published := false
	defer func() {
		if !published {
			m.audit.Store("已中断，保留上次报告 · " + previous)
		}
	}()
	m.audit.Store("正在读取归档目录")
	var rep integrityReport
	// Do not hold the directory lock during a full media read. Recheck
	// paths under the lock before reporting a concurrent move as damage.
	for _, dir := range []string{"Archive", "Trash"} {
		label := "归档"
		if dir == "Trash" {
			label = "回收站"
		}
		root := filepath.Join(d.root, dir)
		list, e := pool.Entries(root)
		if e != nil {
			rep.faults.add(label + "目录不可读 · " + e.Error())
			continue
		}
		for _, f := range list {
			if closing.Load() || d.storage.Health().Hold {
				return
			}
			id, ok := strings.CutSuffix(f.Name(), ".data")
			if !ok {
				if key, yes := strings.CutSuffix(f.Name(), ".json"); yes && valid.MatchString(key) {
					d.bins.RLock()
					if missing(filepath.Join(root, key+".data")) && !missing(filepath.Join(root, f.Name())) {
						rep.faults.add(label + "索引缺少原件 · " + key)
						if dir == "Archive" {
							live[key] = storage.ReviewRow{ID: key, State: "original_error", At: time.Now().UnixMilli()}
						}
					}
					d.bins.RUnlock()
				}
				continue
			}
			if !valid.MatchString(id) {
				rep.faults.add(label + "非标准原件 · " + fmt.Sprintf("%q", f.Name()))
				continue
			}
			path := filepath.Join(root, id)
			d.bins.RLock()
			item, paired := pairItem(path, id)
			marked := true
			if dir == "Trash" {
				_, marked = readDeletion(path, id)
			}
			gone := missing(path + ".data")
			d.bins.RUnlock()
			if gone {
				continue
			}
			if dir == "Trash" {
				rep.trashCount++
			} else {
				rep.liveCount++
			}
			m.audit.Store(fmt.Sprintf("核验%s · 已读 %d 个", label, rep.liveCount+rep.trashCount))
			problem := ""
			switch {
			case !paired:
				problem = "文件记录缺失、不可读或大小不一致"
			case !marked:
				problem = "回收时间记录异常"
			default:
				if d.storage.Health().Hold {
					return
				}
				sum := storage.AuditDigest(pool.Path(path + ".data"))
				if sum == "" {
					problem = "无法完整读取原件"
				} else if sum != id {
					problem = "原件 SHA-256 不一致"
				}
			}
			if dir == "Archive" {
				state := "single"
				if problem != "" {
					state = "original_error"
				}
				live[id] = storage.ReviewRow{ID: id, State: state, At: time.Now().UnixMilli()}
			}
			if problem != "" {
				d.bins.RLock()
				if !missing(path + ".data") {
					rep.faults.add(label + " · " + describeItem(item.Name, id) + " · " + problem)
				}
				d.bins.RUnlock()
			}
		}
	}
	if rep.liveCount+rep.trashCount == 0 {
		rep.faults.add("未发现原件，请检查服务目录和存储盘")
	}
	var issues []storage.ObjectIssue
	result, err := d.storage.CheckObjects(func(i int) {
		m.audit.Store(fmt.Sprintf("备份盘核验 · 已查 %d 个", i))
	}, func(x storage.ObjectIssue) { issues = append(issues, x) })
	if closing.Load() || d.storage.Health().Hold {
		return
	}
	for id, row := range live {
		if row.State == "original_error" {
			continue
		}
		if _, e := os.Stat(filepath.Join(d.root, "Archive", id+".json")); os.IsNotExist(e) {
			delete(live, id)
			continue
		}
		if err != nil {
			row.State = "unavailable"
		}
		if ok, found := result.Current[id]; found {
			if ok {
				row.State = "safe"
			} else {
				row.State = "backup_error"
			}
		}
		live[id] = row
	}
	var repaired []string
	var src *storage.Review
	for _, issue := range issues {
		if row, ok := live[issue.ID]; ok && row.State == "backup_error" && err == nil && d.storage.Health().Allowed && !strings.Contains(issue.Reason, "读取中断") {
			if src == nil {
				src = d.storage.Review("")
				src.Repairing = func(id string) { j.mu.Lock(); j.state.Repairing = id; j.mu.Unlock() }
			}
			m.audit.Store("复核异常副本并尝试修复")
			fixed, _ := src.Check(d.root, issue.ID, storage.ReviewRow{}, make([]byte, 512<<10), func() bool { yieldDisk(); return !closing.Load() && !d.storage.Health().Hold })
			live[issue.ID] = fixed
			if fixed.State == "safe" {
				if fixed.Repaired {
					repaired = append(repaired, issue.ID)
				}
				continue
			}
		}
		d.backupFinding(&rep, issue)
	}
	if err != nil {
		rep.faults.add("备份盘未完成核验 · " + err.Error())
	}
	now := time.Now()
	msg := fmt.Sprintf("%s · 在库 %d · 回收站 %d · 异常 %d · 提醒 %d", now.Format("01-02 15:04"), rep.liveCount, rep.trashCount, rep.faults.count, rep.bin.count+rep.history.count)
	var out strings.Builder
	fmt.Fprintf(&out, "%s\r\n完成时间 %s · 主用户库\r\n", msg, now.Format("2006-01-02 15:04:05"))
	if err != nil {
		out.WriteString("备份盘检查未完成。请先排查下方异常，不能据此判断备份完整。\r\n")
	} else if !result.Enabled {
		out.WriteString("尚未配置独立备份盘，本次只核验主用户原件。\r\n")
	} else {
		fmt.Fprintf(&out, "备份快照 %s · 检查 %d 个对象 · 重读成功 %d 个\r\n", result.Version, result.Checked, result.Recovered)
		out.WriteString("核对最新快照所需文件及 Objects 目录内的现存对象，不含已整理到 Retired 的资料和独立用户库。\r\n")
	}
	for _, id := range repaired {
		fmt.Fprintf(&out, "已重建并复核备份 %s\r\n", id)
	}
	j.mu.Lock()
	publish := j.state.Status != "paused" && len(live) > 0 && err == nil
	if publish {
		shared := checkFile{checkInfo: checkInfo{Run: token(), Status: "done", Started: started, Finished: now.UnixMilli(), Full: true, Total: len(live), Note: "管理中心完整性核验 · 归档明细"}}
		for _, row := range live {
			shared.appendRow(row, false)
		}
		j.state = shared
	}
	j.mu.Unlock()
	if publish {
		if e := j.save(); e != nil {
			log.Print("保存共享核验结果失败 ", e)
		}
	}
	rep.faults.appendTo(&out, "需处理的异常")
	rep.bin.appendTo(&out, "回收站备份提醒")
	rep.history.appendTo(&out, "历史备份提醒")
	if rep.faults.count+rep.bin.count+rep.history.count > 0 {
		out.WriteString("\r\n提醒也代表副本存在风险。若仍需要回收站中的文件，请在到期前保留可读原件并另存一份。\r\n")
		out.WriteString("读取中断可在硬盘稳定后重查。若长度或 SHA-256 不一致，请保留原件与备份，勿清空回收站或删除 Objects 内的文件。\r\n")
	}
	if err := durable(filepath.Join(d.root, "Integrity.txt"), []byte(out.String())); err != nil {
		msg += " · 报告保存失败"
		log.Print("核验报告写入失败 ", err)
	}
	published = true
	m.audit.Store(msg)
	log.Print(msg)
}
