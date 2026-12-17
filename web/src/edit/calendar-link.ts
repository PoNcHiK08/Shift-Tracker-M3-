import type { ShiftValues } from './documents';

/*
 * A shift's link to an event in the phone's calendar, as the app keeps it in externalUid
 * (app: domain/calendar/CalendarLink.kt). "gcal:<calendar>:<event>": imported, the phone's calendar updates and
 * removes it. "gcal-off:<calendar>:<event>": changed or deleted by the user, imports leave it alone. Anything else
 * (null, a calendar file's UID) isn't a link and is kept as it is.
 */

export const LINKED = 'gcal:';
export const DETACHED = 'gcal-off:';

export const isLinked = (externalUid: string | null): boolean => externalUid?.startsWith(LINKED) === true;

/** The same event, no longer followed: the user's own shift from now on. */
export function detach(externalUid: string | null): string | null {
  return externalUid !== null && isLinked(externalUid) ? DETACHED + externalUid.slice(LINKED.length) : externalUid;
}

const sameRate = (a: ShiftValues['secondRate'], b: ShiftValues['secondRate']) =>
  a === b || (a !== null && b !== null && a.rate === b.rate && a.from === b.from && a.to === b.to);

/** Everything the user can change is as it was (the link itself aside). */
export function sameShift(a: ShiftValues, b: ShiftValues): boolean {
  return (
    a.jobId === b.jobId &&
    a.date === b.date &&
    a.start === b.start &&
    a.end === b.end &&
    a.breakMinutes === b.breakMinutes &&
    a.rate === b.rate &&
    a.note === b.note &&
    sameRate(a.secondRate, b.secondRate)
  );
}

/**
 * [edited] over [stored]: changed by hand, a shift imported from the phone's calendar is detached (as the app's editor
 * does), so the calendar no longer moves or removes it. Saved unchanged, it stays linked.
 */
export function editedShift(stored: ShiftValues, edited: ShiftValues): ShiftValues {
  return sameShift(stored, edited) ? edited : { ...edited, externalUid: detach(edited.externalUid) };
}

/** Deleted by hand: detached too, so the phone's next import doesn't bring it back. */
export function deletedShift(stored: ShiftValues): ShiftValues {
  return { ...stored, externalUid: detach(stored.externalUid) };
}
