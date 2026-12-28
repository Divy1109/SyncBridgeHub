/** Fail at the missing fixture reference, before continuing a simulation. */
export function required<T>(value: T | null | undefined): T {
  if (value === undefined || value === null)
    throw Error("Missing fixture record");
  return value;
}
