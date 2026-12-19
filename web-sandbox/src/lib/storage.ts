/**
 * Versioned localStorage persistence. Every read is validated; anything missing, corrupt, from an
 * older schema or blocked by the browser (private mode, quota) falls back to the default. Nothing
 * here ever throws into the UI, and nothing leaves the device.
 */
import { useCallback, useEffect, useRef, useState } from "react";

const PREFIX = "prayoglens.v1.";

export type Validator<T> = (value: unknown) => T | null;

export function readStored<T>(key: string, validate: Validator<T>): T | null {
  try {
    const raw = window.localStorage.getItem(PREFIX + key);
    return raw === null ? null : validate(JSON.parse(raw));
  } catch {
    return null;
  }
}

export function writeStored(key: string, value: unknown): boolean {
  try {
    window.localStorage.setItem(PREFIX + key, JSON.stringify(value));
    return true;
  } catch {
    return false;
  }
}

/** Forgets every PrayogLens key, leaving other apps' data on this origin alone. */
export function clearStored(): void {
  try {
    const keys: string[] = [];
    for (let i = 0; i < window.localStorage.length; i += 1) {
      const k = window.localStorage.key(i);
      if (k !== null && k.startsWith(PREFIX)) keys.push(k);
    }
    for (const k of keys) window.localStorage.removeItem(k);
  } catch {
    /* storage unavailable: nothing to clear */
  }
}

/** useState whose value survives a refresh. Writes are skipped until the value actually changes. */
export function usePersistedState<T>(key: string, fallback: T, validate: Validator<T>): [T, (next: T | ((prev: T) => T)) => void] {
  const [value, setValue] = useState<T>(() => readStored(key, validate) ?? fallback);
  const first = useRef(true);
  useEffect(() => {
    if (first.current) {
      first.current = false;
      return;
    }
    writeStored(key, value);
  }, [key, value]);
  const set = useCallback((next: T | ((prev: T) => T)) => setValue(next), []);
  return [value, set];
}

export const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
export const isBoolean: Validator<boolean> = (v) => (typeof v === "boolean" ? v : null);
