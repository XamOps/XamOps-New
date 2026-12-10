//go:build !unix

package xpec2receiver

// lstatEntry: folder sizes are measured on Linux only.
func lstatEntry(string) (fileStat, bool) { return fileStat{}, false }
