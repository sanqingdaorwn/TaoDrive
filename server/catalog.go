package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"taodrive/internal/pool"
	"time"
)

type Catalog struct {
	sync.Mutex
	Sources map[string]Source
	Found   map[string]Derived
	active  bool
}
type Source struct {
	Organized          bool
	Folders            []string
	Media              string
	Captured, Modified int64
	GPS                []float64
}
type Listed struct {
	Item
	Source
	Derived
}
type Incoming struct {
	ID, Folder, Media  string
	Captured, Modified int64
	GPS                []float64
}

func (d *Drive) loadCatalog() error {
	c := &d.catalog
	if c.Sources != nil {
		return nil
	}
	file := filepath.Join(d.root, "Catalog", "index-v1.json")
	var x struct {
		Sources map[string]Source
		Found   map[string]Derived
	}
	b, e := os.ReadFile(file)
	if os.IsNotExist(e) {
		if prev, err := os.ReadFile(file + ".previous"); err == nil && json.Valid(prev) {
			if err = durable(file, prev); err != nil {
				return err
			}
			b, e = prev, nil
			d.stats.alert.Store("主索引缺失，已从前一版恢复并重新读取媒体信息")
		}
	}
	if e == nil {
		if json.Unmarshal(b, &x) != nil || x.Sources == nil || x.Found == nil {
			// Keep the damaged index and use the previous generation when available.
			if err := durable(file+"."+time.Now().Format("20060102-150405.000000000")+".damaged", b); err != nil {
				return err
			}
			prev, _ := os.ReadFile(file + ".previous")
			x.Sources = nil
			x.Found = nil
			if json.Unmarshal(prev, &x) != nil || x.Sources == nil || x.Found == nil {
				x.Sources = map[string]Source{}
				x.Found = map[string]Derived{}
			}
			safe, err := json.Marshal(x)
			if err != nil {
				return err
			}
			if err = durable(file, safe); err != nil {
				return err
			}
			d.stats.alert.Store("索引异常，已保留损坏文件并恢复可用记录，请核对目录")
		}
	} else if !os.IsNotExist(e) {
		return e
	} else {
		x.Sources = map[string]Source{}
		x.Found = map[string]Derived{}
	}
	c.Sources = x.Sources
	c.Found = x.Found
	return nil
}
func (d *Drive) saveCatalog(sources map[string]Source) error {
	dir := filepath.Join(d.root, "Catalog")
	if e := os.MkdirAll(dir, 0700); e != nil {
		return e
	}
	tmp, e := os.CreateTemp(dir, "write-*.tmp")
	if e != nil {
		return e
	}
	defer os.Remove(tmp.Name())
	e = json.NewEncoder(tmp).Encode(struct {
		Sources map[string]Source
		Found   map[string]Derived
	}{sources, d.catalog.Found})
	if e == nil {
		e = tmp.Sync()
	}
	if closeErr := tmp.Close(); e == nil {
		e = closeErr
	}
	if e != nil {
		return e
	}
	file := filepath.Join(dir, "index-v1.json")
	if b, err := os.ReadFile(file); err == nil && json.Valid(b) {
		if e = durable(file+".previous", b); e != nil {
			return e
		}
	}
	return os.Rename(tmp.Name(), file)
}
func (d *Drive) recordSources(w http.ResponseWriter, r *http.Request) {
	var in []Incoming
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 1024*1024)).Decode(&in) != nil || len(in) > 256 {
		bad(w, 400)
		return
	}
	for _, row := range in {
		if !valid.MatchString(row.ID) || len(row.Folder) > 2048 || strings.ContainsAny(row.Folder, "\x00\r\n") || !slices.Contains([]string{"photo", "video", "audio", "file"}, row.Media) {
			bad(w, 400)
			return
		}
		// Folder names are labels, never paths to open or create on the NAS.
		if _, e := os.Stat(pool.Path(filepath.Join(d.root, "Archive", row.ID+".data"))); e != nil {
			bad(w, 404)
			return
		}
	}
	c := &d.catalog
	c.Lock()
	defer c.Unlock()
	if d.loadCatalog() != nil {
		bad(w, 500)
		return
	}
	next := make(map[string]Source, len(c.Sources)+len(in))
	for k, v := range c.Sources {
		next[k] = v
	}
	for _, row := range in {
		s := next[row.ID]
		name := strings.Trim(row.Folder, "/ ")
		if !s.Organized && name != "" && !slices.Contains(s.Folders, name) && len(s.Folders) < 256 {
			s.Folders = append(slices.Clone(s.Folders), name)
		}
		if s.Media == "" || s.Media == "file" {
			s.Media = row.Media
		}
		if plausible(row.Captured) && s.Captured == 0 {
			s.Captured = row.Captured
		}
		if plausible(row.Modified) && s.Modified == 0 {
			s.Modified = row.Modified
		}
		if p := coarse(row.GPS); p != nil && s.GPS == nil {
			s.GPS = p
		}
		next[row.ID] = s
	}
	if d.saveCatalog(next) != nil {
		bad(w, 500)
		return
	}
	c.Sources = next
	send(w, map[string]int{"stored": len(in)})
}

type listedCatalog struct {
	Items         []Listed
	Pending       int
	Trash         []trashRow
	Excluded      []string
	RetentionDays int
	VideoPosters  bool
}

func (d *Drive) catalogList(w http.ResponseWriter, items []Item) {
	data, err := d.makeCatalog(items)
	if err != nil {
		bad(w, 500)
		return
	}
	send(w, data)
}

func (d *Drive) makeCatalog(items []Item) (listedCatalog, error) {
	trash, excluded, err := d.trashList()
	if err != nil {
		return listedCatalog{}, err
	}
	c := &d.catalog
	c.Lock()
	if err := d.loadCatalog(); err != nil {
		c.Unlock()
		return listedCatalog{}, err
	}
	for i := range trash {
		trash[i].Source = c.Sources[trash[i].ID]
	}
	rows := make([]Listed, 0, len(items))
	work := []Item{}
	for _, x := range items {
		tags, ok := c.Found[x.ID]
		if !ok {
			work = append(work, x)
			if v := fromName(x.Name); v != 0 {
				tags.Taken = v
				tags.Origin = "filename"
			}
		}
		rows = append(rows, Listed{x, c.Sources[x.ID], tags})
	}
	if len(work) > 0 && !c.active {
		c.active = true
		go func() {
			for i, x := range work {
				found := probe(pool.Path(filepath.Join(d.root, "Archive", x.ID+".data")), x.Name)
				c.Lock()
				if !missing(pool.Path(filepath.Join(d.root, "Archive", x.ID+".data"))) {
					c.Found[x.ID] = found
				}
				if (i+1)%512 == 0 || i+1 == len(work) {
					if e := d.saveCatalog(c.Sources); e != nil {
						fmt.Println("Unable to cache media metadata:", e)
					}
				}
				c.Unlock()
			}
			c.Lock()
			c.active = false
			c.Unlock()
			d.pages.dirty.Add(1)
		}()
	}
	c.Unlock()
	return listedCatalog{rows, len(work), trash, excluded, 30, d.encoder() != ""}, nil
}
