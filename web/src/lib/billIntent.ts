// Store before dispatch so the same tab can replay after a lost response and a reload.
// Never persist credentials. Only a definitive result retires this ID.
export function billIntent(kind: 'payment' | 'add' | 'add-line' | 'bill-edit', fields: readonly unknown[]) {
  const key = 'evenly:bill:' + JSON.stringify([kind, ...fields]);
  const id = sessionStorage.getItem(key) ?? crypto.randomUUID();
  sessionStorage.setItem(key, id);
  return {
    id,
    complete() {
      if (sessionStorage.getItem(key) === id) sessionStorage.removeItem(key);
    },
  };
}
