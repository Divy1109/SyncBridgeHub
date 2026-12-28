import { createElement } from 'lwc';
import SyncMonitor from 'c/syncMonitor';
import access from '@salesforce/apex/SyncMonitorController.access';
import read from '@salesforce/apex/SyncMonitorController.read';

jest.mock('@salesforce/apex/SyncMonitorController.access', () => ({ default: jest.fn() }), { virtual: true });
jest.mock('@salesforce/apex/SyncMonitorController.read', () => ({ default: jest.fn() }), { virtual: true });
jest.mock('@salesforce/apex/SyncMonitorController.preview', () => ({ default: jest.fn() }), { virtual: true });
jest.mock('@salesforce/apex/SyncMonitorController.mutate', () => ({ default: jest.fn() }), { virtual: true });

const STATUS = {
    generatedAt: '2026-12-12T09:41:07.123Z',
    listener: { channels: [{ channel: '/event/SB_Order_Submitted__e', lagSeconds: 2 }] },
    backlogs: { inboxPending: 3, inboxOldestAgeSeconds: 1, inboxQuarantined: 0, outboxUnpublished: 1,
        outboxOldestAgeSeconds: 0, sfWritesPending: 2, sfWritesOldestAgeSeconds: 4 },
    dlq: { open: 1 }, conflicts: { open: 1 }, sagas: { stuck: 0 },
    governor: { state: 'NORMAL', sharePercent: 50, observedUsed: 2140, observedMax: 15000 },
    lastReconciliation: { status: 'COMPLETED', diffsFound: 2 }
};
const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

function respond() {
    read.mockImplementation(({ path }) => {
        if (path === '/status') {
            return Promise.resolve({ status: 200, body: JSON.stringify(STATUS) });
        }
        if (path.endsWith('/timeline')) {
            return Promise.resolve({ status: 200, body: JSON.stringify({ truncated: false, entries: [
                { at: '2026-12-12T09:41:05Z', system: 'SALESFORCE', kind: 'INBOX_RECEIVED', ref: 'inbox:1',
                    summary: 'Opportunity Closed Won', status: 'RECEIVED' }] }) });
        }
        return Promise.resolve({ status: 200, body: JSON.stringify({ items: [] }) });
    });
}

function mount() {
    const el = createElement('c-sync-monitor', { is: SyncMonitor });
    document.body.appendChild(el);
    return el;
}

describe('c-sync-monitor', () => {
    afterEach(() => {
        while (document.body.firstChild) {
            document.body.removeChild(document.body.firstChild);
        }
        jest.clearAllMocks();
    });

    it('shows the six tabs of docs/06 §8 and passes the role to every panel', async () => {
        access.mockResolvedValue({ role: 'OPERATOR', canOperate: true, canAdmin: false });
        respond();
        const el = mount();
        await flush();
        const tabs = Array.from(el.shadowRoot.querySelectorAll('lightning-tab'), (t) => t.label);
        expect(tabs).toEqual(['Overview', 'Records', 'Sagas', 'DLQ', 'Conflicts', 'Reconciliation']);
        const panels = el.shadowRoot.querySelectorAll('c-sync-panel');
        expect(panels.length).toBeGreaterThanOrEqual(7);
        panels.forEach((p) => expect(p.role).toBe('OPERATOR'));
    });

    it('says a channel has had no events yet instead of showing a null lag', async () => { // TS-020: overview on a quiet org
        access.mockResolvedValue({ role: 'VIEWER', canOperate: false, canAdmin: false });
        read.mockImplementation(() => Promise.resolve({ status: 200, body: JSON.stringify({ ...STATUS,
            listener: { channels: [{ channel: '/data/AccountChangeEvent', lagSeconds: null }] } }) }));
        const el = mount();
        await flush();
        const text = el.shadowRoot.querySelector('.summary').textContent;
        expect(text).toContain('/data/AccountChangeEvent no events yet');
        expect(text).not.toContain('null');
    });

    it('summarises API-01 on the overview', async () => {
        access.mockResolvedValue({ role: 'VIEWER', canOperate: false, canAdmin: false });
        respond();
        const el = mount();
        await flush();
        const text = el.shadowRoot.querySelector('.summary').textContent;
        expect(text).toContain('Inbox pending3 (oldest 1 s)');
        expect(text).toContain('DLQ open1');
        expect(text).toContain('NORMAL, share 50%, used 2140 of 15000');
    });

    it('tells a user without a permission set that they have no access', async () => {
        access.mockRejectedValue({ body: { message: 'You do not have access to the Sync Monitor.' } });
        const el = mount();
        await flush();
        expect(el.shadowRoot.querySelector('.access-error').textContent)
            .toBe('You do not have access to the Sync Monitor.');
        expect(el.shadowRoot.querySelector('lightning-tabset')).toBeNull();
        expect(read).not.toHaveBeenCalled();
    });

    it('searches records by the chosen key and shows a record timeline', async () => {
        access.mockResolvedValue({ role: 'VIEWER', canOperate: false, canAdmin: false });
        respond();
        const el = mount();
        await flush();
        el.shadowRoot.querySelector('.search-field').dispatchEvent(new CustomEvent('change', { detail: { value: 'erpId' } }));
        el.shadowRoot.querySelector('.search-value').dispatchEvent(new CustomEvent('change', { detail: { value: ' C-000045 ' } }));
        el.shadowRoot.querySelector('.search-button').click();
        await flush();
        expect(read).toHaveBeenCalledWith({ path: '/sync-records?erpId=C-000045' });

        el.shadowRoot.querySelector('c-sync-panel[data-key="records"]').dispatchEvent(new CustomEvent('timeline',
            { detail: { row: { id: 'r1', entity: 'account', sfId: '001J000000NwTrAIAQ' } } }));
        await flush();
        expect(read).toHaveBeenCalledWith({ path: '/sync-records/r1/timeline' });
        expect(el.shadowRoot.querySelector('.timeline').textContent).toContain('Opportunity Closed Won');
    });

    it('shows the diffs of the chosen run and re-reads them for another run', async () => {
        access.mockResolvedValue({ role: 'OPERATOR', canOperate: true, canAdmin: false });
        respond();
        const el = mount();
        await flush();
        const runs = el.shadowRoot.querySelector('c-sync-panel[data-key="runs"]');
        runs.dispatchEvent(new CustomEvent('diffs', { detail: { row: { id: 'run-1' } } }));
        await flush();
        expect(read).toHaveBeenCalledWith({ path: '/reconciliation-runs/run-1/diffs' });
        runs.dispatchEvent(new CustomEvent('diffs', { detail: { row: { id: 'run-2' } } }));
        await flush();
        expect(read).toHaveBeenCalledWith({ path: '/reconciliation-runs/run-2/diffs' });
    });
});
