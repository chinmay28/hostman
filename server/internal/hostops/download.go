package hostops

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/chinmay28/hostman/server/internal/sshx"
	"github.com/chinmay28/hostman/server/internal/store"
)

// A download is the upload turned round: a file on the host going to the
// phone, or the laptop. Like an upload it is streamed — host to HostMan to the
// browser — and never held, so a backup of gigabytes costs HostMan a buffer.
// A folder comes as one tar archive of it, made by the host's own tar as it is
// sent and never written to the host's disk; tar because every host has it,
// and uncompressed because what fills a folder worth downloading is photos and
// video, which a Pi would spend its whole CPU failing to shrink.
//
// The bytes are raw: an SSH channel is binary-safe, so nothing is encoded on
// the way. The one thing sent ahead of them is a line saying what is coming and
// how much, which is what lets the browser be told a length and show progress.

// Download is a file, or a folder as an archive, on its way off a host. It is
// an io.ReadCloser of the bytes to save; the caller must Close it, and Close is
// where a transfer that did not arrive whole is reported.
type Download struct {
	// Name is what to save it as: the file's own name, or the folder's with
	// ".tar" after it.
	Name string
	// Size is how many bytes Read will deliver, or -1 for an archive, whose
	// length is only known once it has been made.
	Size int64
	// Archive means a folder was asked for and what comes is a tar of it.
	Archive bool
	// ModifiedAt is the file's own time, zero where the host did not say.
	ModifiedAt time.Time

	body io.Reader
	// wait blocks until the far end has exited and returns its status and the
	// last thing it said on stderr.
	wait func() (int, string)
	// stop ends the far end and frees the connection. Safe to call twice.
	stop func()

	read int64
	eof  bool
	once sync.Once
	err  error
}

// Read delivers the next bytes of the file or archive.
func (d *Download) Read(p []byte) (int, error) {
	n, err := d.body.Read(p)
	d.read += int64(n)
	if err == io.EOF {
		d.eof = true
	}
	return n, err
}

// Close ends the transfer and frees the connection. It returns nil only when
// everything was read and the host reported sending all of it: a file that
// stopped short, an archive tar gave up on, or a caller that left early all
// come back as an error, so the caller can keep a partial file from passing as
// a whole one. Safe to call more than once; later calls repeat the answer.
func (d *Download) Close() error {
	d.once.Do(func() {
		defer d.stop()
		if !d.eof {
			d.err = errors.New("the download was closed before it finished")
			return
		}
		code, stderr := d.wait()
		switch {
		case d.Size >= 0 && d.read != d.Size:
			d.err = fmt.Errorf("the download stopped at %d of %d bytes", d.read, d.Size)
		case code != 0:
			d.err = failure(&sshx.Result{Stderr: stderr, ExitCode: code}, "the download did not finish")
		}
	})
	return d.err
}

// downloadMark starts the line the script sends ahead of the bytes.
const downloadMark = "@@download"

// downloadScript says what is coming on one line — kind, size, modification
// time — and then sends it. Symlinks are followed, as reading and saving
// follow them. A file is sent as exactly the bytes it had when it was
// measured, so one being appended to (a log) still matches the length the
// browser was promised. A folder is archived under its own name, so unpacking
// gives back one folder rather than its contents loose; GNU tar's exit 1 means
// only that a file changed while it was being read, which on a live machine is
// ordinary and not a failed download.
const downloadScript = `set -u
p=$1
if [ -L "$p" ]; then r=$(readlink -f -- "$p" 2>/dev/null || printf ''); [ -n "$r" ] && p=$r; fi
[ -e "$p" ] || { printf 'no such file: %s\n' "$p" >&2; exit 2; }
[ -r "$p" ] || { printf 'permission denied: %s\n' "$p" >&2; exit 5; }
mtime=$(stat -c %Y -- "$p" 2>/dev/null || echo 0)
if [ -d "$p" ]; then
  command -v tar >/dev/null 2>&1 || { printf 'tar is not installed on the host, so a folder cannot be downloaded\n' >&2; exit 6; }
  printf '@@download\tdir\t-1\t%s\n' "$mtime"
  tar -C "$(dirname -- "$p")" -cf - -- "$(basename -- "$p")"
  rc=$?
  if [ "$rc" -eq 1 ] && tar --version 2>/dev/null | grep -q 'GNU tar'; then rc=0; fi
  exit "$rc"
fi
[ -f "$p" ] || { printf '%s is not a regular file\n' "$p" >&2; exit 4; }
size=$(stat -c %s -- "$p") || { printf 'could not measure %s\n' "$p" >&2; exit 7; }
printf '@@download\tfile\t%s\t%s\n' "$size" "$mtime"
exec head -c "$size" -- "$p"
`

// Download opens filePath on the host for reading: a regular file as its own
// bytes, a folder as a tar archive of it. It returns once the host has said
// what is coming, so a path that does not exist or cannot be read is an error
// here, before the caller has promised anyone a file. Cancelling ctx ends the
// transfer; the caller must Close the result either way.
func (s *Service) Download(ctx context.Context, h *store.Host, filePath string) (*Download, error) {
	clean, err := CleanPath(filePath)
	if err != nil {
		return nil, err
	}
	client, err := s.conn.Connect(ctx, h)
	if err != nil {
		return nil, err
	}
	proc, err := client.Start(elevate(downloadScript, clean))
	if err != nil {
		client.Close()
		return nil, err
	}
	end := func() {
		proc.Close()
		client.Close()
	}
	// Closing the session is what unblocks a Read, or a wait, that the far end
	// has stopped answering.
	cancel := context.AfterFunc(ctx, end)
	stop := func() {
		cancel()
		end()
	}

	body := bufio.NewReaderSize(proc, 64<<10)
	line, err := body.ReadSlice('\n')
	if err != nil {
		// Nothing useful came: the script refused and said why on stderr, or
		// the connection went.
		defer stop()
		if ctx.Err() != nil {
			return nil, ctx.Err()
		}
		if errors.Is(err, io.EOF) {
			return nil, failure(&sshx.Result{Stderr: proc.Stderr(), ExitCode: proc.Status()}, "could not read "+clean)
		}
		return nil, fmt.Errorf("could not read %s: %w", clean, err)
	}
	d, err := parseDownloadHeader(string(line), clean)
	if err != nil {
		stop()
		return nil, err
	}
	d.body = body
	d.wait = func() (int, string) { return proc.Status(), proc.Stderr() }
	d.stop = stop
	return d, nil
}

// parseDownloadHeader reads the line the script sends ahead of the bytes and
// names the download after the path that was asked for — a link keeps the name
// it was tapped under, not the name of what it points at.
func parseDownloadHeader(line, asked string) (*Download, error) {
	bad := fmt.Errorf("the host returned something that is not a download")
	parts := strings.Split(strings.TrimRight(line, "\r\n"), "\t")
	if len(parts) != 4 || parts[0] != downloadMark {
		return nil, bad
	}
	d := &Download{Name: path.Base(asked)}
	if d.Name == "/" || d.Name == "." {
		d.Name = "root"
	}
	switch parts[1] {
	case "file":
		size, err := strconv.ParseInt(parts[2], 10, 64)
		if err != nil || size < 0 {
			return nil, bad
		}
		d.Size = size
	case "dir":
		d.Size = -1
		d.Archive = true
		d.Name += ".tar"
	default:
		return nil, bad
	}
	if secs, err := strconv.ParseInt(parts[3], 10, 64); err == nil && secs > 0 {
		d.ModifiedAt = time.Unix(secs, 0).UTC()
	}
	return d, nil
}
