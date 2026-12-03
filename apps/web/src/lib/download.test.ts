import { afterEach, describe, expect, it, vi } from 'vitest'
import { canDownload, downloadName, downloadUrl, save } from './download'

describe('downloadUrl', () => {
  it('carries the path whole, whatever is in it', () => {
    expect(downloadUrl(3, '/home/pi/trip photos/a&b #1?.jpg')).toBe(
      '/api/hosts/3/files/download?path=%2Fhome%2Fpi%2Ftrip%20photos%2Fa%26b%20%231%3F.jpg',
    )
  })
})

describe('canDownload', () => {
  it('offers files, folders and links to either', () => {
    expect(canDownload({ type: 'file' })).toBe(true)
    expect(canDownload({ type: 'dir' })).toBe(true)
    expect(canDownload({ type: 'link', linkType: 'file' })).toBe(true)
    expect(canDownload({ type: 'link', linkType: 'dir' })).toBe(true)
  })

  it('does not offer what has no bytes to send', () => {
    expect(canDownload({ type: 'other' })).toBe(false)
    expect(canDownload({ type: 'link', linkType: 'broken' })).toBe(false)
    expect(canDownload({ type: 'link', linkType: 'other' })).toBe(false)
    expect(canDownload({ type: 'link' })).toBe(false)
  })
})

describe('downloadName', () => {
  it('keeps a file under its own name and a folder as a tar of it', () => {
    expect(downloadName({ name: 'notes.txt', type: 'file' })).toBe('notes.txt')
    expect(downloadName({ name: 'photos', type: 'dir' })).toBe('photos.tar')
    expect(downloadName({ name: 'current', type: 'link', linkType: 'dir' })).toBe('current.tar')
    expect(downloadName({ name: 'resolv.conf', type: 'link', linkType: 'file' })).toBe('resolv.conf')
  })
})

describe('save', () => {
  afterEach(() => vi.restoreAllMocks())

  it('clicks a download anchor at the address and leaves nothing behind', () => {
    const clicked: { href: string; download: string }[] = []
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      clicked.push({ href: this.getAttribute('href') ?? '', download: this.download })
    })

    save('/api/hosts/1/files/download?path=%2Fetc%2Fhosts', 'hosts')

    expect(clicked).toEqual([{ href: '/api/hosts/1/files/download?path=%2Fetc%2Fhosts', download: 'hosts' }])
    expect(document.querySelector('a[download]')).toBeNull()
  })
})
