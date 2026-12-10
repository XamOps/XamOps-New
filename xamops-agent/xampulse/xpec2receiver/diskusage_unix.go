//go:build unix

package xpec2receiver

import "syscall"

// lstatEntry reads one directory entry without following a symbolic link.
func lstatEntry(path string) (fileStat, bool) {
	var st syscall.Stat_t
	if err := syscall.Lstat(path, &st); err != nil {
		return fileStat{}, false
	}
	return fileStat{
		dev:   uint64(st.Dev), // the fields' types differ per platform
		ino:   uint64(st.Ino),
		nlink: uint64(st.Nlink),
		bytes: float64(st.Blocks) * 512,
		dir:   st.Mode&syscall.S_IFMT == syscall.S_IFDIR,
	}, true
}
