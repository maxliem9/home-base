import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import i18next from 'i18next'
import {
  avatarColor,
  clockTime,
  dayGroupLabel,
  dueLabel,
  dueTimeLabel,
  fmtClock,
  fmtDurationShort,
  formatDecimal,
  formatNumber,
  parseLocaleNumber,
  relTime,
  todayLabel,
  weekdayNumericDate,
  userMeta,
  usernameFromToken,
  weekKey,
  weekLabel,
} from './format'

// All relative-time helpers read "now". Pin it to a known instant so every
// branch is deterministic. 2026-06-15 is a Monday (matters for the week/day
// grouping helpers). The helpers use local-time getters, so the run must be
// TZ=UTC for the UTC inputs below to be reproducible — pinned globally in
// vitest.setup.ts (no longer reliant on the npm script's env, see issue #148).
const NOW = '2026-06-15T12:00:00Z'

beforeEach(() => {
  vi.useFakeTimers()
  vi.setSystemTime(new Date(NOW))
})

afterEach(() => {
  vi.useRealTimers()
})

describe('dueLabel', () => {
  it('returns null when no date is given', () => {
    expect(dueLabel(undefined)).toBeNull()
    expect(dueLabel('')).toBeNull()
  })

  it('labels today / tomorrow / yesterday', () => {
    expect(dueLabel('2026-06-15')).toEqual({ text: 'Heute', tone: 'today' })
    expect(dueLabel('2026-06-16')).toEqual({ text: 'Morgen', tone: 'soon' })
    expect(dueLabel('2026-06-14')).toEqual({ text: 'Gestern', tone: 'over' })
  })

  it('labels overdue by more than a day', () => {
    expect(dueLabel('2026-06-12')).toEqual({ text: '3 Tage überfällig', tone: 'over' })
  })

  it('labels upcoming days within the week as "soon"', () => {
    expect(dueLabel('2026-06-18')).toEqual({ text: 'In 3 Tagen', tone: 'soon' })
    // diff === 6 is still inside the < 7 window
    expect(dueLabel('2026-06-21')).toEqual({ text: 'In 6 Tagen', tone: 'soon' })
  })

  it('falls back to a calendar date at or beyond 7 days out', () => {
    // diff === 7 crosses the boundary into the "far" branch
    expect(dueLabel('2026-06-22')).toEqual({ text: '22. Juni', tone: 'far' })
    expect(dueLabel('2026-07-01')).toEqual({ text: '1. Juli', tone: 'far' })
  })
})

describe('dueTimeLabel', () => {
  it('returns null for absent/blank/malformed input', () => {
    expect(dueTimeLabel(undefined)).toBeNull()
    expect(dueTimeLabel('')).toBeNull()
    expect(dueTimeLabel('nope')).toBeNull()
  })

  it('normalizes HH:mm and HH:mm:ss to HH:mm', () => {
    expect(dueTimeLabel('14:30')).toBe('14:30')
    expect(dueTimeLabel('08:15:00')).toBe('08:15')
    // a single-digit hour gets zero-padded
    expect(dueTimeLabel('9:05')).toBe('09:05')
  })
})

describe('relTime', () => {
  it('handles the just-now and minute window', () => {
    expect(relTime('2026-06-15T12:00:00Z')).toBe('gerade eben')
    expect(relTime('2026-06-15T11:30:00Z')).toBe('vor 30 Min.')
  })

  it('handles hours, days and weeks', () => {
    expect(relTime('2026-06-15T10:00:00Z')).toBe('vor 2 Std.')
    expect(relTime('2026-06-14T12:00:00Z')).toBe('gestern')
    expect(relTime('2026-06-12T12:00:00Z')).toBe('vor 3 Tagen')
    expect(relTime('2026-06-01T12:00:00Z')).toBe('vor 2 Wo.')
  })
})

describe('fmtClock', () => {
  it('formats seconds as HH:MM:SS', () => {
    expect(fmtClock(0)).toBe('00:00:00')
    expect(fmtClock(5)).toBe('00:00:05')
    expect(fmtClock(65)).toBe('00:01:05')
    expect(fmtClock(3600)).toBe('01:00:00')
    expect(fmtClock(3661)).toBe('01:01:01')
  })

  it('clamps negatives to zero and floors fractions', () => {
    expect(fmtClock(-5)).toBe('00:00:00')
    expect(fmtClock(3.9)).toBe('00:00:03')
  })
})

