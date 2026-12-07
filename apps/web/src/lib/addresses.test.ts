import { describe, expect, it } from 'vitest'
import { addressLine } from './addresses'

const eth = { interface: 'eth0', address: '192.168.1.5' }
const wifi = { interface: 'wlan0', address: '192.168.1.9' }

describe('addressLine', () => {
  it('shows a single address without its interface', () => {
    expect(addressLine([eth], 'pi5')).toBe('192.168.1.5')
  })

  it('names the interface of each when there are several, in the order given', () => {
    expect(addressLine([wifi, eth], 'pi5')).toBe('wlan0 192.168.1.9 · eth0 192.168.1.5')
  })

  it('does not repeat the address the host was added by', () => {
    expect(addressLine([eth], '192.168.1.5')).toBe('')
  })

  it('still lists every address when the host was added by one of several', () => {
    expect(addressLine([eth, wifi], '192.168.1.5')).toBe('eth0 192.168.1.5 · wlan0 192.168.1.9')
  })

  it('says nothing for a host that has not been probed or an older server', () => {
    expect(addressLine([], 'pi5')).toBe('')
    expect(addressLine(undefined, 'pi5')).toBe('')
  })
})
