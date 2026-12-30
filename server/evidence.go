package main

import (
	"os"
	"path/filepath"
	"strings"
	"taodrive/internal/storage"
	"time"
)

// A previous result is evidence, never authority to release a phone copy.
// Preserve only the most recent verdict per ID, with no paths or reuse stamps.
func carryHistory(s checkFile) []storage.ReviewRow {
	rows := make([]storage.ReviewRow, 0, max(len(s.History), len(s.Rows)))
	byID := make(map[string]int)
	for _, group := range [][]storage.ReviewRow{s.History, s.Rows} {
		for _, r := range group {
			if !valid.MatchString(r.ID) || r.At <= 0 {
				continue
			}
			r.Stamp = ""
			r.Repaired = false
			if i, ok := byID[r.ID]; ok {
				if r.At >= rows[i].At {
					rows[i] = r
				}
				continue
			}
			byID[r.ID] = len(rows)
			rows = append(rows, r)
		}
	}
	return rows
}

func (j *replicaJob) historyForRestart(prior checkFile, resume bool, ids []string) []storage.ReviewRow {
	var rows []storage.ReviewRow
	if resume {
		rows = carryHistory(prior)
	} else {
		rows = prior.History
	}
	keep := make(map[string]bool, len(ids))
	for _, id := range ids {
		keep[id] = true
	}
	out := make([]storage.ReviewRow, 0, len(rows))
	for _, r := range rows {
		if keep[r.ID] && r.State != "absent" {
			out = append(out, r)
		}
	}
	return out
}

// Import only numbered active-backup findings. Do not expose names or paths,
// convert trash reminders into errors, or count old issues in this run.
func mergeReport(dir string, s *checkFile) {
	path := filepath.Join(dir, "Integrity.txt")
	fi, err := os.Lstat(path)
	if err != nil || !fi.Mode().IsRegular() || fi.Size() > 32<<20 || fi.ModTime().After(time.Now()) {
		return
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return
	}
	stamp := fi.ModTime().UnixMilli()
	known := make(map[string]int64)
	for _, r := range s.History {
		known[r.ID] = r.At
	}
	for _, r := range s.Rows {
		known[r.ID] = max(known[r.ID], r.At)
	}
	ids := make(map[string]bool)
	for _, line := range strings.Split(string(data), "\n") {
		prefix, rest, ok := strings.Cut(strings.TrimSpace(line), ". 在库文件的备份 · ")
		if !ok || prefix == "" || strings.Trim(prefix, "0123456789") != "" {
			continue
		}
		fields := strings.Fields(rest)
		if len(fields) == 0 {
			continue
		}
		id := fields[len(fields)-1]
		if !valid.MatchString(id) || ids[id] {
			continue
		}
		ids[id] = true
		if known[id] >= stamp {
			continue
		}
		// This is a historical finding. A current pass will supersede it.
		s.History = append(s.History, storage.ReviewRow{ID: id, State: "backup_error", At: stamp})
	}
	if s.Failed > 0 && s.BackupErrors+s.OriginalErrors == 0 {
		for i, r := range s.Rows {
			if ids[r.ID] && r.State == "error" {
				s.Rows[i].State = "backup_error"
				s.BackupErrors++
			}
		}
	}
}
