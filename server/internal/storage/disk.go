package storage

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"syscall"
	"taodrive/internal/pool"
	"time"
)

var home, vault, configPath string
var join = filepath.Join
var fileID = regexp.MustCompile("^[a-f0-9]{64}$")
var repoID = regexp.MustCompile("^[a-f0-9]{16}$")
var stampPattern = regexp.MustCompile("^[0-9]{8}-[0-9]{6}-[a-f0-9]{16}[.]zip$")

type volume struct {
	Letter, Label, Serial, Format, Health string
	Disk                                  int
	Free, Size                            int64
}
type config struct {
	// Bind the exception to the selected volume. Re-selecting a disk resets it.
	RiskVolume            string `json:"RiskVolume,omitempty"`
	Letter, Serial, Vault string
	Hours                 int
	Clock                 string
}

func gi(n int64) float64     { return float64(n) / (1 << 30) }
func sum(b []byte) string    { return fmt.Sprintf("%x", sha256.Sum256(b)) }
func root(v volume) string   { return v.Letter + ":\\" }
func letter(p string) string { return strings.ToUpper(strings.TrimSuffix(filepath.VolumeName(p), ":")) }
func diskList() ([]volume, error) {
	script := `
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$health=@{}
try{foreach($disk in Get-Disk){$health[[int]$disk.Number]=[string]$disk.HealthStatus}}catch{}
$vs=@(foreach($d in Get-CimInstance Win32_LogicalDisk -Filter 'DriveType=2 OR DriveType=3'){
 if(!$d.VolumeSerialNumber -or !$d.FileSystem){continue}
 $l=$d.DeviceID.Substring(0,1)
 $n=-1
 try{
  $p=@(Get-CimAssociatedInstance -InputObject $d -Association Win32_LogicalDiskToPartition -ResultClassName Win32_DiskPartition)
  if($p.Count -eq 1 -and $null -ne $p[0].DiskIndex){$n=[int]$p[0].DiskIndex}
 }catch{}
 if($n -lt 0){
  try{
   $p=@(Get-Partition -DriveLetter $l)
   if($p.Count -eq 1 -and $null -ne $p[0].DiskNumber){$n=[int]$p[0].DiskNumber}
  }catch{}
 }
 [pscustomobject]@{Health=[string]$health[$n];Letter=[string]$l;Serial=[string]$d.VolumeSerialNumber;Disk=$n;Label=[string]$d.VolumeName;Format=[string]$d.FileSystem;Free=[long]$d.FreeSpace;Size=[long]$d.Size}
})
ConvertTo-Json -InputObject $vs -Compress`
	ps := join(os.Getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, ps, "-NoProfile", "-NonInteractive", "-Command", script)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	b, e := cmd.Output()
	var vs []volume
	if e != nil || json.Unmarshal(bytes.TrimPrefix(b, []byte{239, 187, 191}), &vs) != nil || len(vs) == 0 {
		return nil, fmt.Errorf("无法取得本机磁盘信息，请确认本机磁盘已挂载且可以访问")
	}
	return vs, nil
}
func lookup(vs []volume, l string) (volume, error) {
	for _, v := range vs {
		if v.Letter == l {
			return v, nil
		}
	}
	return volume{}, fmt.Errorf("无法识别磁盘 %s:，请检查盘符或连接", l)
}
func inspect(path string, dir bool) (os.FileInfo, error) {
	st, e := os.Lstat(path)
	if e != nil {
		return nil, e
	}
	if (dir && !st.IsDir()) || (!dir && !st.Mode().IsRegular()) || st.Sys().(*syscall.Win32FileAttributeData).FileAttributes&syscall.FILE_ATTRIBUTE_REPARSE_POINT != 0 {
		return nil, fmt.Errorf("拒绝使用链接或异常路径 %s", path)
	}
	return st, nil
}
func folder(path string, create bool) error {
	if create {
		if e := os.Mkdir(path, 0700); e != nil && !os.IsExist(e) {
			return e
		}
	}
	_, e := inspect(path, true)
	return e
}
func regular(path string) (os.FileInfo, error) { return inspect(path, false) }
func loadFile(path string) ([]byte, error) {
	if _, e := regular(path); e != nil {
		return nil, e
	}
	return os.ReadFile(path)
}
func source(vs []volume) (volume, string, error) {
	var v volume
	for _, p := range []string{vault, join(vault, "Archive")} {
		if e := folder(p, false); e != nil {
			return v, "", e
		}
	}
	b, e := loadFile(join(vault, "identity.pem"))
	if e != nil || len(b) == 0 {
		return v, "", fmt.Errorf("未找到完整的 TaoVault 身份信息。请将工具放在原 TaoDrive.exe 旁边")
	}
	v, e = lookup(vs, letter(vault))
	return v, sum(b)[:16], e
}
func readConfig() (config, error) {
	var c config
	b, e := loadFile(configPath)
	if e != nil || json.Unmarshal(b, &c) != nil || !repoID.MatchString(c.Vault) || c.Serial == "" {
		return c, fmt.Errorf("请先用菜单 1 设置备份盘")
	}
	return c, nil
}
func dest(c config, vs []volume) (volume, string, error) {
	src, id, e := source(vs)
	if e != nil {
		return volume{}, "", e
	}
	v, e := lookup(vs, c.Letter)
	if e != nil {
		return v, "", e
	}
	if v.Serial != c.Serial || id != c.Vault {
		return v, "", fmt.Errorf("目标卷或归档身份已改变，已停止，请核对并重新选盘")
	}
	if src.Disk < 0 || v.Disk < 0 {
		return v, "", fmt.Errorf("无法确认磁盘编号，暂时无法安全备份。请检查 Windows 磁盘管理")
	}
	for _, ext := range pool.List() {
		present := false
		for _, disk := range vs {
			if disk.Serial == ext.Serial && disk.Disk >= 0 {
				present = true
				if disk.Disk == v.Disk {
					return v, "", fmt.Errorf("扩展盘不能作为备份盘")
				}
			}
		}
		if !present {
			return v, "", fmt.Errorf("扩展盘离线，请检查连接")
		}
	}
	if src.Disk == v.Disk || src.Serial == v.Serial {
		return v, "", fmt.Errorf("备份盘不能与原库在同一块磁盘上")
	}
	if v.Format != "NTFS" && v.Format != "exFAT" && v.Format != "ReFS" {
		return v, "", fmt.Errorf("请选择 NTFS、exFAT 或 ReFS 硬盘")
	}
	return v, join(root(v), "TaoDriveBackup", id), nil
}
func names(dir string, re *regexp.Regexp) ([]string, error) {
	entries, e := os.ReadDir(dir)
	if e != nil {
		return nil, e
	}
	var result []string
	for _, f := range entries {
		if re.MatchString(f.Name()) {
			result = append(result, f.Name())
		}
	}
	sort.Sort(sort.Reverse(sort.StringSlice(result)))
	return result, nil
}

