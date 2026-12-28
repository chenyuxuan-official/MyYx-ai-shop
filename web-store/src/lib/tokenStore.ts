const STORAGE_KEY = 'mayou_order_tokens_v1';

const memoryTokens = new Map<string, string>();

function readStorage(): Record<string, string> {
  try {
    const raw = window.sessionStorage.getItem(STORAGE_KEY);
    if (!raw) {
      return {};
    }
    const parsed: unknown = JSON.parse(raw);
    if (!parsed || typeof parsed !== 'object') {
      return {};
    }
    const result: Record<string, string> = {};
    for (const [k, v] of Object.entries(parsed)) {
      if (typeof v === 'string' && v.length > 0) {
        result[k] = v;
      }
    }
    return result;
  } catch {
    return {};
  }
}

function writeStorage(map: Record<string, string>): void {
  try {
    window.sessionStorage.setItem(STORAGE_KEY, JSON.stringify(map));
  } catch {
    // sessionStorage unavailable in restricted contexts; memory map still works
  }
}

export function saveOrderToken(orderNo?: string, token?: string): void {
  if (!orderNo || !token) {
    return;
  }
  memoryTokens.set(orderNo, token);
  const current = readStorage();
  current[orderNo] = token;
  writeStorage(current);
}

export function getOrderToken(orderNo?: string): string | undefined {
  if (!orderNo) {
    return undefined;
  }
  const fromMemory = memoryTokens.get(orderNo);
  if (fromMemory) {
    return fromMemory;
  }
  const stored = readStorage()[orderNo];
  if (stored) {
    memoryTokens.set(orderNo, stored);
    return stored;
  }
  return undefined;
}

export function clearOrderToken(orderNo?: string): void {
  if (!orderNo) {
    return;
  }
  memoryTokens.delete(orderNo);
  const current = readStorage();
  if (orderNo in current) {
    delete current[orderNo];
    writeStorage(current);
  }
}
