package main

import (
	"os"
	"path/filepath"
	"syscall"
)

// The archive and incoming partial are on the same volume. MoveFile refuses
// an existing destination, including a file created since our last stat.
func publishPart(part, dst string) error {
	from, err := syscall.UTF16PtrFromString(part)
	if err != nil {
		return err
	}
	to, err := syscall.UTF16PtrFromString(dst)
	if err != nil {
		return err
	}
	return syscall.MoveFile(from, to)
}

// Quarantine a confirmed mismatch outside Archive, Trash and snapshot data.
// Reserve at most one rejected copy per expected ID. No prior file is
// overwritten. If the move fails a conflict is returned with the part intact.
func rejectUpload(part, id string) error {
	dir := filepath.Join(filepath.Dir(filepath.Dir(part)), "RejectedUploads")
	if err := os.MkdirAll(dir, 0700); err != nil {
		return err
	}
	st, err := os.Lstat(dir)
	if err != nil {
		return err
	}
	if !st.IsDir() || st.Mode()&os.ModeSymlink != 0 {
		return os.ErrInvalid
	}
	return publishPart(part, filepath.Join(dir, id+".bad"))
}
