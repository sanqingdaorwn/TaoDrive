package main

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

func runAdmin(t *testing.T, a *accounts, c action, ok bool) string {
	t.Helper()
	c.Request = token()
	data, _ := json.Marshal(c)
	a.command(base64.StdEncoding.EncodeToString(data))
	v := a.snapshot()
	if v.Result.Request != c.Request || v.Result.OK != ok {
		t.Fatalf("%s: %+v", c.Op, v.Result)
	}
	return v.Result.ID
}
func testLibrary(t *testing.T) *Drive {
	dir := filepath.Join(t.TempDir(), "TaoVault")
	for _, n := range []string{"Archive", "Trash"} {
		if err := os.MkdirAll(filepath.Join(dir, n), 0700); err != nil {
			t.Fatal(err)
		}
	}
	return &Drive{root: dir, port: "24483", encode: make(chan struct{}, 1)}
}
func TestOneServiceIndependentUsers(t *testing.T) {
	d := testLibrary(t)
	a := newAccounts(d, token(), true)
	srv := httptest.NewTLSServer(a)
	defer srv.Close()
	call := func(key, method, path, data, scope string, status int) string {
		t.Helper()
		r, _ := http.NewRequest(method, srv.URL+path, strings.NewReader(data))
		r.Header.Set("Authorization", "Bearer "+key)
		if scope != "" {
			r.Header.Set("X-Tao-Account", scope)
		}
		resp, e := srv.Client().Do(r)
		if e != nil {
			t.Fatal(e)
		}
		defer resp.Body.Close()
		b, _ := io.ReadAll(resp.Body)
		if resp.StatusCode != status {
			t.Fatalf("%s %s: %d, want %d: %s", method, path, resp.StatusCode, status, b)
		}
		return string(b)
	}
	adm := func(op, id, name string, ok bool) string {
		return runAdmin(t, a, action{Op: op, ID: id, Name: name}, ok)
	}
	alice := adm("create", "", "小桃", true)
	bob := adm("create", "", "Amy", true)
	adm("create", "", "amy", false)
	adm("create", "", "../other", false)
	adm("disable", "owner", "", false)
	keys := map[string]string{}
	for _, uid := range []string{"owner", alice, bob} {
		adm("pair", uid, "", true)
		code := a.entries[uid].drive.code
		if uid != "owner" {
			call(code, "POST", "/pair", "", "", 426)
		}
		var resp map[string]string
		if json.Unmarshal([]byte(call(code, "POST", "/pair?name=pc", "", uid, 200)), &resp) != nil || resp["key"] == "" {
			t.Fatal("missing key")
		}
		keys[uid] = resp["key"]
		call(code, "POST", "/pair", "", uid, 403)
	}
	x, y, owner := keys[alice], keys[bob], keys["owner"]
	call(strings.Replace(x, alice, bob, 1), "GET", "/list", "", "", 401)
	call(x, "GET", "/storage", "", "", 403)
	call(y, "POST", "/storage", "{}", "", 403)
	call(y, "POST", "/user", "{}", "", 400)
	data := "same-body"
	id := hash([]byte(data))
	upload := "/upload?id=" + id + "&size=9&offset=0&name="
	call(x, "PUT", upload+"alice.jpg", data, "", 200)
	call(owner, "GET", "/file?id="+id, "", "", 404)
	call(y, "GET", "/file?id="+id+"&user="+alice, "", alice, 404)
	call(y, "GET", "/thumb?id="+id, "", "", 404)
	call(y, "GET", "/verify?id="+id, "", "", 409)
	call(y, "POST", "/organize", fmt.Sprintf("{\"Action\":\"rename\",\"IDs\":[\"%s\"],\"Name\":\"x\"}", id), "", 404)
	var m struct{ Pages []string }
	json.Unmarshal([]byte(call(x, "GET", "/manifest", "", "", 200)), &m)
	if len(m.Pages) != 1 {
		t.Fatal(m)
	}
	call(y, "GET", "/manifest?part="+m.Pages[0], "", "", 409)
	body := "[\"" + id + "\"]"
	if !strings.Contains(call(x, "POST", "/safety?fresh=1", body, "", 200), "single") || !strings.Contains(call(y, "POST", "/safety", body, "", 200), "absent") {
		t.Fatal("wrong safety status")
	}
	call(y, "PUT", upload+"bob.jpg", data, "", 200)
	var item []Item
	json.Unmarshal([]byte(call(x, "GET", "/list", "", "", 200)), &item)
	if len(item) != 1 || item[0].Name != "alice.jpg" {
		t.Fatal(item)
	}
	b, _ := json.Marshal([]change{{ID: id, When: item[0].When}})
	if !strings.Contains(call(x, "POST", "/trash", string(b), "", 200), "\"Changed\":1") {
		t.Fatal("trash")
	}
	call(x, "GET", "/file?id="+id, "", "", 404)
	if call(y, "GET", "/file?id="+id, "", "", 200) != data {
		t.Fatal("independent copy lost")
	}
	if !strings.Contains(call(y, "GET", "/list", "", "", 200), "bob.jpg") {
		t.Fatal("wrong list")
	}
	call(x, "GET", "/list", "", "", 200)
	call(owner, "GET", "/list", "", "", 200)
	for _, uid := range []string{alice, bob, "owner"} {
		lib := a.entries[uid].drive
		ix := initializeIndex(filepath.Join(lib.root, "Catalog"), false)
		count := len(ix.rows)
		ix.close()
		if count != map[bool]int{true: 1}[uid == bob] {
			t.Fatalf("unexpected SQLite rows for %s: %d", uid, count)
		}
		for {
			lib.catalog.Lock()
			active := lib.catalog.active
			lib.catalog.Unlock()
			if !active {
				break
			}
			time.Sleep(time.Millisecond)
		}
	}
	adm("rename", alice, "新名称", true)
	adm("pair", alice, "", true)
	pending := a.entries[alice].drive.code
	adm("disable", alice, "", true)
	call(x, "GET", "/list", "", "", 403)
	srv.Close()
	a = newAccounts(d, token(), true)
	srv = httptest.NewTLSServer(a)
	defer srv.Close()
	if a.entries[alice].Name != "新名称" {
		t.Fatal("rename not durable")
	}
	call(x, "GET", "/list", "", "", 403)
	adm("enable", alice, "", true)
	call(pending, "POST", "/pair", "", alice, 403)
	call(x, "GET", "/list", "", "", 200)
	runAdmin(t, a, action{Op: "revoke", ID: alice, Device: hash([]byte(x))[:12]}, true)
	call(x, "GET", "/list", "", "", 401)
	call(owner, "GET", "/list", "", "", 200)
	call(y, "GET", "/file?id="+id, "", "", 200)
	file := filepath.Join(a.entries[alice].drive.root, "Catalog", "Library.sqlite")
	if err := os.Rename(file, file+".unavailable"); err != nil {
		t.Fatal(err)
	}
	next := newAccounts(d, token(), true)
	if next.entries[alice] != nil || next.entries[bob] == nil || next.warning == "" || !missing(file) {
		t.Fatal("missing database not isolated")
	}
}

func TestParallelLibraries(t *testing.T) {
	a := newAccounts(testLibrary(t), token(), true)
	var group sync.WaitGroup
	for i := 0; i < 5; i++ {
		uid := runAdmin(t, a, action{Op: "create", Name: fmt.Sprintf("用户%d", i)}, true)
		key := a.entries[uid].drive.credential()
		if err := a.entries[uid].drive.addDevice(key, "client"); err != nil {
			t.Fatal(err)
		}
		group.Add(1)
		go func() {
			defer group.Done()
			data := "parallel"
			id := hash([]byte(data))
			for n := 0; n < 4; n++ {
				path, method := "/list", "GET"
				if n == 0 {
					method = "PUT"
					path = "/upload?id=" + id + "&size=8&offset=0&name=" + uid
				}
				r := httptest.NewRequest(method, path, strings.NewReader(data))
				r.Header.Set("Authorization", "Bearer "+key)
				w := httptest.NewRecorder()
				a.ServeHTTP(w, r)
				if w.Code != 200 || (n > 0 && !strings.Contains(w.Body.String(), uid)) {
					t.Errorf("%d %s", w.Code, w.Body.String())
				}
			}
		}()
	}
	group.Wait()
}
