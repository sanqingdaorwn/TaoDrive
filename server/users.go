package main

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"html"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode"
	"unicode/utf8"
	"unsafe"

	qr "github.com/skip2/go-qrcode"
)

// One HTTPS listener. Only a fixed, server-generated identifier selects a
// library. Every Drive still authenticates the ENTIRE credential on disk.
type profile struct {
	ID, Name string
	Disabled bool
}
type account struct {
	profile
	drive *Drive
}
type action struct{ Request, Op, ID, Name, Device string }
type outcome struct {
	Request, ID, Message string
	OK                   bool
}
type userView struct {
	profile
	Check   checkInfo
	Devices []device
}
type directoryView struct {
	Users   []userView
	Busy    bool
	Result  outcome
	Warning string
}
type accounts struct {
	sync.RWMutex
	admission sync.RWMutex
	root, pin string
	local     bool
	entries   map[string]*account
	busy      bool
	result    outcome
	warning   string
}

var accountID = regexp.MustCompile("^[a-f0-9]{32}$")

func (d *Drive) programDir() string {
	if d.memberID != "" {
		return filepath.Dir(filepath.Dir(d.root))
	}
	return filepath.Dir(d.root)
}
func (d *Drive) credential() string {
	if d.memberID != "" {
		return d.memberID + "." + token()
	}
	return token()
}
func (a *accounts) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	if !a.admission.TryRLock() {
		w.Header().Set("Retry-After", "5")
		bad(w, 503)
		return
	}
	defer a.admission.RUnlock()
	bearer := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	uid := "owner"
	if left, right, found := strings.Cut(bearer, "."); found {
		if !accountID.MatchString(left) || !valid.MatchString(right) {
			bad(w, 401)
			return
		}
		uid = left
	}
	a.RLock()
	u := a.entries[uid]
	a.RUnlock()
	if u == nil {
		bad(w, 401)
		return
	}
	u.drive.ServeHTTP(w, r)
}

func validName(s string) bool {
	if s == "" || utf8.RuneCountInString(s) > 26 || !utf8.ValidString(s) || strings.TrimSpace(s) != s {
		return false
	}
	for _, ch := range s {
		if !unicode.IsLetter(ch) && !unicode.IsDigit(ch) && !strings.ContainsRune(" _-·", ch) {
			return false
		}
	}
	return true
}

