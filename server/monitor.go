package main

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"taodrive/internal/pool"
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
func (d *Drive) inspectFiles() {
	m := &d.stats
	if !m.busy.CompareAndSwap(false, true) {
		return
	}
	defer m.busy.Store(false)
	m.audit.Store("正在读取归档目录")
	bad, n := 0, 0
	var lines strings.Builder
	fail := func(msg string) { bad++; fmt.Fprintln(&lines, msg) }
	for _, dir := range []string{"Archive", "Trash"} {
		root := filepath.Join(d.root, dir)
		list, e := pool.Entries(root)
		if e != nil {
			fail(e.Error())
			continue
		}
		for _, f := range list {
			id, ok := strings.CutSuffix(f.Name(), ".data")
			if !ok {
				if key, yes := strings.CutSuffix(f.Name(), ".json"); yes && valid.MatchString(key) && missing(filepath.Join(root, key+".data")) && !missing(filepath.Join(root, f.Name())) {
					fail(dir + " 索引缺少原件 " + key)
				}
				continue
			}
			if !valid.MatchString(id) {
				fail(dir + " 非标准原件 " + f.Name())
				continue
			}
			n++
			m.audit.Store(fmt.Sprintf("校验 %s · 已读取 %d 个 · 异常 %d", dir, n, bad))
			path := filepath.Join(root, id)
			_, ok = pairItem(path, id)
			if dir == "Trash" && ok {
				_, ok = readDeletion(path, id)
			}
			if !ok || digest(pool.Path(path+".data")) != id {
				// An item may move while the scan is running. Only flag a still-present mismatch.
				if !missing(path + ".data") {
					fail(dir + " 校验异常 " + id)
				}
			}
		}
	}
	if n == 0 {
		fail("未发现原件，请检查服务目录")
	}
	if e := d.storage.CheckObjects(func(i int) { m.audit.Store(fmt.Sprintf("备份盘校验 · 已读取 %d 个", i)) }, fail); e != nil {
		fail(e.Error())
	}
	msg := fmt.Sprintf("%s · 主库 %d 个 · 异常 %d 项", time.Now().Format("01-02 15:04"), n, bad)
	if e := durable(filepath.Join(d.root, "Integrity.txt"), []byte(msg+"\r\n"+lines.String())); e != nil {
		msg += " · 报告保存失败"
	}
	m.audit.Store(msg)
	log.Print(msg)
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
			if m.weekly.Load() && d.due("auditHour") {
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
		var disks map[string]any
		for i := 0; ; i++ {
			if i%12 == 0 {
				disks = d.storage.Dashboard()
			}
			if e := enc.Encode(map[string]any{"Accounts": d.users.snapshot(), "Port": d.port, "Devices": d.members(), "Rx": m.rx.Load(), "Tx": m.tx.Load(), "Files": m.count.Load(), "Bytes": m.size.Load(), "Covers": m.created.Load(), "Weekly": m.weekly.Load(), "Checking": m.busy.Load(), "Audit": m.audit.Load(), "Alert": m.alert.Load(), "Storage": disks, "Busy": d.storage.Active(), "Encoder": d.encoder() != ""}); e != nil {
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
			case "stop":
				if d.storage.Active() || m.busy.Load() {
					log.Print("备份或核验尚未结束，请完成后退出")
					continue
				}
				server.Shutdown(context.Background())
				close(m.stopped)
				return
			}
		}
	}()
}
