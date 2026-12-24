import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, test } from 'vitest';
import { DETACHED, LINKED, detach, editedShift, isLinked } from '../../src/edit/calendar-link';
import type { ShiftValues } from '../../src/edit/documents';

/* A shift's link to a phone calendar event, as the app keeps it (domain/calendar/CalendarLink.kt). */

const kotlin = readFileSync(resolve(__dirname, '../../../app/src/main/java/com/vkurylo/shifttracker/domain/calendar/CalendarLink.kt'), 'utf8');
const constant = (name: string) => kotlin.match(new RegExp(`const val ${name} = "([^"]*)"`))?.[1];

describe('calendar link', () => {
  test('the prefixes are the app’s', () => {
    expect(constant('LINKED')).toBe(LINKED);
    expect(constant('DETACHED')).toBe(DETACHED);
  });

  test('detaching keeps the event and only changes the prefix; anything else stays as it is', () => {
    expect(detach('gcal:abc123:evt@google.com')).toBe('gcal-off:abc123:evt@google.com');
    expect(detach('gcal-off:abc123:evt@google.com')).toBe('gcal-off:abc123:evt@google.com');
    expect(detach('ics-uid-1')).toBe('ics-uid-1');
    expect(detach(null)).toBeNull();
    expect(isLinked('gcal-off:abc123:evt')).toBe(false);
  });

  test('another day, time or job detaches; a break, note or rate does not', () => {
    const stored: ShiftValues = {
      jobId: 'j', date: 20_000, start: 960, end: 90, breakMinutes: 0, rate: 3100n, note: null, externalUid: 'gcal:a:e',
      secondRate: { rate: 3500n, from: 1320, to: 360 },
    };
    expect(editedShift(stored, { ...stored, secondRate: { ...stored.secondRate! } }).externalUid).toBe('gcal:a:e');
    expect(editedShift(stored, { ...stored, breakMinutes: 15, note: 'x', rate: 3200n, secondRate: null }).externalUid).toBe('gcal:a:e');
    for (const change of [{ date: 20_001 }, { start: 900 }, { end: 120 }, { jobId: 'k' }]) {
      expect(editedShift(stored, { ...stored, ...change }).externalUid).toBe('gcal-off:a:e');
    }
  });
});
