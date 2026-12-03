import type { DirEntry } from '../types'

/**
 * Saving something from a host onto this device.
 *
 * The server sends a file as an attachment, so all the page has to do is
 * point the browser at it: the browser's own download takes over, with its
 * own progress, and nothing is held in the page — a file bigger than the
 * phone's memory downloads as well as a small one. An anchor that is clicked,
 * rather than a navigation, is also what the Android app listens for
 * (hostman-bridge.js), which has no downloads of its own to fall back on.
 */

/** Where a path on a host is downloaded from. A folder arrives as a tar. */
export function downloadUrl(hostId: number, path: string): string {
  return `/api/hosts/${hostId}/files/download?path=${encodeURIComponent(path)}`
}

/**
 * What the server can send: a file, a folder, or a link to either. Devices,
 * sockets and links that lead nowhere have no bytes worth the name.
 */
export function canDownload(entry: Pick<DirEntry, 'type' | 'linkType'>): boolean {
  const kind = entry.type === 'link' ? entry.linkType : entry.type
  return kind === 'file' || kind === 'dir'
}

/** The name it lands under: its own, or the folder's with `.tar` after it. */
export function downloadName(entry: Pick<DirEntry, 'name' | 'type' | 'linkType'>): string {
  const kind = entry.type === 'link' ? entry.linkType : entry.type
  return kind === 'dir' ? `${entry.name}.tar` : entry.name
}

/** Starts the browser downloading `url`, to be saved as `name`. */
export function save(url: string, name: string): void {
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.rel = 'noopener'
  a.style.display = 'none'
  document.body.appendChild(a)
  a.click()
  a.remove()
}
