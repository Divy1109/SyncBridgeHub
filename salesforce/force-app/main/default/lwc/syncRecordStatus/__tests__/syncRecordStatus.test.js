import { createElement } from 'lwc';
import SyncRecordStatus from 'c/syncRecordStatus';
import read from '@salesforce/apex/SyncMonitorController.read';

jest.mock('@salesforce/apex/SyncMonitorController.read', () => ({ default: jest.fn() }), { virtual: true });

const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

function mount() {
    const el = createElement('c-sync-record-status', { is: SyncRecordStatus });
    el.recordId = '001J000000NwTrAIAQ';
    el.objectApiName = 'Account';
    document.body.appendChild(el);
    return el;
}

describe('c-sync-record-status', () => {
    afterEach(() => {
        while (document.body.firstChild) {
            document.body.removeChild(document.body.firstChild);
        }
        jest.clearAllMocks();
    });

    it('shows the record status, ERP ID and warnings', async () => {
        read.mockResolvedValue({ status: 200, body: JSON.stringify({ items: [{ id: 'r1', status: 'ACTIVE',
            erpId: 'C-000045', lastSyncedAt: '2026-12-12T09:41:09Z', openConflicts: 1, blockedInboxEvents: 0 }] }) });
        const el = mount();
        await flush();
        expect(read).toHaveBeenCalledWith({ path: '/sync-records?sfId=001J000000NwTrAIAQ&limit=1' });
        expect(el.shadowRoot.querySelector('.record-status').textContent).toBe('ACTIVE');
        expect(el.shadowRoot.querySelector('.erp-id').textContent).toBe('C-000045');
        expect(el.shadowRoot.querySelector('.warnings').textContent).toBe('1 open conflict(s)');
    });

    it('says when SyncBridge has no record yet', async () => {
        read.mockResolvedValue({ status: 200, body: JSON.stringify({ items: [] }) });
        const el = mount();
        await flush();
        expect(el.shadowRoot.querySelector('.not-synced').textContent).toContain('no record for this account');
    });

    it('loads the timeline on request', async () => {
        read.mockResolvedValueOnce({ status: 200, body: JSON.stringify({ items: [{ id: 'r1', status: 'ACTIVE' }] }) })
            .mockResolvedValueOnce({ status: 200, body: JSON.stringify({ entries: [{ at: 't1', system: 'ERP',
                ref: 'a', summary: 'Customer C-000045 created', status: 'SUCCEEDED' }] }) });
        const el = mount();
        await flush();
        el.shadowRoot.querySelector('.show-timeline').click();
        await flush();
        expect(read).toHaveBeenLastCalledWith({ path: '/sync-records/r1/timeline' });
        expect(el.shadowRoot.querySelector('.timeline').textContent).toContain('Customer C-000045 created');
    });

    it('shows the error when the ops-api cannot be reached', async () => {
        read.mockRejectedValue({ body: { message: 'SyncBridge is unreachable: Read timed out' } });
        const el = mount();
        await flush();
        expect(el.shadowRoot.querySelector('.error').textContent).toBe('SyncBridge is unreachable: Read timed out');
    });
});