// In member libraries the profile table is durable. Only the files table
// can be rebuilt. An absent or unreadable database must not create a user.
func (d *Drive) saveProfile(p profile, create bool) error {
	d.indexMu.Lock()
	defer d.indexMu.Unlock()
	db := openLibrary(filepath.Join(d.root, "Catalog"), create)
	defer db.close()
	data, _ := json.Marshal(p)
	if db.db == 0 || !db.exec("BEGIN IMMEDIATE") {
		return errors.New("无法打开用户数据库，请检查权限或稍后再试")
	}
	if create && !db.exec("CREATE TABLE account(singleton INTEGER PRIMARY KEY CHECK(singleton=1), profile BLOB NOT NULL); CREATE TABLE files(id TEXT PRIMARY KEY,meta BLOB NOT NULL)") {
		return errors.New("用户库初始化失败")
	}
	if !db.exec(fmt.Sprintf("INSERT OR REPLACE INTO account VALUES(1,X'%x')", data)) || !db.exec("COMMIT") {
		return errors.New("用户信息未保存，请检查磁盘")
	}
	return nil
}
func (d *Drive) loadProfile() (p profile, ok bool) {
	db := openLibrary(filepath.Join(d.root, "Catalog"), false)
	defer db.close()
	if db.db == 0 {
		return
	}
	sql, _ := syscall.BytePtrFromString("SELECT profile FROM account WHERE singleton=1")
	var stmt uintptr
	rc, _, _ := sqlite.NewProc("sqlite3_prepare_v2").Call(db.db, uintptr(unsafe.Pointer(sql)), 0xffffffff, uintptr(unsafe.Pointer(&stmt)), 0)
	if rc != 0 {
		return
	}
	defer sqlite.NewProc("sqlite3_finalize").Call(stmt)
	if rc, _, _ = sqlite.NewProc("sqlite3_step").Call(stmt); rc != 100 {
		return
	}
	data, _, _ := sqlite.NewProc("sqlite3_column_blob").Call(stmt, 0)
	n, _, _ := sqlite.NewProc("sqlite3_column_bytes").Call(stmt, 0)
	if data == 0 || n > 4096 {
		return
	}
	ok = json.Unmarshal(columnCopy(data, n), &p) == nil && p.ID == d.memberID && validName(p.Name)
	return
}
func newAccounts(owner *Drive, pin string, local bool) *accounts {
	a := &accounts{root: filepath.Join(owner.programDir(), "TaoUsers"), pin: pin, local: local, entries: map[string]*account{
		"owner": {profile{"owner", "主用户", false}, owner},
	}}
	rows, err := os.ReadDir(a.root)
	if err != nil && !os.IsNotExist(err) {
		a.warning = "用户目录无法读取，请检查权限"
		log.Print(err)
	}
	for _, row := range rows {
		if !accountID.MatchString(row.Name()) {
			continue
		}
		if err := a.attach(profile{ID: row.Name()}, false); err != nil {
			a.warning = "部分用户库无法加载，请查看运行记录"
			log.Printf("已隔离无法载入的用户 %s: %v", row.Name(), err)
		}
	}
	return a
}
func (a *accounts) attach(p profile, create bool) error {
	root := filepath.Join(a.root, p.ID)
	owner := a.entries["owner"].drive
	d := &Drive{root: root, memberID: p.ID, port: owner.port, encode: owner.encode}
	if create {
		if err := os.MkdirAll(a.root, 0700); err != nil {
			return err
		}
		if err := os.Mkdir(root, 0700); err != nil {
			return err
		}
		for _, part := range []string{"Archive", "Trash", "Catalog", "Devices"} {
			if err := os.Mkdir(filepath.Join(root, part), 0700); err != nil {
				return err
			}
		}
		if err := d.saveProfile(p, true); err != nil {
			return err
		}
	} else {
		for _, name := range []string{root, filepath.Join(root, "Archive"), filepath.Join(root, "Trash"), filepath.Join(root, "Catalog"), filepath.Join(root, "Devices")} {
			if s, err := os.Lstat(name); err != nil || !s.IsDir() || s.Mode()&os.ModeSymlink != 0 {
				return errors.New("用户目录不完整")
			}
		}
		var ok bool
		if p, ok = d.loadProfile(); !ok {
			return errors.New("数据库缺失或用户标识不匹配")
		}
		os.Remove(filepath.Join(root, "Pair.html"))
	}
	d.disabled = p.Disabled
	a.entries[p.ID] = &account{p, d}
	// Keep the same expiration rules. Member previews are generated on demand.
	if !a.local {
		d.sweepTrash(true)
		go d.maintainTrash()
		go d.cleanStreams()
	}
	d.initCheck(owner.storage)
	return nil
}
func (a *accounts) snapshot() directoryView {
	a.RLock()
	defer a.RUnlock()
	view := directoryView{Busy: a.busy, Result: a.result, Warning: a.warning}
	for _, u := range a.entries {
		view.Users = append(view.Users, userView{u.profile, u.drive.check.info(), u.drive.members()})
	}
	sort.Slice(view.Users, func(i, j int) bool {
		x, y := view.Users[i], view.Users[j]
		if x.ID == "owner" || y.ID == "owner" {
			return y.ID != "owner"
		}
		return x.Name < y.Name
	})
	return view
}
func (a *accounts) command(encoded string) {
	data, err := base64.StdEncoding.DecodeString(encoded)
	var c action
	if err != nil || json.Unmarshal(data, &c) != nil || c.Request == "" {
		return
	}
	a.Lock()
	defer a.Unlock()
	if a.busy {
		return
	}
	if c.Op == "backup" || c.Op == "restore" {
		u := a.entries[c.ID]
		if u == nil || !accountID.MatchString(c.ID) {
			a.result = outcome{c.Request, c.ID, "请选择独立用户", false}
			return
		}
		d := u.drive
		manager := a.entries["owner"].drive.storage
		a.busy = true
		a.result = outcome{c.Request, c.ID, "硬盘任务进行中，请等待完成", false}
		go func() {
			msg, err := manager.Member(c.ID, c.Op == "restore", func(lock bool) {
				if lock {
					d.upload.Lock()
					d.bins.Lock()
				} else {
					d.bins.Unlock()
					d.upload.Unlock()
				}
			})
			if err != nil {
				msg = "操作失败，请勿使用未完成副本。" + err.Error()
			}
			log.Printf("用户 %s %s %s", c.ID, c.Op, msg)
			a.Lock()
			a.busy = false
			a.result = outcome{c.Request, c.ID, msg, err == nil}
			a.Unlock()
		}()
		return
	}
	id, err := a.execute(c)
	a.result = outcome{c.Request, id, "操作完成", err == nil}
	if err != nil {
		a.result.Message = err.Error()
	}
}

