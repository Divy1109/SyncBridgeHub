import { createElement } from 'lwc';
import SyncPanel from 'c/syncPanel';
import read from '@salesforce/apex/SyncMonitorController.read';
import preview from '@salesforce/apex/SyncMonitorController.preview';
import mutate from '@salesforce/apex/SyncMonitorController.mutate';
import { DIFFS, DLQ, RUNS, SAGAS } from '../../syncMonitor/tabs';

jest.mock('@salesforce/apex/SyncMonitorController.read', () => ({ default: jest.fn() }), { virtual: true });
jest.mock('@salesforce/apex/SyncMonitorController.preview', () => ({ default: jest.fn() }), { virtual: true });
jest.mock('@salesforce/apex/SyncMonitorController.mutate', () => ({ default: jest.fn() }), { virtual: true });

const DLQ_ROW = { id: '0193b8f2-0000-7000-8000-00000000dd01', queue: 'commands', messageType: 'ReserveStock',
    status: 'NEW' };
const SAGA_ROW = { id: '0193b8e2-7d02-7b3c-8d11-5a6b7c8d9e01', businessKey: '006J000000NwTrAIAV',
    status: 'NEEDS_ATTENTION', version: 4 };
const flush = () => new Promise((resolve) => setTimeout(resolve, 0));

function mount(config, role, items) {
    read.mockResolvedValue({ status: 200, body: JSON.stringify({ items }), masked: role === 'VIEWER' });
    const el = createElement('c-sync-panel', { is: SyncPanel });
    el.config = config;
    el.role = role;
    document.body.appendChild(el);
    return el;
}

function rowActionNames(el) {
    const table = el.shadowRoot.querySelector('lightning-datatable');
    const column = table.columns.find((c) => c.type === 'action');
    return column ? column.typeAttributes.rowActions.map((a) => a.name) : [];
}

async function rowAction(el, name, row) {
    el.shadowRoot.querySelector('lightning-datatable')
        .dispatchEvent(new CustomEvent('rowaction', { detail: { action: { name }, row } }));
    await flush();
}