// Only the companion's settings may be replaced. Never overwrite a media object.
func atomic(path string, r io.Reader, id string, replace bool) error {
	f, e := os.CreateTemp(filepath.Dir(path), ".writing-*.tmp")
	if e != nil {
		return e
	}
	defer os.Remove(f.Name())
	h := sha256.New()
	_, e = io.Copy(io.MultiWriter(f, h), r)
	if e == nil && id != "" && fmt.Sprintf("%x", h.Sum(nil)) != id {
		e = fmt.Errorf("文件内容与原件编号不符 %s", id)
	}
	if e == nil {
		e = f.Sync()
	}
	if x := f.Close(); e == nil {
		e = x
	}
	if e != nil {
		return e
	}
	if replace {
		return os.Rename(f.Name(), path)
	}
	from, e := syscall.UTF16PtrFromString(f.Name())
	if e != nil {
		return e
	}
	to, e := syscall.UTF16PtrFromString(path)
	if e != nil {
		return e
	}
	return syscall.MoveFile(from, to)
}
func (m *Manager) copyData(src, dst, id string, guard ...copyGuard) error {
	if _, e := regular(src); e != nil {
		return e
	}
	f, e := os.Open(src)
	if e != nil {
		return e
	}
	defer f.Close()
	var input io.Reader = f
	if len(guard) > 0 {
		if e := guard[0].backupPermit(); e != nil {
			return e
		}
		input = backupStream{f, guard[0]}
	}
	return atomic(dst, io.TeeReader(input, m), id, false)
}

type backupStream struct {
	f     *os.File
	guard copyGuard
}

func (b backupStream) Read(data []byte) (int, error) {
	if err := b.guard.backupPermit(); err != nil {
		return 0, err
	}
	return b.f.Read(data)
}
