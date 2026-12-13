import { act } from 'react'
import { createRoot, type Root } from 'react-dom/client'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { SyncConflict, SyncStatus } from '../types'
import { ConflictCard, SyncCard } from './sync'

;(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true

const idle: SyncStatus = { peer: '', peerName: '', lastSyncAt: null, lastError: '', conflicts: [] }

const conflict: SyncConflict = {
  kind: 'host',
  key: 'abc',
  label: 'tower',
  mine: { Name: 'tower', Address: '10.0.0.1' },
  theirs: { Name: 'tower', Address: '10.0.0.2' },
}

describe('syncing with another HostMan', () => {
  let host: HTMLDivElement
  let root: Root

  beforeEach(() => {
    host = document.createElement('div')
    document.body.appendChild(host)
    root = createRoot(host)
  })

  afterEach(() => {
    act(() => root.unmount())
    host.remove()
  })

  const render = (status: SyncStatus) =>
    act(() => {
      root.render(
        <MemoryRouter>
          <SyncCard status={status} onChange={() => {}} />
        </MemoryRouter>,
      )
    })

  const buttons = () => Array.from(host.querySelectorAll('button')).map((b) => b.textContent)

  it('asks for the other one’s address until it has one', () => {
    render(idle)
    expect(host.querySelectorAll('input')).toHaveLength(2)
    expect(buttons()).toEqual(['Sync with it'])
    // Nothing to send until an address is typed.
    expect(host.querySelector('button')!.disabled).toBe(true)
    // What pairing gives the other one is said before it is given.
    expect(host.textContent).toContain('run commands on these hosts')
  })

  it('shows who it syncs with, and why it could not just now', () => {
    render({
      ...idle,
      peer: 'http://nakedpi.local:8899',
      peerName: 'nakedpi',
      lastSyncAt: new Date().toISOString(),
      lastError: 'could not reach the HostMan at http://nakedpi.local:8899: connection refused',
    })
    expect(host.textContent).toContain('nakedpi')
    expect(host.textContent).toContain('connection refused')
    expect(buttons()).toEqual(['Stop syncing', 'Sync now'])
    expect(host.querySelectorAll('input')).toHaveLength(0)
  })

  // The side that was not given an address is synced all the same: offering
  // it the form would invite pairing the pair a second time.
  it('says who calls it, on the side that calls nobody', () => {
    render({ ...idle, peerName: 'phone', lastSyncAt: new Date().toISOString() })
    expect(host.textContent).toContain('Last synced with phone')
    expect(host.textContent).toContain('It calls this one')
    expect(buttons()).toEqual([])
  })

  it('puts a conflict in front of the pairing', () => {
    render({ ...idle, peer: 'http://pi:8899', peerName: 'pi', conflicts: [conflict] })
    expect(host.textContent).toContain('Which one is right?')
    expect(host.textContent).toContain('Host tower')
    expect(host.textContent!.indexOf('Host tower')).toBeLessThan(host.textContent!.indexOf('Sync now'))
  })
})

describe('a conflict', () => {
  let host: HTMLDivElement
  let root: Root

  beforeEach(() => {
    host = document.createElement('div')
    document.body.appendChild(host)
    root = createRoot(host)
  })

  afterEach(() => {
    act(() => root.unmount())
    host.remove()
  })

  const render = (c: SyncConflict, onKeep = vi.fn()) => {
    act(() => {
      root.render(<ConflictCard conflict={c} other="pi" busy={false} onKeep={onKeep} />)
    })
    return onKeep
  }

  const button = (label: string) =>
    Array.from(host.querySelectorAll('button')).find((b) => b.textContent === label)!

  it('shows both copies of what differs, and only that', () => {
    render(conflict)
    expect(host.textContent).toContain('Here: 10.0.0.1')
    expect(host.textContent).toContain('pi: 10.0.0.2')
    expect(host.textContent).not.toContain('Name')
  })

  it('keeps whichever copy is chosen', () => {
    const onKeep = render(conflict)
    act(() => button("Keep pi's").click())
    act(() => button("Keep this one's").click())
    expect(onKeep.mock.calls).toEqual([['theirs'], ['mine']])
  })

  it('calls a deletion a deletion', () => {
    const onKeep = render({ ...conflict, theirs: null })
    expect(host.textContent).toContain('deleted on pi')
    act(() => button('Delete it').click())
    expect(onKeep).toHaveBeenCalledWith('theirs')

    render({ ...conflict, mine: null })
    expect(host.textContent).toContain('Deleted here')
    expect(button('Keep it deleted')).toBeTruthy()
    expect(button("Keep pi's")).toBeTruthy()
  })
})
