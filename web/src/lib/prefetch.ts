/**
 * Reads made before the tap that needs them, so a page opens drawn instead of behind a loader. One round trip to
 * `web-claim` costs most of a second from far away, which a guest feels on every page if it starts on the tap.
 *
 * Memory only, and only ever a first frame: whoever opens a page from here still re-reads it straight away.
 */
import { api, groupApi, type BillResponse, type GroupView } from './api.ts';

const bills = new Map<string, BillResponse>();
const billReads = new Map<string, Promise<BillResponse>>();
const views = new Map<string, Promise<GroupView>>();

/** The bill, if it was read no earlier than the group's version [atLeast]. Older rows are never offered: a tap on
 *  a line rewrites the whole line, so starting from stale rows could undo someone else's pick. */
export function peekBill(token: string, atLeast: number): BillResponse | null {
  const bill = bills.get(token);
  return bill?.version !== undefined && bill.version >= atLeast ? bill : null;
}

/** The read already on its way, if any, so a tap that beats it joins it rather than asking again. */
export function pendingBill(token: string): Promise<BillResponse> | null {
  return billReads.get(token) ?? null;
}

export function putBill(token: string, bill: BillResponse): void {
  // A read that started before a save can land after it.
  if ((bills.get(token)?.version ?? 0) <= (bill.version ?? 0)) bills.set(token, bill);
}

export function prefetchBill(token: string, atLeast: number): void {
  if (billReads.has(token) || peekBill(token, atLeast)) return;
  const read = api.bill(token);
  billReads.set(token, read);
  read
    .then((bill) => putBill(token, bill))
    // The page that needs it asks again and reports the failure itself.
    .catch(() => {})
    .finally(() => billReads.delete(token));
}

const viewKey = (token: string, sessionToken: string) => `${token} ${sessionToken}`;

export function prefetchView(token: string, sessionToken: string): void {
  const key = viewKey(token, sessionToken);
  const read = groupApi.view(token, sessionToken);
  views.set(key, read);
  read.catch(() => views.delete(key));
}

/** A `group-view`, from the prefetch when there is one. Taken, not peeked: it is good for one opening. */
export function takeView(token: string, sessionToken: string): Promise<GroupView> {
  const key = viewKey(token, sessionToken);
  const read = views.get(key);
  views.delete(key);
  return read ?? groupApi.view(token, sessionToken);
}
