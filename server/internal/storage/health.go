package storage

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"strings"
	"sync"
	"syscall"
	"taodrive/internal/pool"
	"time"
)

type DiskSignal struct {
	Disk, Temp                               int
	Letter, Label, Serial                    string
	Pending, Uncorrected, BadBlocks, Offline int64
	Known, Alarm                             bool
}
type DiskReport struct {
	BackupException               bool
	OriginalAllowed               bool
	At                            int64
	Main, Target, Warning         string
	Risk, Allowed, TargetRisk     bool
	Hold, TargetOffline, MainRisk bool
}
type monitorState struct {
	sync.RWMutex
	report     DiskReport
	serial     string
	lastFault  string
	lastMember sync.Map
}

const smartScript = `
$ErrorActionPreference='Stop'
[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false)
$smart=@(Get-CimInstance -Namespace root\wmi -ClassName MSStorageDriver_FailurePredictData -ErrorAction SilentlyContinue)
$phys=@(Get-PhysicalDisk -ErrorAction SilentlyContinue)
$events=@{}
try{Get-WinEvent -FilterHashtable @{LogName='System';ProviderName='disk';Id=7;StartTime=(Get-Date).AddDays(-7)} -MaxEvents 4096 -ErrorAction SilentlyContinue | ForEach-Object {if($_.Message -match '\\Harddisk(\d+)\\'){$events[[int]$Matches[1]]++}}}catch{}
$all=@(foreach($d in Get-CimInstance Win32_DiskDrive){
 $n=[int]$d.Index
 $x=@{Disk=$n;Known=$false;Alarm=$false;BadBlocks=[int]$events[$n];Pending=0;Uncorrected=0;Offline=0;Temp=0}
 $pd=@($phys|Where-Object { $_.DeviceId -eq [string]$n -and ($_.FriendlyName.Trim() -eq $d.Model.Trim() -or ($d.SerialNumber -and $_.SerialNumber -and $_.SerialNumber.Trim() -eq $d.SerialNumber.Trim()))})
 if($pd.Count -eq 1){
  if([string]$pd[0].HealthStatus -in 'Warning','Unhealthy'){$x.Alarm=$true}
  try{$stats=$pd[0]|Get-StorageReliabilityCounter -ErrorAction Stop
  $x.Temp=[int]$stats.Temperature
  if($null -ne $stats.ReadErrorsUncorrected){$x.Known=$true;$x.Uncorrected=[long]$stats.ReadErrorsUncorrected}
  if([long]$stats.WriteErrorsUncorrected -gt 0){$x.Alarm=$true}
  }catch{}
 }
 if($d.PNPDeviceID){
  foreach($a in $smart){if($a.InstanceName -eq ($d.PNPDeviceID+'_0')){
    $b=$a.VendorSpecific
    for($k=2;$k -lt 362;$k+=12){
     if($b[$k] -eq 197){$x.Pending=[BitConverter]::ToUInt32($b,$k+5);$x.Known=$true}
     if($b[$k] -eq 198){$x.Offline=[BitConverter]::ToUInt32($b,$k+5)}
    }
  }}
 }
 [PSCustomObject]$x
})
ConvertTo-Json -InputObject $all -Compress`

func (m *Manager) Health() DiskReport {
	m.Lock()
	settings := m.settings
	serial := settings.Serial
	m.Unlock()
	m.health.RLock()
	defer m.health.RUnlock()
	r := m.health.report
	if serial != m.health.serial || r.At == 0 {
		return DiskReport{Hold: true, Warning: "正在读取磁盘健康信息，暂不可释放空间"}
	}
	if age := time.Since(time.UnixMilli(r.At)); age > 12*time.Minute || age < 0 {
		r.Hold = true
		r.OriginalAllowed = false
		r.Allowed = false
		if !r.Risk {
			r.Warning = "磁盘健康数据已过期，暂停备份、核验、修复和清理"
		}
	} else if settings.riskEnabled() && r.TargetRisk && !r.MainRisk && !r.TargetOffline &&
		r.Main != "" && !strings.Contains(r.Main, "不可识别") && !strings.Contains(r.Main, "离线") {
		// Keep Hold/Allowed for scrub, repair, rotation and source removal.
		r.BackupException = true
		r.Warning = "备份盘有风险，仍按计划写入并回读。暂停自动核验、修复和手机清理"
	}
	return r
}

