/** Shared helpers of the Sync Monitor components (CMP-14). No server calls: those go through SyncMonitorController. */

const ROLE_RANK = { VIEWER: 0, OPERATOR: 1, ADMIN: 2 };

/** Whether `role` may take an action whose least role is `least` (docs/11 §3). */
export function allows(role, least) {
    const have = ROLE_RANK[role];
    return have !== undefined && have >= ROLE_RANK[least];
}

/**
 * Fills `{field}` placeholders from a row: in a path the value is URL-encoded; a value that is exactly one
 * placeholder (e.g. `"{version}"`) keeps the row value's type, so numbers stay numbers in a JSON body.
 */
export function fill(template, row) {
    if (typeof template === 'string') {
        const whole = /^\{(\w+)\}$/.exec(template);
        if (whole) {
            return row[whole[1]];
        }
        return template.replace(/\{(\w+)\}/g, (match, field) => encodeURIComponent(String(row[field])));
    }
    if (Array.isArray(template)) {
        return template.map((t) => fill(t, row));
    }
    if (template && typeof template === 'object') {
        const out = {};
        Object.keys(template).forEach((k) => {
            out[k] = fill(template[k], row);
        });
        return out;
    }
    return template;
}

/** A new Idempotency-Key (one per click, docs/06 §8). */
export function newKey() {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
        return crypto.randomUUID();
    }
    const b = new Uint8Array(16);
    crypto.getRandomValues(b);
    b[6] = (b[6] & 0x0f) | 0x40;
    b[8] = (b[8] & 0x3f) | 0x80;
    const h = Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');
    return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

/** The message of an Apex error (AuraHandledException) or a plain Error. */
export function errorMessage(error) {
    if (error && error.body && error.body.message) {
        return error.body.message;
    }
    if (error && error.message) {
        return error.message;
    }
    return 'Unknown error';
}

/** A list response's items: `{ items: [...] }`, `{ entries: [...] }` or an array. */
export function itemsOf(body) {
    if (Array.isArray(body)) {
        return body;
    }
    return (body && (body.items || body.entries)) || [];
}
