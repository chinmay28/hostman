import type { SyncConflict } from '../types'

/** One field of a conflict, as each HostMan has it. */
export interface ConflictRow {
  field: string
  mine: string
  theirs: string
}

/** The fields the two copies disagree about, in a stable order. Where one side
 *  deleted the record there is nothing to compare, and the list is empty: the
 *  disagreement is that it exists at all. */
export function differingFields(conflict: SyncConflict): ConflictRow[] {
  const { mine, theirs } = conflict
  if (!mine || !theirs) return []
  const fields = Array.from(new Set([...Object.keys(mine), ...Object.keys(theirs)])).sort()
  return fields
    .map((field) => ({ field, mine: mine[field] ?? '', theirs: theirs[field] ?? '' }))
    .filter((row) => row.mine !== row.theirs)
}

const KINDS: Record<SyncConflict['kind'], string> = {
  host: 'Host',
  app: 'App',
  installation: 'Installation',
}

/** What a conflict is about, in a line: "Host tower". */
export function conflictTitle(conflict: SyncConflict): string {
  return `${KINDS[conflict.kind] ?? conflict.kind} ${conflict.label}`.trim()
}

/** What the other HostMan is called on screen. */
export function peerLabel(peerName: string): string {
  return peerName.trim() || 'the other HostMan'
}
