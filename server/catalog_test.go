package main

import (
	"bytes"
	"encoding/binary"
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestCaptureDates(t *testing.T) {
	if fromName("Screenshot_20261221_111944.jpg") != time.Date(2026, 12, 21, 11, 19, 44, 0, time.Local).UnixMilli() {
		t.Error("screenshot date")
	}
	if fromName("IMG_20220231_153233.jpg") != 0 || fromName("Image_1102165755449.jpg") != 0 {
		t.Error("bad fallback")
	}
	b := make([]byte, 220)
	copy(b, "II*\x00")
	put := binary.LittleEndian
	put.PutUint32(b[4:], 8)
	set := func(i int, tag uint16, typ uint16, n uint32, arg uint32) {
		put.PutUint16(b[i:], tag)
		put.PutUint16(b[i+2:], typ)
		put.PutUint32(b[i+4:], n)
		put.PutUint32(b[i+8:], arg)
	}
	put.PutUint16(b[8:], 2)
	set(10, 0x8769, 4, 1, 38)
	set(22, 0x8825, 4, 1, 70)
	put.PutUint16(b[38:], 2)
	set(40, 0x9003, 2, 20, 132)
	set(52, 0x9011, 2, 7, 154)
	copy(b[132:], "2020:01:21 14:23:09")
	copy(b[154:], "+08:00")
	put.PutUint16(b[70:], 4)
	set(72, 1, 2, 2, 'N')
	set(84, 2, 5, 3, 168)
	set(96, 3, 2, 2, 'W')
	set(108, 4, 5, 3, 192)
	for i, v := range []uint32{39, 30, 0, 114, 15, 0} {
		put.PutUint32(b[168+i*8:], v)
		put.PutUint32(b[172+i*8:], 1)
	}
	d := readTIFF(b)
	if d.Origin != "exif" || d.Taken != time.Date(2020, 1, 21, 6, 23, 9, 0, time.UTC).UnixMilli() || len(d.Place) != 2 || d.Place[0] != 39.5 || d.Place[1] != -114.25 {
		t.Fatal(d)
	}
	for i := 0; i < len(b); i++ {
		readTIFF(b[:i])
	}
	movie := make([]byte, 24)
	binary.BigEndian.PutUint32(movie, 24)
	copy(movie[4:], "moov")
	binary.BigEndian.PutUint32(movie[8:], 16)
	copy(movie[12:], "mvhd")
	binary.BigEndian.PutUint32(movie[20:], 2082844800+1599999999)
	if movieDate(bytes.NewReader(movie), 0, 24, false) != 1599999999000 {
		t.Fatal("movie time")
	}
}
func TestFoldersAreMetadata(t *testing.T) {
	root := t.TempDir()
	store := filepath.Join(root, "Archive")
	os.MkdirAll(store, 0700)
	os.MkdirAll(filepath.Join(root, "Trash"), 0700)
	x := []byte("archived content")
	id := hash(x)
	name := "VID_20240515_121500.mp4"
	file := filepath.Join(store, id+".data")
	os.WriteFile(file, x, 0600)
	info := Item{id, name, int64(len(x)), time.Now().UnixMilli()}
	raw, _ := json.Marshal(info)
	os.WriteFile(filepath.Join(store, id+".json"), raw, 0600)
	key := token()
	os.WriteFile(filepath.Join(root, "device"), []byte(hash([]byte(key))), 0600)
	d := &Drive{root: root}
	call := func(method, path string, body []byte, expected int) []byte {
		r := httptest.NewRequest(method, path, bytes.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+key)
		w := httptest.NewRecorder()
		d.ServeHTTP(w, r)
		if w.Code != expected {
			t.Fatalf("%s: %d", path, w.Code)
		}
		return w.Body.Bytes()
	}
	payload, _ := json.Marshal([]Incoming{{ID: id, Media: "video", Folder: "DCIM/Trip"}, {ID: id, Media: "video", Folder: "Movies/Trip"}})
	call("POST", "/sources", payload, 200)
	call("POST", "/sources", payload, 200)
	call("POST", "/sources", []byte("[{\"ID\":\"../invalid\"}]"), 400)
	call("GET", "/list?catalog=1", nil, 200)
	for i := 0; i < 300; i++ {
		d.catalog.Lock()
		active := d.catalog.active
		d.catalog.Unlock()
		if !active {
			break
		}
		time.Sleep(time.Millisecond * 5)
	}
	d = &Drive{root: root}
	var list struct {
		Items   []Listed
		Pending int
	}
	if json.Unmarshal(call("GET", "/list?catalog=1", nil, 200), &list) != nil || len(list.Items) != 1 || len(list.Items[0].Folders) != 2 || list.Items[0].Origin != "filename" || list.Pending != 0 {
		t.Fatal(list)
	}
	legacy, _ := json.Marshal([]Item{info})
	if !bytes.Equal(bytes.TrimSpace(call("GET", "/list", nil, 200)), legacy) || digest(file) != id {
		t.Error("legacy archive modified")
	}
}