func (c config) riskEnabled() bool {
	return c.Serial != "" && c.Letter != "" && c.RiskVolume == c.Letter+"-"+c.Serial
}
func (r DiskReport) backupBlocked() bool { return r.At == 0 || r.Hold && !r.BackupException }
func (m *Manager) LastBackup(member string) int64 {
	if member != "" {
		if x, ok := m.health.lastMember.Load(member); ok {
			return x.(int64)
		}
		return 0
	}
	m.Lock()
	defer m.Unlock()
	return m.log.Last
}
func (m *Manager) refreshHealth() {
	m.Lock()
	c := m.settings
	m.Unlock()
	all, err := diskList()
	if err != nil {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, join(os.Getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe"), "-NoProfile", "-NonInteractive", "-Command", smartScript)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	b, e := cmd.Output()
	var signals []DiskSignal
	if e != nil || json.Unmarshal(bytes.TrimPrefix(b, []byte{239, 187, 191}), &signals) != nil {
		signals = nil
	}
	out := DiskReport{At: time.Now().UnixMilli()}
	describe := func(v volume) (string, bool, bool) {
		var x DiskSignal
		for _, s := range signals {
			if s.Disk == v.Disk && v.Disk >= 0 {
				x = s
				break
			}
		}
		alarm := x.Alarm || x.Pending > 0 || x.BadBlocks > 0 || x.Uncorrected > 0 || x.Offline > 0 || v.Health == "Warning" || v.Health == "Unhealthy"
		ok := v.Health == "Healthy" && x.Known && !alarm
		msg := v.Letter + " 盘 · "
		if alarm {
			msg += "高风险"
			if x.Pending > 0 {
				msg += fmt.Sprintf(" · 待处理扇区 %d", x.Pending)
			}
			if x.Uncorrected > 0 {
				msg += fmt.Sprintf(" · 不可纠正读取 %d", x.Uncorrected)
			}
			if x.BadBlocks > 0 {
				msg += fmt.Sprintf(" · 近 7 天坏块事件 %d", x.BadBlocks)
			}
		} else if ok {
			msg += "未发现异常"
		} else {
			msg += "健康数据不完整"
		}
		if x.Temp > 0 {
			msg += fmt.Sprintf(" · %d°C", x.Temp)
		}
		return msg, alarm, ok
	}
	var mainOK, backupOK bool
	if v, e := lookup(all, letter(vault)); e == nil {
		out.Main, out.Risk, mainOK = describe(v)
	} else {
		out.Main = "主盘不可识别"
	}
	for _, ext := range pool.List() {
		found := false
		for _, v := range all {
			if ext.Serial == v.Serial {
				found = true
				label, risk, ok := describe(v)
				out.Main += "\n扩展 " + label
				out.Risk = out.Risk || risk
				mainOK = mainOK && ok
				break
			}
		}
		if !found {
			mainOK = false
			out.Main += "\n扩展盘离线"
		}
	}
	out.MainRisk = out.Risk
	// A separate, explicitly requested read of the current library never
	// consults backup objects. All primary and extension volumes must pass.
	out.OriginalAllowed = mainOK && !out.MainRisk
	// Remember confirmed faults even if the volume is temporarily absent.
	// A missing volume must never clear an existing alarm or start a new job.
	marker := join(vault, "Catalog", "BackupAlert-v1.txt")
	old, readErr := loadFile(marker)
	knownFault := c.Serial != "" && strings.TrimSpace(string(old)) == c.Serial
	if readErr != nil && !os.IsNotExist(readErr) && c.Serial != "" {
		out.Hold = true
		out.Warning = "无法读取备份盘风险记录，已暂停相关任务"
	}
	if c.Letter == "" {
		out.Target = "尚未选择备份盘"
	} else if v, e := lookup(all, c.Letter); e == nil && v.Serial == c.Serial {
		out.Target, out.TargetRisk, backupOK = describe(v)
		// Bind legacy CRC evidence once to the configured volume, not a drive letter.
		if os.IsNotExist(readErr) {
			evidence := "none"
			if report, err := loadFile(join(vault, "Integrity.txt")); err == nil {
				for _, line := range strings.Split(strings.ToLower(string(report)), "\n") {
					if strings.Contains(line, strings.ToLower(c.Letter+":\\TaoDriveBackup\\"+c.Vault+"\\")) && (strings.Contains(line, "cyclic redundancy check") || strings.Contains(line, "循环冗余")) {
						evidence = c.Serial
						break
					}
				}
			}
			old = []byte(evidence)
			_ = atomic(marker, bytes.NewReader(old), "", false)
		}
		// Disk indexes can be reused after replacement. Do not pin an old
		// event to a different volume based solely on its disk number.
		confirmed := v.Health == "Unhealthy"
		for _, sig := range signals {
			if sig.Disk == v.Disk && (sig.Pending > 0 || sig.Uncorrected > 0 || sig.Offline > 0 || sig.Alarm) {
				confirmed = true
			}
		}
		if confirmed && out.TargetRisk && string(old) != c.Serial {
			_ = atomic(marker, strings.NewReader(c.Serial), "", true)
		}
		if string(old) == c.Serial && !out.TargetRisk {
			out.TargetRisk = true
			out.Target = c.Letter + " 盘 · 曾发生存储读取故障，请更换备份盘"
		}
	} else {
		out.TargetOffline = true
		out.Hold = true
		out.Target = c.Letter + " 盘离线"
		if _, err := lookup(all, c.Letter); err == nil {
			out.Target = c.Letter + " 盘卷标识已改变，请核对后重新选择"
		} else {
			for _, other := range all {
				if other.Serial == c.Serial {
					out.Target += " · 原卷现为 " + other.Letter + " 盘，请核对后重新选择"
					break
				}
			}
		}
		out.Warning = out.Target + "，已保留核验进度"
	}
	m.health.Lock()
	if knownFault || (m.health.lastFault == c.Serial && c.Serial != "") {
		if !out.TargetRisk {
			if out.TargetOffline {
				out.Target += " · 该卷曾出现读取故障"
			} else {
				out.Target = c.Letter + " 盘 · 曾发生读取故障，请更换备份盘"
			}
		}
		out.TargetRisk = true
		m.health.lastFault = c.Serial
	}
	out.Risk = out.Risk || out.TargetRisk
	out.Hold = out.Hold || out.Risk
	out.Allowed = mainOK && backupOK && !out.Hold
	if out.Risk {
		out.Warning = "硬盘风险 · 暂停自动核验、修复和手机清理"
		if out.TargetRisk {
			out.Warning += "。已暂停自动备份，请更换独立硬盘"
		}
	} else if !out.Allowed && c.Serial != "" && !out.Hold {
		out.Warning = "健康信息不足，暂不自动修复或释放空间"
	}
	m.health.report = out
	m.health.serial = c.Serial
	m.health.Unlock()
}
func (m *Manager) watchHealth() {
	for {
		m.refreshHealth()
		select {
		case <-m.wakeHealth:
		case <-time.After(5 * time.Minute):
		}
	}
}
func (m *Manager) fault(serial string) {
	m.health.Lock()
	defer m.health.Unlock()
	if serial == "" || m.health.serial != serial {
		return
	}
	m.health.lastFault = serial
	m.health.report.Hold = true
	m.health.report.Risk = true
	m.health.report.TargetRisk = true
	m.health.report.Allowed = false
	m.health.report.Warning = "备份盘读取错误 · 已暂停新备份、自动核验、修复与手机清理"
	m.health.report.Target = "备份盘出现读取错误，请检查硬盘"
	_ = atomic(join(vault, "Catalog", "BackupAlert-v1.txt"), strings.NewReader(serial), "", true)
}

// Hold applies to new work as well as running backup operations.
// Explicit recovery to a separate directory does not use this path.
func (m *Manager) backupPermit() error {
	h := m.Health()
	if h.Hold || h.At == 0 {
		return fmt.Errorf("备份已暂停 · %s", h.Warning)
	}
	return nil
}

// Bind check results to the selected volume and the most recent completed
// backup without exposing the volume ID or mounting the backup disk.
func (m *Manager) ReviewScope(member string) string {
	if m == nil {
		return ""
	}
	m.Lock()
	c := m.settings
	m.Unlock()
	return sum([]byte(fmt.Sprintf("%s/%s/%s/%s/%d", c.Vault, c.Letter, c.Serial, member, m.LastBackup(member))))
}
