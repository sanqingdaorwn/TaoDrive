package pool

import (
	"os"
	"path/filepath"
	"testing"
)

func TestMemberNeverUsesOwnersPool(t *testing.T) {
	before, old, vol := root, routes, mounts
	defer func() { root, routes, mounts = before, old, vol }()
	dir := t.TempDir()
	root = filepath.Join(dir, "TaoVault")
	disk := filepath.Join(dir, "expansion")
	routes = map[string]string{"abc": disk}
	mounts = []Volume{{Root: disk}}
	for _, folder := range []string{"Archive", "Trash"} {
		member := filepath.Join(dir, "TaoUsers", "abc", folder)
		if err := os.MkdirAll(member, 0700); err != nil {
			t.Fatal(err)
		}
		if rows, e := Entries(member); e != nil || len(rows) != 0 {
			t.Fatal("member depends on offline expansion")
		}
		for _, obj := range []string{"abc.data", "abc.part"} {
			p := filepath.Join(member, obj)
			if Path(p) != p || Path(filepath.Join(root, folder, obj)) != filepath.Join(disk, folder, obj) {
				t.Fatal("wrong volume")
			}
		}
	}
}