describe('c-sync-panel', () => {
    afterEach(() => {
        while (document.body.firstChild) {
            document.body.removeChild(document.body.firstChild);
        }
        jest.clearAllMocks();
    });

    // FC-46: a repair Salesforce refused says why in the diffs table
    it('shows why a repair failed', async () => {
        const el = mount({ ...DIFFS, path: '/reconciliation-runs/r1/diffs' }, 'OPERATOR', [
            { id: 'd1', entity: 'price', erpId: 'P-000101:INR', status: 'REPAIR_FAILED',
                details: { repairFailure: { code: 'INSUFFICIENT_ACCESS_ON_CROSS_REFERENCE_ENTITY',
                    message: 'insufficient access rights on cross-reference id' } } },
            { id: 'd2', entity: 'price', erpId: 'P-000102:INR', status: 'REPAIRED', details: {} }
        ]);
        await flush();
        const table = el.shadowRoot.querySelector('lightning-datatable');
        expect(table.columns.map((c) => c.fieldName)).toContain('failure');
        expect(table.data.map((r) => r.failure)).toEqual([
            'INSUFFICIENT_ACCESS_ON_CROSS_REFERENCE_ENTITY: insufficient access rights on cross-reference id', '']);
    });

    // TS-020 (FR-37): the operator sees Replay, the viewer does not; discard is admin only
    it('shows each role only the actions it may take', async () => {
        const operator = mount(DLQ, 'OPERATOR', [DLQ_ROW]);
        await flush();
        expect(rowActionNames(operator)).toEqual(['replay']);

        const viewer = mount(DLQ, 'VIEWER', [DLQ_ROW]);
        await flush();
        expect(rowActionNames(viewer)).toEqual([]);
        expect(viewer.shadowRoot.querySelector('.masked')).not.toBeNull();

        const admin = mount(DLQ, 'ADMIN', [DLQ_ROW]);
        await flush();
        expect(rowActionNames(admin)).toEqual(['replay', 'discard']);
    });

    it('hides panel actions above the role', async () => {
        const viewer = mount(RUNS, 'VIEWER', []);
        await flush();
        expect(viewer.shadowRoot.querySelectorAll('.panel-action')).toHaveLength(0);
        const operator = mount(RUNS, 'OPERATOR', []);
        await flush();
        expect(operator.shadowRoot.querySelectorAll('.panel-action')).toHaveLength(1);
    });

    // TS-020 + FR-44: preview first, then the reason, then one mutate with the key of this click
    it('previews, asks for a reason and sends the action once with its key', async () => {
        preview.mockResolvedValue({ status: 200, body: JSON.stringify({ dryRun: true, allowed: true,
            effects: ['re-send ReserveStock with commandId 0193…'], risk: 'IDEMPOTENT_REPLAY', riskReason: 'The ERP dedups.' }) });
        mutate.mockResolvedValue({ status: 200, body: '{}' });
        const el = mount(SAGAS, 'OPERATOR', [SAGA_ROW]);
        await flush();

        await rowAction(el, 'retry', SAGA_ROW);
        expect(preview).toHaveBeenCalledWith({ method: 'POST', path: `/sagas/${SAGA_ROW.id}/retry`,
            body: JSON.stringify({ expectedVersion: 4 }) });
        const dialog = el.shadowRoot.querySelector('c-sync-action-dialog');
        expect(dialog).not.toBeNull();
        expect(dialog.preview.risk).toBe('IDEMPOTENT_REPLAY');

        dialog.dispatchEvent(new CustomEvent('confirm', { detail: { reason: 'ERP team fixed the outage' } }));
        await flush();
        expect(mutate).toHaveBeenCalledTimes(1);
        const sent = mutate.mock.calls[0][0];
        expect(sent).toMatchObject({ method: 'POST', path: `/sagas/${SAGA_ROW.id}/retry`,
            body: JSON.stringify({ expectedVersion: 4 }), reason: 'ERP team fixed the outage' });
        expect(sent.idempotencyKey).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
        expect(el.shadowRoot.querySelector('c-sync-action-dialog')).toBeNull();
        expect(read).toHaveBeenCalledTimes(2); // re-read after the action
    });

    it('keeps the dialog and its key when the call fails, so confirming again repeats the same request', async () => {
        preview.mockResolvedValue({ status: 200, body: JSON.stringify({ dryRun: true, allowed: true, effects: [] }) });
        mutate.mockRejectedValueOnce({ body: { message: 'SyncBridge is unreachable: Read timed out' } })
            .mockResolvedValueOnce({ status: 202, body: '{}' });
        const el = mount(DLQ, 'OPERATOR', [DLQ_ROW]);
        await flush();
        await rowAction(el, 'replay', DLQ_ROW);
        const dialog = el.shadowRoot.querySelector('c-sync-action-dialog');
        dialog.dispatchEvent(new CustomEvent('confirm', { detail: { reason: 'ERP fixed the customer' } }));
        await flush();
        expect(el.shadowRoot.querySelector('c-sync-action-dialog')).not.toBeNull();
        el.shadowRoot.querySelector('c-sync-action-dialog')
            .dispatchEvent(new CustomEvent('confirm', { detail: { reason: 'ERP fixed the customer' } }));
        await flush();
        expect(mutate.mock.calls[1][0].idempotencyKey).toBe(mutate.mock.calls[0][0].idempotencyKey);
    });

    it('shows a friendly error with the time of the last good read when the ops-api is down', async () => {
        const el = mount(DLQ, 'OPERATOR', [DLQ_ROW]);
        await flush();
        read.mockRejectedValue({ body: { message: 'SyncBridge is unreachable: Read timed out' } });
        el.shadowRoot.querySelector('.refresh').click();
        await flush();
        const error = el.shadowRoot.querySelector('.error').textContent;
        expect(error).toContain('SyncBridge is unreachable');
        expect(error).toContain('Last loaded');
    });
});
