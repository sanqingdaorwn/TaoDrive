// Extra volumes contain only new objects. The primary catalogue stays in place.
package pool

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"unsafe"
)

type Volume struct{ Letter, Serial, Root string }

var mu sync.RWMutex
var root, resolvedRoot string
var mounts []Volume
var routes = map[string]string{}
var kernel = syscall.NewLazyDLL("kernel32.dll")

func free(path string) uint64 {
	var n uint64
	p, e := syscall.UTF16PtrFromString(path)
	if e != nil {
		return 0
	}
	kernel.NewProc("GetDiskFreeSpaceExW").Call(uintptr(unsafe.Pointer(p)), uintptr(unsafe.Pointer(&n)), 0, 0)
	return n
}
func Init(dir string) error {
	root = filepath.Clean(dir)
	resolvedRoot, _ = filepath.EvalSymlinks(root)
	b, e := os.ReadFile(filepath.Join(dir, "Volumes.json"))
	if os.IsNotExist(e) {
		return nil
	}
	if e != nil {
		return e
	}
	var cfg struct {
		Volumes []Volume
		Routes  map[string]string
	}
	if e = json.Unmarshal(b, &cfg); e != nil || cfg.Routes == nil {
		return fmt.Errorf("扩展盘配置损坏，请保留原文件并恢复 Volumes.json")
	}
	mounts = cfg.Volumes
	routes = cfg.Routes
	return nil
}
func save() error {
	b, _ := json.Marshal(struct {
		Volumes []Volume
		Routes  map[string]string
	}{mounts, routes})
	f, e := os.CreateTemp(root, "vol-*.tmp")
	if e != nil {
		return e
	}
	defer os.Remove(f.Name())
	_, e = f.Write(b)
	if e == nil {
		e = f.Sync()
	}
	if x := f.Close(); e == nil {
		e = x
	}
	if e != nil {
		return e
	}
	return os.Rename(f.Name(), filepath.Join(root, "Volumes.json"))
}
func List() []Volume { mu.RLock(); defer mu.RUnlock(); return append([]Volume{}, mounts...) }
func Add(letter, serial, library string) error {
	mu.Lock()
	defer mu.Unlock()
	for _, v := range mounts {
		if v.Serial == serial {
			return fmt.Errorf("已添加此盘")
		}
	}
	var buf [128]uint16
	p, _ := syscall.UTF16PtrFromString(letter + ":\\")
	n, _, err := kernel.NewProc("GetVolumeNameForVolumeMountPointW").Call(uintptr(unsafe.Pointer(p)), uintptr(unsafe.Pointer(&buf[0])), 128)
	if n == 0 {
		return err
	}
	dst := filepath.Join(syscall.UTF16ToString(buf[:]), "TaoDrivePool", library)
	for _, d := range []string{"Archive", "Trash"} {
		if e := os.MkdirAll(filepath.Join(dst, d), 0700); e != nil {
			return e
		}
	}
	mounts = append(mounts, Volume{letter, serial, dst})
	if e := save(); e != nil {
		mounts = mounts[:len(mounts)-1]
		return e
	}
	return nil
}
func Assign(id string, size int64) error {
	mu.Lock()
	defer mu.Unlock()
	if len(mounts) == 0 {
		return nil
	}
	if dir := routes[id]; dir != "" {
		_, e := os.Stat(filepath.Join(dir, "Archive"))
		return e
	}
	p := filepath.Join(root, "Archive", id)
	for _, s := range []string{p + ".data", p + ".part", p + ".json", filepath.Join(root, "Trash", id+".stamp")} {
		if _, e := os.Lstat(s); !os.IsNotExist(e) {
			return nil
		}
	}
	need := uint64(size) + (4 << 30)
	if free(root) > need {
		return nil
	}
	for _, v := range mounts {
		if free(v.Root) > need {
			routes[id] = v.Root
			if e := save(); e != nil {
				delete(routes, id)
				return e
			}
			return nil
		}
	}
	return nil
}
func originalLibrary(dir string) bool {
	return strings.EqualFold(dir, root) || (resolvedRoot != "" && strings.EqualFold(dir, resolvedRoot))
}
func Path(path string) string {
	ext := filepath.Ext(path)
	if ext != ".data" && ext != ".part" {
		return path
	}
	mu.RLock()
	defer mu.RUnlock()
	if len(routes) == 0 || !originalLibrary(filepath.Dir(filepath.Dir(path))) {
		return path
	}
	file := filepath.Base(path)
	dir := routes[strings.TrimSuffix(file, ext)]
	if dir == "" {
		return path
	}
	return filepath.Join(dir, filepath.Base(filepath.Dir(path)), file)
}
func Entries(folder string) ([]os.DirEntry, error) {
	files, e := os.ReadDir(folder)
	if e != nil {
		return nil, e
	}
	if !originalLibrary(filepath.Dir(folder)) {
		return files, nil
	}
	for _, v := range List() {
		rows, e := os.ReadDir(filepath.Join(v.Root, filepath.Base(folder)))
		if e != nil {
			return nil, fmt.Errorf("扩展盘 %s 离线，操作暂停", v.Letter)
		}
		for _, row := range rows {
			if strings.HasSuffix(row.Name(), ".data") || strings.HasSuffix(row.Name(), ".part") {
				files = append(files, row)
			}
		}
	}
	return files, nil
}
