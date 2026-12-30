package main

// The files table is a rebuildable cache of sidecars and originals.
// For personal libraries the account table in the same database is durable.
import (
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"taodrive/internal/pool"
	"unsafe"
)

var sqlite = syscall.NewLazyDLL(filepath.Join(os.Getenv("SystemRoot"), "System32", "winsqlite3.dll"))

// SQLite owns column memory only until the next step or finalize. Copy
// it into Go memory while the statement is positioned on the current row.
var moveBytes = syscall.NewLazyDLL(filepath.Join(os.Getenv("SystemRoot"), "System32", "kernel32.dll")).NewProc("RtlMoveMemory")

func columnCopy(data, length uintptr) []byte {
	if data == 0 || length == 0 || length > 1<<16 {
		return nil
	}
	b := make([]byte, int(length))
	moveBytes.Call(uintptr(unsafe.Pointer(&b[0])), data, length)
	return b
}

type diskRow struct {
	Item
	Modified, Length int64
}
type fastIndex struct {
	db   uintptr
	rows map[string]diskRow
}

func (i *fastIndex) exec(sql string) bool {
	if i.db == 0 {
		return false
	}
	p, _ := syscall.BytePtrFromString(sql)
	rc, _, _ := sqlite.NewProc("sqlite3_exec").Call(i.db, uintptr(unsafe.Pointer(p)), 0, 0, 0)
	return rc == 0
}
func (i *fastIndex) close() {
	if i.db != 0 {
		sqlite.NewProc("sqlite3_close").Call(i.db)
		i.db = 0
	}
}
func openLibrary(dir string, create bool) *fastIndex {
	i := &fastIndex{rows: map[string]diskRow{}}
	for _, name := range []string{"open_v2", "close", "exec", "prepare_v2", "step", "column_blob", "column_bytes", "finalize"} {
		if sqlite.NewProc("sqlite3_"+name).Find() != nil {
			return i
		}
	}
	if create && os.MkdirAll(dir, 0700) != nil {
		return i
	}
	path, _ := syscall.BytePtrFromString(filepath.Join(dir, "Library.sqlite"))
	flags := uintptr(2)
	if create {
		flags |= 4
	}
	code, _, _ := sqlite.NewProc("sqlite3_open_v2").Call(uintptr(unsafe.Pointer(path)), uintptr(unsafe.Pointer(&i.db)), flags, 0)
	if code != 0 {
		i.close()
	}
	return i
}
func initializeIndex(dir string, create bool) *fastIndex {
	i := openLibrary(dir, create)
	if !i.exec("CREATE TABLE IF NOT EXISTS files(id TEXT PRIMARY KEY, meta BLOB NOT NULL);BEGIN IMMEDIATE;") {
		i.close()
		return i
	}
	query, _ := syscall.BytePtrFromString("SELECT meta FROM files")
	var stmt uintptr
	code, _, _ := sqlite.NewProc("sqlite3_prepare_v2").Call(i.db, uintptr(unsafe.Pointer(query)), 0xffffffff, uintptr(unsafe.Pointer(&stmt)), 0)
	if code != 0 {
		return i
	}
	defer sqlite.NewProc("sqlite3_finalize").Call(stmt)
	step, blob, length := sqlite.NewProc("sqlite3_step"), sqlite.NewProc("sqlite3_column_blob"), sqlite.NewProc("sqlite3_column_bytes")
	for {
		r, _, _ := step.Call(stmt)
		if r != 100 {
			break
		}
		data, _, _ := blob.Call(stmt, 0)
		n, _, _ := length.Call(stmt, 0)
		if data == 0 || n > 1<<16 {
			continue
		}
		var x diskRow
		if json.Unmarshal(columnCopy(data, n), &x) == nil && valid.MatchString(x.ID) {
			i.rows[x.ID] = x
		}
	}
	return i
}
func (d *Drive) indexed(store string) ([]Item, error) {
	d.indexMu.Lock()
	defer d.indexMu.Unlock()
	files, e := os.ReadDir(store)
	if e != nil {
		return nil, e
	}
	ix := initializeIndex(filepath.Join(d.root, "Catalog"), d.memberID == "")
	defer ix.close()
	if d.memberID != "" && ix.db == 0 {
		return nil, fmt.Errorf("用户数据库不可用")
	}
	items := []Item{}
	for _, f := range files {
		id, ok := strings.CutSuffix(f.Name(), ".json")
		if !ok || !valid.MatchString(id) {
			continue
		}
		st, e := f.Info()
		if e != nil || !st.Mode().IsRegular() {
			continue
		}
		row, known := ix.rows[id]
		delete(ix.rows, id)
		if !known || row.Modified != st.ModTime().UnixNano() || row.Length != st.Size() {
			data, e := os.ReadFile(filepath.Join(store, f.Name()))
			row = diskRow{Modified: st.ModTime().UnixNano(), Length: st.Size()}
			if e != nil || json.Unmarshal(data, &row.Item) != nil || row.ID != id {
				continue
			}
			raw, _ := json.Marshal(row)
			ix.exec(fmt.Sprintf("INSERT OR REPLACE INTO files VALUES('%s',X'%s')", id, hex.EncodeToString(raw)))
		}
		if s, e := os.Stat(pool.Path(filepath.Join(store, id+".data"))); e == nil && s.Mode().IsRegular() && s.Size() == row.Size {
			items = append(items, row.Item)
		}
	}
	for id := range ix.rows {
		ix.exec("DELETE FROM files WHERE id='" + id + "'")
	}
	ix.exec("COMMIT")
	return items, nil
}
