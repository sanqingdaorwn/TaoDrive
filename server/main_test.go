package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestArchive(t *testing.T) {
	root := t.TempDir()
	os.MkdirAll(filepath.Join(root, "Archive"), 0700)
	d := &Drive{root: root, code: token(), until: time.Now().Add(time.Minute)}
	key := d.code
	s := httptest.NewTLSServer(d)
	defer s.Close()
	call := func(method, path, data, rng string, expect int) string {
		r, _ := http.NewRequest(method, s.URL+path, strings.NewReader(data))
		r.Header.Set("Authorization", "Bearer "+key)
		if rng != "" {
			r.Header.Set("Range", rng)
		}
		resp, e := s.Client().Do(r)
		if e != nil {
			t.Fatal(e)
		}
		defer resp.Body.Close()
		b, _ := io.ReadAll(resp.Body)
		if resp.StatusCode != expect {
			t.Fatalf("%s %d: %s", path, resp.StatusCode, b)
		}
		return string(b)
	}
	call("GET", "/list", "", "", 401)
	var answer map[string]string
	json.Unmarshal([]byte(call("POST", "/pair", "", "", 200)), &answer)
	call("POST", "/pair", "", "", 403)
	key = answer["key"]
	id := hash([]byte("abcdef"))
	path := "/upload?id=" + id + "&name=test.mp4&size=6"
	call("PUT", path+"&offset=0", "broken", "", 422)
	call("PUT", path+"&offset=0", "abc", "", 200)
	call("GET", "/file?id="+id, "", "", 404)
	call("PUT", path+"&offset=0", "xxx", "", 409)
	if !strings.Contains(call("GET", path, "", "", 200), "offset\":3") {
		t.Fatal("resume")
	}
	call("PUT", path+"&offset=3", "def", "", 200)
	if !strings.Contains(call("GET", path, "", "", 200), "true") {
		t.Fatal("dedup")
	}
	if call("GET", "/file?id="+id, "", "bytes=1-3", 206) != "bcd" {
		t.Fatal("range")
	}
	call("GET", "/verify?id="+id, "", "", 200)
	call("DELETE", "/file?id="+id, "", "", 404)
	call("GET", "/file?id=../../device", "", "", 400)
	if !strings.Contains(call("GET", "/list", "", "", 200), "test.mp4") {
		t.Fatal("list")
	}
	os.WriteFile(filepath.Join(root, "Archive", id+".data"), []byte("xxxxxx"), 0600)
	call("GET", "/verify?id="+id, "", "", 409)
}