describe('fmtDurationShort', () => {
  it('omits the hour part below an hour', () => {
    expect(fmtDurationShort(0)).toBe('0 Min')
    expect(fmtDurationShort(720)).toBe('12 Min')
  })

  it('includes hours and minutes at or above an hour', () => {
    expect(fmtDurationShort(3600)).toBe('1 Std 0 Min')
    expect(fmtDurationShort(7500)).toBe('2 Std 5 Min')
  })
})

describe('clockTime', () => {
  it('formats the wall-clock time as HH:MM', () => {
    expect(clockTime('2026-06-15T08:05:00Z')).toBe('08:05')
    expect(clockTime('2026-06-15T23:59:00Z')).toBe('23:59')
  })
})

describe('dayGroupLabel', () => {
  it('names the recent days relative to today', () => {
    expect(dayGroupLabel('2026-06-15T09:00:00Z')).toBe('Heute')
    expect(dayGroupLabel('2026-06-14T09:00:00Z')).toBe('Gestern')
    expect(dayGroupLabel('2026-06-13T09:00:00Z')).toBe('Vorgestern')
  })

  it('uses the weekday name within the last week', () => {
    // 2026-06-12 is the Friday before the pinned Monday
    expect(dayGroupLabel('2026-06-12T09:00:00Z')).toBe('Freitag')
    // 2026-06-09 is the Tuesday before
    expect(dayGroupLabel('2026-06-09T09:00:00Z')).toBe('Dienstag')
  })

  it('falls back to a calendar date once 7+ days old', () => {
    expect(dayGroupLabel('2026-06-08T09:00:00Z')).toBe('8. Juni')
  })

  it('uses a calendar date for future days', () => {
    expect(dayGroupLabel('2026-06-20T09:00:00Z')).toBe('20. Juni')
  })
})

describe('weekKey (Monday-based)', () => {
  it('maps every day of a week to the same Monday key', () => {
    expect(weekKey('2026-06-15')).toBe('2026-06-15') // Monday
    expect(weekKey('2026-06-17')).toBe('2026-06-15') // Wednesday
    expect(weekKey('2026-06-21')).toBe('2026-06-15') // Sunday
  })

  it('rolls to the next Monday for the following week', () => {
    expect(weekKey('2026-06-22')).toBe('2026-06-22')
  })
})

describe('weekLabel', () => {
  it('labels the current and previous week', () => {
    expect(weekLabel('2026-06-17')).toEqual({ label: 'Diese Woche', range: '15.–21. Juni' })
    expect(weekLabel('2026-06-10')).toEqual({ label: 'Letzte Woche', range: '8.–14. Juni' })
  })

  it('renders a cross-month range without a relative label', () => {
    expect(weekLabel('2026-07-01')).toEqual({ label: null, range: '29. Juni – 5. Juli' })
  })
})

describe('userMeta', () => {
  it('returns null for missing usernames', () => {
    expect(userMeta(undefined)).toBeNull()
    expect(userMeta(null)).toBeNull()
  })

  it('capitalises the name and uses the first letter as the initial', () => {
    expect(userMeta('max')).toMatchObject({ name: 'Max', initials: 'M' })
    expect(userMeta('chen')).toMatchObject({ name: 'Chen', initials: 'C' })
  })

  it('derives a stable, case-insensitive hue and initials for any user', () => {
    const a = userMeta('Bob')
    const b = userMeta('bob')
    expect(a?.name).toBe('Bob')
    expect(a?.initials).toBe('B')
    expect(a?.hue).toBe(b?.hue) // case-insensitive, stable
    expect(a?.hue).toBeGreaterThanOrEqual(0)
    expect(a?.hue).toBeLessThan(360)
  })

  // #89: two members sharing a first letter render the same initial but must be
  // visually distinguishable via colour.
  it('gives same-first-letter usernames the same initial but different hues', () => {
    const max = userMeta('max')
    const martina = userMeta('martina')
    expect(max?.initials).toBe('M')
    expect(martina?.initials).toBe('M')
    expect(max?.hue).not.toBe(martina?.hue)
  })

  it('falls back to "?" for a blank username instead of crashing', () => {
    expect(userMeta('   ')).toMatchObject({ initials: '?' })
  })

  // #100: a stored override wins over the derived hue; null/undefined stays derived.
  it('lets a stored hue override the derived avatar hue', () => {
    const derived = userMeta('max')?.hue
    expect(userMeta('max', 200)?.hue).toBe(200)
    expect(userMeta('max', null)?.hue).toBe(derived)
    expect(userMeta('max', undefined)?.hue).toBe(derived)
  })
})

