import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api } from '../api'
import { ago } from '../lib/format'
import { conflictTitle, differingFields, peerLabel } from '../lib/sync'
import type { SyncConflict, SyncStatus } from '../types'
import { Banner, Card, Field, Sheet, useLoader } from './ui'

/**
 * SyncCard is where one HostMan is pointed at another, and where it says how
 * that is going. Either of the two is given the other's address; the one that
 * was not shows who has been calling it.
 */
export function SyncCard({ status, onChange }: { status: SyncStatus; onChange: (s: SyncStatus) => void }) {
  const [address, setAddress] = useState('')
  const [pin, setPin] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [confirmStop, setConfirmStop] = useState(false)

  const run = async (action: () => Promise<SyncStatus>) => {
    setBusy(true)
    setError(null)
    try {
      onChange(await action())
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(false)
    }
  }

  const other = peerLabel(status.peerName)
  const last = status.lastSyncAt ? `Last synced with ${other} ${ago(status.lastSyncAt)}.` : null

  return (
    <>
      {status.conflicts.map((conflict) => (
        <ConflictCard
          key={`${conflict.kind} ${conflict.key}`}
          conflict={conflict}
          other={other}
          busy={busy}
          onKeep={(keep) => run(() => api.syncResolve(conflict, keep))}
        />
      ))}

      <Card>
        {error && <Banner tone="bad">{error}</Banner>}

        {status.peer ? (
          <>
            <div className="title">{other}</div>
            <div className="sub mono">{status.peer}</div>
            <p className="sub">
              {last ?? 'Not synced yet.'} Hosts, apps and what is installed where are kept the same on
              both. Each carries on by itself while the other is off, and they catch up when it is
              back.
            </p>
            {status.lastError && <Banner tone="warn">{status.lastError}</Banner>}
            <div className="actions">
              <button className="secondary" onClick={() => setConfirmStop(true)} disabled={busy}>
                Stop syncing
              </button>
              <button className="primary" onClick={() => run(api.syncNow)} disabled={busy}>
                {busy ? 'Syncing…' : 'Sync now'}
              </button>
            </div>
          </>
        ) : (
          <>
            <p className="sub" style={{ marginTop: 0 }}>
              {last
                ? `${last} It calls this one, so there is nothing to set here.`
                : 'Keep this HostMan and another holding the same hosts, apps and installations. Each works by itself while the other is off, and they catch up when it is back. Set it on either one.'}
            </p>
            {!last && (
              <>
                <p className="sub">
                  Each HostMan has its own SSH key, so each adds the other's to the hosts it can
                  already reach. Anyone who can use the other HostMan can then run commands on these
                  hosts.
                </p>
                <Field label="The other HostMan's address" help="A name or an IP address; the port is 8899 unless you give one.">
                  <input
                    value={address}
                    onChange={(e) => setAddress(e.target.value)}
                    placeholder="nakedpi.local"
                    autoCapitalize="none"
                    autoCorrect="off"
                  />
                </Field>
                <Field label="Its PIN" help="Leave empty if it has none.">
                  <input
                    type="password"
                    inputMode="numeric"
                    autoComplete="off"
                    value={pin}
                    onChange={(e) => setPin(e.target.value)}
                  />
                </Field>
                <div className="actions">
                  <button
                    className="primary"
                    onClick={() => run(() => api.syncPair(address.trim(), pin))}
                    disabled={busy || address.trim() === ''}
                  >
                    {busy ? 'Syncing…' : 'Sync with it'}
                  </button>
                </div>
              </>
            )}
          </>
        )}
      </Card>

      {confirmStop && (
        <Sheet
          title="Stop syncing?"
          subtitle={`Both keep everything they hold now; changes made from here on stay where they are made. ${other} keeps the access it was given to these hosts.`}
          onClose={() => setConfirmStop(false)}
        >
          <div className="actions">
            <button className="secondary" onClick={() => setConfirmStop(false)}>
              Cancel
            </button>
            <button
              className="danger"
              onClick={() => {
                setConfirmStop(false)
                void run(api.syncUnpair)
              }}
            >
              Stop syncing
            </button>
          </div>
        </Sheet>
      )}
    </>
  )
}

/**
 * ConflictCard is the question a conflict asks: this was changed on both
 * HostMans while they were apart — which one is right?
 */
export function ConflictCard({
  conflict,
  other,
  busy,
  onKeep,
}: {
  conflict: SyncConflict
  other: string
  busy: boolean
  onKeep: (keep: 'mine' | 'theirs') => void
}) {
  const rows = differingFields(conflict)
  const what = !conflict.mine
    ? `Deleted here, and changed on ${other} before the two were next in touch.`
    : !conflict.theirs
      ? `Changed here, and deleted on ${other} before the two were next in touch.`
      : `Changed here and on ${other} before the two were next in touch.`

  return (
    <Card>
      <Banner tone="warn">Which one is right?</Banner>
      <div className="title">{conflictTitle(conflict)}</div>
      <p className="sub">{what} Nothing has been overwritten.</p>
      {rows.map((row) => (
        <div key={row.field} className="sub" style={{ marginTop: 8 }}>
          <div>{row.field}</div>
          <div className="mono">Here: {row.mine || '(empty)'}</div>
          <div className="mono">
            {other}: {row.theirs || '(empty)'}
          </div>
        </div>
      ))}
      <div className="actions">
        <button className="secondary" onClick={() => onKeep('theirs')} disabled={busy}>
          {conflict.theirs ? `Keep ${other}'s` : 'Delete it'}
        </button>
        <button className="primary" onClick={() => onKeep('mine')} disabled={busy}>
          {conflict.mine ? "Keep this one's" : 'Keep it deleted'}
        </button>
      </div>
    </Card>
  )
}

/**
 * SyncPrompt sits at the top of the other tabs while a conflict is waiting,
 * because the question is asked of whoever opens HostMan next, not of whoever
 * happens to look in Settings. It shows nothing otherwise — including where
 * the status cannot be read at all.
 */
export function SyncPrompt() {
  const { data } = useLoader(() => api.sync(), [], 15000)
  const count = data?.conflicts.length ?? 0
  if (count === 0) return null
  return (
    <Link to="/settings" style={{ textDecoration: 'none' }}>
      <Banner tone="warn">
        {count === 1 ? 'A change was' : `${count} changes were`} made here and on{' '}
        {peerLabel(data?.peerName ?? '')} while they were apart. Choose which to keep ›
      </Banner>
    </Link>
  )
}
