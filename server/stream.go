package main

import (
	"io"
	"net/http"
	"os"
	"sync"
	"time"
)

type readCloser struct {
	io.Reader
	io.Closer
}

const streamMax = 128 << 20

var streamBuffers = sync.Pool{New: func() any { b := make([]byte, 512<<10); return &b }}

// Every acknowledged segment is durable. A short connection keeps its
// contiguous prefix in .part. The file is never published until its
// SHA-256 matches the expected content identifier.
func appendSegment(w http.ResponseWriter, r *http.Request, part string, offset int64) (int64, error) {
	f, e := os.OpenFile(part, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600)
	if e != nil {
		return 0, e
	}
	if st, err := f.Stat(); err != nil || st.Size() != offset {
		f.Close()
		return 0, io.ErrShortWrite
	}
	ptr := streamBuffers.Get().(*[]byte)
	defer streamBuffers.Put(ptr)
	buf := *ptr
	var n int64
	controller := http.NewResponseController(w)
	for n < r.ContentLength {
		if n%(4<<20) == 0 {
			_ = controller.SetReadDeadline(time.Now().Add(2 * time.Minute))
		}
		m, re := io.ReadFull(r.Body, buf[:min(int64(len(buf)), r.ContentLength-n)])
		if m > 0 {
			k, we := f.Write(buf[:m])
			n += int64(k)
			if we != nil {
				e = we
				break
			}
		}
		if re != nil {
			e = re
			break
		}
	}
	syncErr := f.Sync()
	closeErr := f.Close()
	if syncErr != nil || closeErr != nil {
		_ = os.Truncate(part, offset)
		if syncErr != nil {
			return 0, syncErr
		}
		return 0, closeErr
	}
	return n, e
}