// avatarColor: the single source of truth for an avatar's hue — a stored override
// (from the household-visible roster) wins, otherwise the username-hash hue (#100/#160).
describe('avatarColor', () => {
  it('returns the override hue when one is given', () => {
    expect(avatarColor('max', 0)).toBe(0)
    expect(avatarColor('max', 200)).toBe(200)
    expect(avatarColor('max', 359)).toBe(359)
  })

  it('falls back to the derived hue for null/undefined (automatic)', () => {
    const derived = avatarColor('max')
    expect(derived).toBeGreaterThanOrEqual(0)
    expect(derived).toBeLessThan(360)
    expect(avatarColor('max', null)).toBe(derived)
    expect(avatarColor('max', undefined)).toBe(derived)
  })

  it('honours an override of 0 rather than treating it as "no override"', () => {
    // 0 is a valid hue (red) and must not be confused with the null sentinel.
    expect(avatarColor('whatever', 0)).toBe(0)
  })

  it('derives the same hue as userMeta when no override is set', () => {
    expect(avatarColor('martina')).toBe(userMeta('martina')?.hue)
  })
})

describe('usernameFromToken', () => {
  const makeToken = (payload: unknown) =>
    `header.${btoa(JSON.stringify(payload))}.signature`

  it('decodes the username claim from the payload', () => {
    expect(usernameFromToken(makeToken({ username: 'max' }))).toBe('max')
  })

  it('returns null when the claim is absent', () => {
    expect(usernameFromToken(makeToken({ sub: 'max' }))).toBeNull()
  })

  it('returns null for malformed tokens instead of throwing', () => {
    expect(usernameFromToken('not-a-jwt')).toBeNull()
    expect(usernameFromToken('')).toBeNull()
    expect(usernameFromToken('a.!!!not-base64!!!.c')).toBeNull()
  })
})

// #238 — number formats (decimal/thousands separators) follow the active language, the same
// way the date helpers do. German default here; the English counterpart is in the block below.
describe('formatNumber / formatDecimal (German default)', () => {
  it('formatDecimal uses a comma decimal and strips trailing zeros', () => {
    expect(formatDecimal(3)).toBe('3')
    expect(formatDecimal(2.5)).toBe('2,5')
    expect(formatDecimal(2.5, 1)).toBe('2,5')
    expect(formatDecimal(0.333)).toBe('0,333')
    // rounds to the requested precision
    expect(formatDecimal(1 / 3, 2)).toBe('0,33')
  })

  it('formatNumber groups thousands with a dot (de)', () => {
    expect(formatNumber(1234.5)).toBe('1.234,5')
    expect(formatNumber(1000)).toBe('1.000')
  })

  // Recipe amounts (RecipesView fmtAmount, #296) keep the locale decimal mark but drop grouping:
  // a scaled amount ≥ 1000 must stay "1500", not "1.500" (which reads as 1,5 in German).
  it('formatNumber with useGrouping:false keeps magnitude but localises the decimal mark', () => {
    const fmtAmount = (n: number) => formatNumber(n, { maximumFractionDigits: 2, useGrouping: false })
    expect(fmtAmount(1500)).toBe('1500')
    expect(fmtAmount(1234.5)).toBe('1234,5')
    expect(fmtAmount(0.5)).toBe('0,5')
  })
})

