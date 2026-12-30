package main

import (
	"context"
	"crypto/tls"
	"encoding/base64"
	"encoding/json"
	"html"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestWindowsClientTLS(t *testing.T) {
	exe := os.Getenv("TAO_CLIENT_QA")
	if exe == "" {
		t.Skip("build qa/ClientFlow.cs and set TAO_CLIENT_QA")
	}
	d := testLibrary(t)
	k := cert(d.root)
	a := newAccounts(d, hash(k.Certificate[0]), true)
	server := httptest.NewUnstartedServer(a)
	server.TLS = &tls.Config{Certificates: []tls.Certificate{k}, MinVersion: tls.VersionTLS12}
	server.StartTLS()
	defer server.Close()
	var codes []string
	for _, name := range []string{"小桃", "其他用户"} {
		id := runAdmin(t, a, action{Op: "create", Name: name}, true)
		runAdmin(t, a, action{Op: "pair", ID: id}, true)
		page, err := os.ReadFile(filepath.Join(a.entries[id].drive.root, "Pair.html"))
		if err != nil {
			t.Fatal(err)
		}
		_, tail, ok := strings.Cut(string(page), "this.select()'>")
		if !ok {
			t.Fatal("missing pairing box")
		}
		raw, _, _ := strings.Cut(tail, "</textarea>")
		var invite map[string]any
		if json.Unmarshal([]byte(html.UnescapeString(raw)), &invite) != nil || invite["user"] != id || invite["name"] != name || invite["pair"] != a.entries[id].drive.code || invite["pin"] != a.pin {
			t.Fatal("invalid invitation")
		}
		invite["hosts"] = []string{server.Listener.Addr().String()}
		info, _ := json.Marshal(invite)
		codes = append(codes, base64.StdEncoding.EncodeToString(info))
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	cli := exec.CommandContext(ctx, exe, t.TempDir())
	cli.Stdin = strings.NewReader(strings.Join(codes, "\n") + "\n")
	out, err := cli.CombinedOutput()
	t.Logf("%s", out)
	if err != nil {
		t.Fatal(err)
	}
}
