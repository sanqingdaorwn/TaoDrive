package main

import (
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"taodrive/internal/pool"
)

// This path returns before any network binding, key generation, or file write.
func audit(dir string, out io.Writer) error {
	store := filepath.Join(dir, "Archive")
	files, e := pool.Entries(store)
	if e != nil {
		return fmt.Errorf("未找到归档目录，请核对位置: %w", e)
	}
	for _, name := range []string{"device", "identity.pem"} {
		if s, e := os.Stat(filepath.Join(dir, name)); e != nil || !s.Mode().IsRegular() || s.Size() == 0 {
			return fmt.Errorf("未检测到完整配对信息，请检查 %s，未修改任何文件", name)
		}
	}
	trash := filepath.Join(dir, "Trash")
	bin, err := pool.Entries(trash)
	if err != nil && !os.IsNotExist(err) {
		return err
	}
	archiveCount, err := auditStore(store, files, out, false)
	if err != nil {
		return err
	}
	trashCount, err := auditStore(trash, bin, out, true)
	if err != nil {
		return err
	}
	if archiveCount+trashCount == 0 {
		return fmt.Errorf("未发现归档或回收站原件，请核对服务目录")
	}
	fmt.Fprintln(out, "核对通过。未写入归档，未启动服务。")
	return nil
}
func auditStore(store string, files []os.DirEntry, out io.Writer, bin bool) (int, error) {
	if bin {
		fmt.Fprintln(out, "NAS 回收站")
	} else {
		fmt.Fprintln(out, "NAS 归档")
	}
	var count, failed, partial, seen int
	var total int64
	for _, f := range files {
		if strings.HasSuffix(f.Name(), ".data") {
			count++
		}
	}
	fmt.Fprintf(out, "待核对原件 %d 个，逐个读取进行 SHA-256 校验。请保持服务停止。\n", count)
	for _, f := range files {
		name := f.Name()
		switch filepath.Ext(name) {
		case ".part":
			partial++
			continue
		case ".json":
			if _, err := os.Stat(pool.Path(filepath.Join(store, strings.TrimSuffix(name, ".json")+".data"))); err != nil {
				failed++
				fmt.Fprintln(out, "索引缺少原件", name)
			}
		case ".data":
			id := strings.TrimSuffix(name, ".data")
			seen++
			if bin {
				if _, ok := readDeletion(filepath.Join(store, id), id); !ok {
					failed++
					fmt.Fprintln(out, "回收时间信息异常", name)
				}
			}
			meta, e := os.ReadFile(filepath.Join(store, id+".json"))
			var item Item
			spec, err := f.Info()
			if !valid.MatchString(id) || e != nil || err != nil || !spec.Mode().IsRegular() || json.Unmarshal(meta, &item) != nil || item.ID != id || item.Size != spec.Size() || digest(pool.Path(filepath.Join(store, name))) != id {
				failed++
				fmt.Fprintln(out, "校验失败", name)
				continue
			}
			total += item.Size
			if seen%100 == 0 {
				fmt.Fprintf(out, "%d / %d\n", seen, count)
			}
		}
	}
	fmt.Fprintf(out, "原件 %d 个，核对通过 %.2f GiB，未完成分块 %d 个，异常 %d 项。\n", count, float64(total)/(1<<30), partial, failed)
	if failed > 0 {
		return count, fmt.Errorf("请停止升级并核对原服务目录，保留所有原始文件")
	}
	return count, nil
}