// #299 — number INPUT must be locale-tolerant: both comma and dot decimals parse the same,
// so a value rendered by formatDecimal round-trips in either UI language. Parsing is
// language-independent by design (not bound to currentLang), so no locale flip is needed.
describe('parseLocaleNumber', () => {
  it('accepts both comma and dot as the decimal separator', () => {
    expect(parseLocaleNumber('1,5')).toBe(1.5)
    expect(parseLocaleNumber('1.5')).toBe(1.5)
    expect(parseLocaleNumber('0,333')).toBe(0.333)
    expect(parseLocaleNumber('0.333')).toBe(0.333)
  })

  it('parses plain integers and a leading sign', () => {
    expect(parseLocaleNumber('42')).toBe(42)
    expect(parseLocaleNumber('0')).toBe(0)
    expect(parseLocaleNumber('-2,5')).toBe(-2.5)
  })

  it('trims surrounding space and strips inner grouping spaces (incl. NBSP/thin)', () => {
    expect(parseLocaleNumber('  7,5  ')).toBe(7.5)
    expect(parseLocaleNumber('1 234,5')).toBe(1234.5) // NBSP grouping
    expect(parseLocaleNumber('1 234.5')).toBe(1234.5) // thin-space grouping
  })

  it('returns null for empty / blank input', () => {
    expect(parseLocaleNumber('')).toBeNull()
    expect(parseLocaleNumber('   ')).toBeNull()
  })

  it('returns null for non-numeric or partially-numeric input', () => {
    expect(parseLocaleNumber('abc')).toBeNull()
    expect(parseLocaleNumber('1.5x')).toBeNull()
    expect(parseLocaleNumber('--')).toBeNull()
  })

  it('rejects ambiguous multi-separator input rather than guessing a thousands style', () => {
    // by design we do NOT disambiguate "1.234,56" vs "1,234.56"; >1 separator → null
    expect(parseLocaleNumber('1.234,56')).toBeNull()
    expect(parseLocaleNumber('1,234.56')).toBeNull()
    expect(parseLocaleNumber('1.2.3')).toBeNull()
  })
})

// HB-07 — the same date helpers must follow the active UI language. German is asserted
// throughout above (default); here we flip to English and back so both paths are covered.
describe('locale-aware output (English)', () => {
  beforeAll(async () => {
    await i18next.changeLanguage('en')
  })
  afterAll(async () => {
    await i18next.changeLanguage('de')
  })

  it('dueLabel uses English wording and month-first ordering', () => {
    expect(dueLabel('2026-06-15')).toEqual({ text: 'Today', tone: 'today' })
    expect(dueLabel('2026-06-16')).toEqual({ text: 'Tomorrow', tone: 'soon' })
    expect(dueLabel('2026-06-14')).toEqual({ text: 'Yesterday', tone: 'over' })
    expect(dueLabel('2026-06-10')).toEqual({ text: '5 days overdue', tone: 'over' })
    expect(dueLabel('2026-06-18')).toEqual({ text: 'In 3 days', tone: 'soon' })
    expect(dueLabel('2026-07-20')).toEqual({ text: 'Jul 20', tone: 'far' })
  })

  it('relTime / duration / todayLabel / dayGroupLabel / weekLabel follow English', () => {
    expect(relTime('2026-06-15T11:30:00Z')).toBe('30 min ago')
    expect(fmtDurationShort(3900)).toBe('1 h 5 min')
    expect(fmtDurationShort(720)).toBe('12 min')
    expect(todayLabel(new Date('2026-06-15T12:00:00Z'))).toBe('Monday, Jun 15')
    expect(weekdayNumericDate(new Date('2026-06-15T12:00:00Z'))).toBe('Monday, 6/15')
    expect(dayGroupLabel('2026-06-15T08:00:00Z')).toBe('Today')
    expect(weekLabel('2026-06-15T12:00:00Z').label).toBe('This week')
  })

  it('formatNumber / formatDecimal switch to a dot decimal and comma grouping', () => {
    expect(formatDecimal(2.5)).toBe('2.5')
    expect(formatDecimal(3)).toBe('3')
    expect(formatNumber(1234.5)).toBe('1,234.5')
    expect(formatNumber(1000)).toBe('1,000')
  })
})
