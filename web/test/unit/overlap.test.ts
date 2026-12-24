import { describe, expect, test } from 'vitest';
import { overlappingShifts } from '../../src/domain/calc';
import { epochDay, type EpochDay } from '../../src/domain/dates';
import type { Job, ShiftWithJob } from '../../src/domain/model';

/** The same cases as the app's ShiftOverlapTest.kt. */
const DAY = epochDay(2026, 12, 24);
const minute = (text: string) => Number(text.slice(0, 2)) * 60 + Number(text.slice(3));
const shift = (id: string, start: string, end: string, date: EpochDay = DAY) =>
  ({ shift: { id, jobId: 'j', date, start: minute(start), end: minute(end) }, job: {} as Job }) as ShiftWithJob;
const overlaps = (start: string, end: string, others: ShiftWithJob[], ownId: string | null = null) =>
  overlappingShifts(DAY, minute(start), minute(end), ownId, others).map((o) => o.shift.id);

describe('overlapping shifts', () => {
  test('any shared minute counts, touching ends do not', () => {
    const other = [shift('a', '10:00', '14:00')];
    for (const [start, end] of [['13:59', '18:00'], ['08:00', '10:01'], ['11:00', '12:00'], ['08:00', '20:00'], ['10:00', '14:00']] as const) {
      expect(overlaps(start, end, other)).toEqual(['a']);
    }
    expect(overlaps('14:00', '18:00', other)).toEqual([]);
    expect(overlaps('08:00', '10:00', other)).toEqual([]);
  });

  test('shifts past midnight reach the next day', () => {
    const yesterday = [shift('y', '18:30', '01:30', DAY - 1)];
    expect(overlaps('01:00', '06:00', yesterday)).toEqual(['y']);
    expect(overlaps('01:30', '06:00', yesterday)).toEqual([]);
    expect(overlaps('18:30', '01:30', yesterday)).toEqual([]);
    const tomorrow = [shift('t', '05:00', '09:00', DAY + 1)];
    expect(overlaps('22:00', '06:00', tomorrow)).toEqual(['t']);
    expect(overlaps('22:00', '05:00', tomorrow)).toEqual([]);
    expect(overlaps('08:00', '08:00', tomorrow)).toEqual(['t']);
  });

  test('the shift itself is left out and the rest are in order', () => {
    const all = [shift('own', '08:00', '16:00'), shift('late', '15:00', '20:00'), shift('night', '22:00', '09:00', DAY - 1)];
    expect(overlaps('08:00', '16:00', all, 'own')).toEqual(['night', 'late']);
  });
});
