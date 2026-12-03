package hostops

import (
	"archive/tar"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

// download runs the download script the way the SSH path would and splits
// what came back into the header line and the bytes after it.
func download(t *testing.T, target string) (*Download, string, int) {
	t.Helper()
	out, code := runScript(t, asUser(downloadScript, target), "")
	if code != 0 {
		return nil, "", code
	}
	line, body, ok := strings.Cut(out, "\n")
	if !ok {
		t.Fatalf("no header line in %q", out)
	}
	d, err := parseDownloadHeader(line+"\n", target)
	if err != nil {
		t.Fatalf("header %q: %v", line, err)
	}
	return d, body, 0
}

// What comes after the header is the file and nothing else: every byte value,
// NULs included, and no newline added at the end.
func TestDownloadScriptSendsEveryByte(t *testing.T) {
	var all strings.Builder
	for i := 0; i < 256; i++ {
		all.WriteByte(byte(i))
	}
	want := strings.Repeat(all.String(), 40)
	target := filepath.Join(t.TempDir(), "all bytes.bin")
	if err := os.WriteFile(target, []byte(want), 0o644); err != nil {
		t.Fatal(err)
	}
	stamp := time.Unix(1_700_000_000, 0)
	if err := os.Chtimes(target, stamp, stamp); err != nil {
		t.Fatal(err)
	}

	d, body, code := download(t, target)
	if code != 0 {
		t.Fatalf("exit %d", code)
	}
	if body != want {
		t.Errorf("got %d bytes, want the file's %d unchanged", len(body), len(want))
	}
	if d.Archive || d.Size != int64(len(want)) || d.Name != "all bytes.bin" {
		t.Errorf("download = %+v, want a file of %d bytes under its own name", d, len(want))
	}
	if !d.ModifiedAt.Equal(stamp) {
		t.Errorf("modified = %v, want the file's own %v", d.ModifiedAt, stamp)
	}
}

func TestDownloadScriptSendsAnEmptyFile(t *testing.T) {
	target := filepath.Join(t.TempDir(), "empty")
	if err := os.WriteFile(target, nil, 0o644); err != nil {
		t.Fatal(err)
	}
	d, body, code := download(t, target)
	if code != 0 || body != "" || d.Size != 0 {
		t.Errorf("exit %d, %d bytes, size %d; want an empty file sent as one", code, len(body), d.Size)
	}
}

// A link is followed to what it points at, and keeps the name it was asked
// for by.
func TestDownloadScriptFollowsSymlinks(t *testing.T) {
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "real.conf"), []byte("real"), 0o644); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(dir, "link.conf")
	if err := os.Symlink("real.conf", link); err != nil {
		t.Fatal(err)
	}
	d, body, code := download(t, link)
	if code != 0 {
		t.Fatalf("exit %d", code)
	}
	if body != "real" || d.Size != 4 || d.Name != "link.conf" {
		t.Errorf("got %q as %+v, want the target's bytes under the link's name", body, d)
	}
}

// A folder comes as a tar that unpacks to the folder itself, with what is
// inside it at the paths it had.
func TestDownloadScriptArchivesAFolder(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "trip photos")
	if err := os.MkdirAll(filepath.Join(dir, "day1"), 0o755); err != nil {
		t.Fatal(err)
	}
	files := map[string]string{
		"trip photos/notes.txt":      "packed\n",
		"trip photos/day1/photo.bin": "\x00\x01\xff binary",
	}
	for name, content := range files {
		if err := os.WriteFile(filepath.Join(filepath.Dir(dir), name), []byte(content), 0o644); err != nil {
			t.Fatal(err)
		}
	}

	d, body, code := download(t, dir)
	if code != 0 {
		t.Fatalf("exit %d", code)
	}
	if !d.Archive || d.Size != -1 || d.Name != "trip photos.tar" {
		t.Errorf("download = %+v, want an archive of unknown length named after the folder", d)
	}
	got := map[string]string{}
	for tr := tar.NewReader(strings.NewReader(body)); ; {
		hdr, err := tr.Next()
		if errors.Is(err, io.EOF) {
			break
		}
		if err != nil {
			t.Fatalf("reading the archive: %v", err)
		}
		if hdr.Typeflag != tar.TypeReg {
			continue
		}
		content, err := io.ReadAll(tr)
		if err != nil {
			t.Fatal(err)
		}
		got[hdr.Name] = string(content)
	}
	if len(got) != len(files) {
		t.Fatalf("archive holds %v, want %d files", got, len(files))
	}
	for name, content := range files {
		if got[name] != content {
			t.Errorf("%s = %q, want %q", name, got[name], content)
		}
	}
}

