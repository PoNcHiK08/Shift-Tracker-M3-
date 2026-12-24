import type { ShiftValues } from './documents';

/*
 * A shift's link to an event in the phone's calendar, as the app keeps it in externalUid
 * (app: domain/calendar/CalendarLink.kt). "gcal:<calendar>:<event>": imported, the phone's calendar updates and
 * removes it. "gcal-off:<calendar>:<event>": given another day, time or job, or deleted, by the user; imports leave it
 * alone. Anything else (null, a calendar file's UID) isn't a link and is kept as it is.
 */

export const LINKED = 'gcal:';
export const DETACHED = 'gcal-off:';

export const isLinked = (externalUid: string | null): boolean => externalUid?.startsWith(LINKED) === true;

/** The same event, no longer followed: the user's own shift from now on. */
export function detach(externalUid: string | null): string | null {
  return externalUid !== null && isLinked(externalUid) ? DETACHED + externalUid.slice(LINKED.length) : externalUid;
}

/** What the calendar sets is as it was: the day, the times and the job. */
export function sameSlot(a: ShiftValues, b: ShiftValues): boolean {
  return a.jobId === b.jobId && a.date === b.date && a.start === b.start && a.end === b.end;
}

/**
 * [edited] over [stored]: given another day, time or job by hand, a shift imported from the phone's calendar is detached
 * (as the app's editor does), so the calendar no longer moves or removes it. With only a break, note or rate changed it
 * stays linked: the calendar has none of these, and an import keeps them.
 */
export function editedShift(stored: ShiftValues, edited: ShiftValues): ShiftValues {
  return sameSlot(stored, edited) ? edited : { ...edited, externalUid: detach(edited.externalUid) };
}

/** Deleted by hand: detached too, so the phone's next import doesn't bring it back. */
export function deletedShift(stored: ShiftValues): ShiftValues {
  return { ...stored, externalUid: detach(stored.externalUid) };
}
