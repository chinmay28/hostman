import type { HostAddress } from '../types'

/** What a host's page says about where the host is, or '' where there is
 *  nothing to add.
 *
 *  One address stands alone — unless it is the address the host was added by,
 *  which the line above it already shows. Several are each named by the
 *  interface holding them, because then which one is the question; they keep
 *  the server's order, which leads with the default route's.
 *
 *  `addresses` is undefined from a server older than the page. */
export function addressLine(addresses: HostAddress[] | undefined, addedBy: string): string {
  const list = addresses ?? []
  if (list.length === 0) return ''
  if (list.length === 1) return list[0].address === addedBy ? '' : list[0].address
  return list.map((a) => `${a.interface} ${a.address}`).join(' · ')
}
