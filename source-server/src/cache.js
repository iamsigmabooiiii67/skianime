export class TtlCache {
  constructor(maxEntries = 500) {
    this.maxEntries = maxEntries;
    this.values = new Map();
  }

  get(key) {
    const item = this.values.get(key);
    if (!item) return undefined;
    if (item.expiresAt <= Date.now()) {
      this.values.delete(key);
      return undefined;
    }
    return item.value;
  }

  set(key, value, ttlMs) {
    if (this.values.has(key)) this.values.delete(key);
    while (this.values.size >= this.maxEntries) this.values.delete(this.values.keys().next().value);
    this.values.set(key, { value, expiresAt: Date.now() + ttlMs });
    return value;
  }

  clear() {
    this.values.clear();
  }
}
