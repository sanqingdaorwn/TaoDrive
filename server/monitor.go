package main

import (
	"bufio"
	"context"
	"encoding/json"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"time"
)

type monitor struct {
	inbound, outbound            limiter
	rx, tx, count, size, created atomic.Int64
	busy, weekly                 atomic.Bool
	audit, alert                 atomic.Value
	stopped                      chan struct{}
}
type measuredListener struct {
	net.Listener
	m *monitor
}
type measuredConn struct {
	net.Conn
	m *monitor
}

func (l measuredListener) Accept() (net.Conn, error) {
	c, e := l.Listener.Accept()
	if e != nil {
		return nil, e
	}
	return measuredConn{c, l.m}, nil
}
func (c measuredConn) Read(b []byte) (int, error) {
	n, e := c.Conn.Read(b)
	c.m.inbound.wait(n)
	c.m.rx.Add(int64(n))
	return n, e
}
func (c measuredConn) Write(b []byte) (int, error) {
	c.m.outbound.wait(len(b))
	n, e := c.Conn.Write(b)
	c.m.tx.Add(int64(n))
	return n, e
}
func (d *Drive) begin(server *http.Server) {
	m := &d.stats
	m.stopped = make(chan struct{})
	d.warm = make(chan Item, 512)
	weekly := filepath.Join(d.root, "Weekly.enabled")
	report := filepath.Join(d.root, "Integrity.txt")
	if b, e := os.ReadFile(report); e == nil {
		m.audit.Store(strings.TrimSpace(strings.SplitN(string(b), "\n", 2)[0]))
	}
	m.weekly.Store(!missing(weekly))
	d.applyPolicy()
	go d.autoReview()
	go d.warmup()
	go d.cleanStreams()
	go func() {
		for {
			time.Sleep(time.Hour)
			if d.due("auditHour") {
				d.rotate()
			}
		}
	}()
	go func() {
		for {
			if h := d.storage.Health(); m.weekly.Load() && h.At != 0 && !h.Hold && d.due("auditHour") {
				st, e := os.Stat(report)
				if e != nil || time.Since(st.ModTime()) >= 168*time.Hour {
					d.inspectFiles()
				}
			}
			time.Sleep(15 * time.Minute)
		}
	}()
	if len(os.Args) < 2 || os.Args[1] != "--desktop" {
		return
	}
	go func() {
		enc := json.NewEncoder(os.Stdout)
		// A separate worker owns disk enumeration. Keep reporting transfer
		// speed and live progress even if a backup volume is slow to respond.
		request := make(chan struct{}, 1)
		updates := make(chan map[string]any, 1)
		stop := make(chan struct{})
		defer close(stop)
		go func() {
			for {
				select {
				case <-stop:
					return
				case <-request:
					view := d.storage.Dashboard()
					select {
					case updates <- view:
					case <-stop:
						return
					}
				}
			}
		}()
		disks := make(map[string]any)
		wasBusy := false
		for i := 0; ; i++ {
			live := d.storage.LiveTask()
			if i%12 == 0 || wasBusy && !live.Running {
				select {
				case request <- struct{}{}:
				default:
				}
			}
			wasBusy = live.Running
			select {
			case disks = <-updates:
			default:
			}
			disks["Task"] = live
			if e := enc.Encode(map[string]any{"OriginalCheck": d.originals.info(), "PatchReady": true, "Build": serviceBuild, "Transfers": heavyRequests.Load(), "DiskHealth": d.storage.Health(), "Accounts": d.users.snapshot(), "Port": d.port, "Devices": d.members(), "Rx": m.rx.Load(), "Tx": m.tx.Load(), "Files": m.count.Load(), "Bytes": m.size.Load(), "Covers": m.created.Load(), "Weekly": m.weekly.Load(), "Checking": m.busy.Load(), "Audit": m.audit.Load(), "Alert": m.alert.Load(), "Storage": disks, "Busy": d.storage.Active(), "Encoder": d.encoder() != ""}); e != nil {
				return
			}
			time.Sleep(time.Second)
		}
	}()
	go func() {
		scanner := bufio.NewScanner(os.Stdin)
		for scanner.Scan() {
			cmd := scanner.Text()
			if strings.HasPrefix(cmd, "user ") {
				d.users.command(strings.TrimPrefix(cmd, "user "))
				continue
			}
			if strings.HasPrefix(cmd, "drop ") {
				log.Print("撤销设备结果 ", d.revoke(strings.TrimSpace(cmd[5:])))
				continue
			}
			if strings.HasPrefix(cmd, "backup-risk ") {
				args := strings.Fields(cmd)
				if len(args) == 4 && (args[3] == "on" || args[3] == "off") {
					if err := d.storage.BackupRisk(args[1], args[2], args[3] == "on"); err != nil {
						log.Print("备份盘设置未保存 ", err)
					} else {
						log.Print("备份盘风险设置已保存")
					}
				}
				continue
			}
			if strings.HasPrefix(cmd, "backup-once ") {
				args := strings.Fields(cmd)
				if len(args) == 3 && !m.busy.Load() {
					if err := d.storage.ManualRisk(args[1], args[2]); err != nil {
						log.Print(err)
					}
				}
				continue
			}
			if strings.HasPrefix(cmd, "expand ") {
				log.Print("扩展盘结果 ", d.storage.Expand(strings.TrimSpace(cmd[7:])))
				continue
			}
			switch cmd {
			case "pair":
				if err := d.users.invite("owner"); err != nil {
					log.Print(err)
				} else {
					log.Print("配对码已刷新")
				}
			case "policy":
				d.applyPolicy()
			case "undo":
				if option("keep") != 0 {
					log.Print("请先把保留数设为 0")
				} else {
					go func() { log.Print("恢复版本结果 ", d.storage.UndoRotate()) }()
				}
			case "protect":
				go func() { log.Print("备份只读保护结果 ", d.storage.Protect()) }()
			case "rotate":
				go d.rotate()

			case "backup":
				if e := d.storage.Manual(); e != nil {
					log.Print(e)
				}
			case "audit":
				go d.inspectFiles()
			case "weekly-on":
				if e := durable(weekly, []byte("7")); e == nil {
					m.weekly.Store(true)
				} else {
					log.Print(e)
				}
			case "weekly-off":
				if e := os.Remove(weekly); e == nil || os.IsNotExist(e) {
					m.weekly.Store(false)
				} else {
					log.Print(e)
				}
			case "update-stop":
				if !d.beginUpdate() {
					log.Print("TAO_PATCH_BUSY 传输、核验或维护尚未结束，更新已取消")
					continue
				}
				server.Shutdown(context.Background())
				close(m.stopped)
				return
			case "stop":
				if d.storage.Active() || m.busy.Load() {
					log.Print("备份或核验尚未结束，请完成后退出")
					continue
				}
				d.users.checkpointJobs()
				server.Shutdown(context.Background())
				close(m.stopped)
				return
			}
		}
	}()
}

// Local console only. No running upload, restore or replica check may be
// stopped by a patch. A failed reservation leaves the old service usable.
func (d *Drive) beginUpdate() bool {
	a := d.users
	if a == nil || closing.Load() || heavyRequests.Load() > 0 ||
		time.Now().UnixMilli()-lastDemand.Load() < 2500 || !a.admission.TryLock() {
		return false
	}
	accepted := false
	defer func() {
		if !accepted {
			a.admission.Unlock()
		}
	}()
	if !a.TryRLock() {
		return false
	}
	defer a.RUnlock()
	if a.busy || d.stats.busy.Load() || heavyRequests.Load() > 0 || time.Now().UnixMilli()-lastDemand.Load() < 2500 {
		return false
	}
	for _, u := range a.entries {
		for _, j := range []*replicaJob{&u.drive.check, &u.drive.originals} {
			if !j.mu.TryLock() {
				return false
			}
			defer j.mu.Unlock()
			if j.active || j.auditing || j.state.Status == "running" {
				return false
			}
		}
	}
	if !d.storage.ReserveUpdate() {
		return false
	}
	closing.Store(true)
	accepted = true
	return true
}
