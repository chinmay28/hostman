import { describe, expect, it } from 'vitest'
import type { SyncConflict } from '../types'
import { conflictTitle, differingFields, peerLabel } from './sync'

const conflict: SyncConflict = {
  kind: 'host',
  key: 'abc',
  label: 'tower',
  mine: { Name: 'tower', Address: '10.0.0.1', Port: '22' },
  theirs: { Name: 'tower', Address: '10.0.0.2', Port: '22' },
}

describe('a sync conflict', () => {
  it('lists only the fields the two copies disagree about', () => {
    expect(differingFields(conflict)).toEqual([{ field: 'Address', mine: '10.0.0.1', theirs: '10.0.0.2' }])
  })

  it('counts a field only one side has', () => {
    const rows = differingFields({ ...conflict, theirs: { ...conflict.theirs!, User: 'root' } })
    expect(rows.map((r) => r.field)).toEqual(['Address', 'User'])
    expect(rows[1]).toEqual({ field: 'User', mine: '', theirs: 'root' })
  })

  it('has nothing to compare where one side deleted the record', () => {
    expect(differingFields({ ...conflict, theirs: null })).toEqual([])
    expect(differingFields({ ...conflict, mine: null })).toEqual([])
  })

  it('is titled by what it is and its name', () => {
    expect(conflictTitle(conflict)).toBe('Host tower')
    expect(conflictTitle({ ...conflict, kind: 'installation', label: 'pihole on tower' })).toBe(
      'Installation pihole on tower',
    )
  })

  it('names the other HostMan, or says so when it gave no name', () => {
    expect(peerLabel('nakedpi')).toBe('nakedpi')
    expect(peerLabel('  ')).toBe('the other HostMan')
  })
})