// A refusal comes before the header, so the caller learns of it before it has
// promised anyone a file.
func TestDownloadScriptRefusesWhatItCannotSend(t *testing.T) {
	dir := t.TempDir()
	if _, _, code := download(t, filepath.Join(dir, "missing")); code != 2 {
		t.Errorf("a missing file exited %d, want 2", code)
	}
	if err := os.Symlink("nowhere", filepath.Join(dir, "broken")); err != nil {
		t.Fatal(err)
	}
	if _, _, code := download(t, filepath.Join(dir, "broken")); code != 2 {
		t.Errorf("a broken link exited %d, want 2", code)
	}
	if _, _, code := download(t, "/dev/null"); code != 4 {
		t.Errorf("a device exited %d, want 4: it is not a regular file", code)
	}
	if os.Getuid() != 0 {
		secret := filepath.Join(dir, "secret")
		if err := os.WriteFile(secret, []byte("x"), 0o000); err != nil {
			t.Fatal(err)
		}
		if _, _, code := download(t, secret); code != 5 {
			t.Errorf("an unreadable file exited %d, want 5", code)
		}
	}
}

func TestParseDownloadHeader(t *testing.T) {
	d, err := parseDownloadHeader("@@download\tfile\t42\t1700000000\n", "/etc/hostname")
	if err != nil {
		t.Fatal(err)
	}
	if d.Name != "hostname" || d.Size != 42 || d.Archive || d.ModifiedAt.Unix() != 1_700_000_000 {
		t.Errorf("file = %+v", d)
	}

	d, err = parseDownloadHeader("@@download\tdir\t-1\t0\n", "/")
	if err != nil {
		t.Fatal(err)
	}
	if d.Name != "root.tar" || d.Size != -1 || !d.Archive || !d.ModifiedAt.IsZero() {
		t.Errorf("the root folder = %+v, want root.tar with no length and no time", d)
	}

	for _, line := range []string{
		"",
		"Last login: Tue Dec  1\n",
		"@@download\tfile\t42\n",
		"@@download\tfile\tmany\t0\n",
		"@@download\tfile\t-3\t0\n",
		"@@download\tsocket\t0\t0\n",
	} {
		if _, err := parseDownloadHeader(line, "/etc/hostname"); err == nil {
			t.Errorf("header %q was accepted, want it refused", line)
		}
	}
}

// fakeDownload is a Download over bytes held here, ending with the given exit
// status, so Close's verdict can be checked without a host.
func fakeDownload(body string, size int64, code int, stderr string) (*Download, *int) {
	stops := 0
	return &Download{
		Size: size,
		body: strings.NewReader(body),
		wait: func() (int, string) { return code, stderr },
		stop: func() { stops++ },
	}, &stops
}

func TestDownloadCloseReportsWhetherItAllArrived(t *testing.T) {
	t.Run("a whole file", func(t *testing.T) {
		d, stops := fakeDownload("hello", 5, 0, "")
		if got, err := io.ReadAll(d); err != nil || string(got) != "hello" {
			t.Fatalf("read %q, %v", got, err)
		}
		if err := d.Close(); err != nil {
			t.Errorf("Close = %v, want nil", err)
		}
		if err := d.Close(); err != nil || *stops != 1 {
			t.Errorf("second Close = %v after %d stops, want nil and the connection freed once", err, *stops)
		}
	})
	t.Run("a file that stopped short", func(t *testing.T) {
		d, _ := fakeDownload("hel", 5, 0, "")
		io.Copy(io.Discard, d)
		if err := d.Close(); err == nil || !strings.Contains(err.Error(), "3 of 5") {
			t.Errorf("Close = %v, want it to say where it stopped", err)
		}
	})
	t.Run("an archive tar gave up on", func(t *testing.T) {
		d, _ := fakeDownload("partial", -1, 2, "tar: ./secret: Cannot open: Permission denied\n")
		io.Copy(io.Discard, d)
		if err := d.Close(); err == nil || !strings.Contains(err.Error(), "Permission denied") {
			t.Errorf("Close = %v, want what tar said", err)
		}
	})
	t.Run("a caller that left early", func(t *testing.T) {
		d, stops := fakeDownload("hello", 5, 0, "")
		d.Read(make([]byte, 2))
		if err := d.Close(); err == nil {
			t.Error("Close = nil, want an error: not everything was read")
		}
		if *stops != 1 {
			t.Errorf("stopped %d times, want the far end ended", *stops)
		}
	})
}