// Called with the directory locked. No management endpoint is exposed over HTTP.
func (a *accounts) execute(c action) (string, error) {
	name := strings.TrimSpace(c.Name)
	if c.Op == "create" || c.Op == "rename" {
		if !validName(name) {
			return "", errors.New("名称限 1 至 26 个字，可用文字、数字、空格及 _ - ·")
		}
		for _, u := range a.entries {
			if strings.EqualFold(name, u.Name) {
				return "", errors.New("已有同名用户")
			}
		}
	}
	if c.Op == "create" {
		p := profile{ID: token()[:32], Name: name}
		return p.ID, a.attach(p, true)
	}
	u := a.entries[c.ID]
	if u == nil {
		return "", errors.New("用户不存在")
	}
	switch c.Op {
	case "pair":
		return c.ID, a.issue(u)
	case "revoke":
		return c.ID, u.drive.revoke(c.Device)
	case "enable", "disable", "rename":
		if c.ID == "owner" {
			return "", errors.New("不能修改主用户")
		}
		p := u.profile
		if c.Op == "rename" {
			p.Name = name
		} else {
			p.Disabled = c.Op == "disable"
		}
		d := u.drive
		d.mu.Lock()
		defer d.mu.Unlock()
		if err := d.saveProfile(p, false); err != nil {
			return c.ID, err
		}
		u.profile = p
		d.disabled = p.Disabled
		if p.Disabled {
			if v := d.check.info(); v.Status == "running" {
				_ = d.check.command("pause", v.Run)
			}
		}
		d.code = ""
		os.Remove(filepath.Join(d.root, "Pair.html"))
		return c.ID, nil
	}
	return "", errors.New("不支持的操作")
}
func (a *accounts) invite(id string) error {
	a.RLock()
	defer a.RUnlock()
	return a.issue(a.entries[id])
}
func (a *accounts) issue(u *account) error {
	if u == nil || u.Disabled {
		return errors.New("用户不可用")
	}
	d := u.drive
	d.mu.Lock()
	defer d.mu.Unlock()
	hosts := addresses(d.port)
	if a.local || len(hosts) == 0 {
		hosts = []string{"127.0.0.1:" + d.port}
	}
	code := d.credential()
	b, _ := json.Marshal(map[string]any{"pin": a.pin, "hosts": hosts, "pair": code, "user": u.ID, "name": u.Name})
	img, err := qr.Encode(string(b), qr.Medium, 540)
	if err != nil {
		return err
	}
	warn := "该设备可读写此用户的所有文件。独立用户需在本机管理端手动备份。手机请用支持多用户的新版。"
	if u.ID == "owner" {
		warn = "主用户可以访问原有归档及存储管理。请勿把该码发给其他用户。"
	}
	page := "<!doctype html><meta charset=utf-8><title>桃夭云盘 · 配对</title><style>body{margin:4vh auto;padding:0 20px;max-width:700px;text-align:center;background:#f0f6f4;color:#154638;font:16px Microsoft YaHei}img{width:min(44vh,88vw);border-radius:16px}textarea{font:14px Consolas;padding:12px;border:1px solid #a7c8be;border-radius:10px;width:94%;height:92px;color:#154638;word-break:break-all}</style><h1>连接到 " + html.EscapeString(u.Name) + "</h1><p>仅限本人使用 · 10 分钟内有效 · 限一台设备</p><p>" + warn + "</p><h3>电脑端 · 点击下方配对串，按 Ctrl+C 复制到 TaoClient</h3><textarea readonly onclick='this.select()'>" + html.EscapeString(string(b)) + "</textarea><h3>手机端 · 扫描二维码</h3><img alt='配对码' src='data:image/png;base64," + base64.StdEncoding.EncodeToString(img) + "'>"
	file := filepath.Join(d.root, "Pair.html")
	if err := durable(file, []byte(page)); err != nil {
		return err
	}
	d.code = code
	d.until = time.Now().Add(10 * time.Minute)
	time.AfterFunc(10*time.Minute, func() {
		d.mu.Lock()
		defer d.mu.Unlock()
		if d.code == code {
			d.code = ""
			os.Remove(file)
		}
	})
	return nil
}
