import { createElement } from 'lwc';
import SyncActionDialog from 'c/syncActionDialog';

const flush = () => Promise.resolve();

function mount(previewValue) {
    const el = createElement('c-sync-action-dialog', { is: SyncActionDialog });
    el.title = 'Replay · dd01';
    el.confirmLabel = 'Replay';
    el.preview = previewValue;
    document.body.appendChild(el);
    return el;
}

function type(el, value) {
    el.shadowRoot.querySelector('lightning-textarea').dispatchEvent(new CustomEvent('change', { detail: { value } }));
}

describe('c-sync-action-dialog', () => {
    afterEach(() => {
        while (document.body.firstChild) {
            document.body.removeChild(document.body.firstChild);
        }
    });

    // TS-020 (docs/06 §8): every action needs a reason of 10 to 500 characters
    it('enables the action only with a reason of 10 to 500 characters', async () => {
        const el = mount(undefined);
        const confirm = () => el.shadowRoot.querySelector('.confirm');
        await flush();
        expect(confirm().disabled).toBe(true);

        type(el, '   too short   ');
        await flush();
        expect(confirm().disabled).toBe(true);

        type(el, 'x'.repeat(501));
        await flush();
        expect(confirm().disabled).toBe(true);

        const handler = jest.fn();
        el.addEventListener('confirm', handler);
        type(el, '  ERP fixed the customer record  ');
        await flush();
        expect(confirm().disabled).toBe(false);
        confirm().click();
        expect(handler).toHaveBeenCalledTimes(1);
        expect(handler.mock.calls[0][0].detail).toEqual({ reason: 'ERP fixed the customer record' });
    });

    it('shows what will happen and the risk of an allowed dry run', async () => {
        const el = mount({ dryRun: true, allowed: true, blockedBy: null,
            effects: ['re-send ReserveStock to syncbridge-erp-commands.fifo with commandId c3', 'mark REPLAY_REQUESTED'],
            risk: 'IDEMPOTENT_REPLAY', riskReason: 'The ERP stores the response for this Idempotency-Key.' });
        await flush();
        const items = el.shadowRoot.querySelectorAll('.effects li');
        expect(Array.from(items, (li) => li.textContent)).toEqual([
            're-send ReserveStock to syncbridge-erp-commands.fifo with commandId c3', 'mark REPLAY_REQUESTED']);
        expect(el.shadowRoot.querySelector('.risk').textContent).toContain('IDEMPOTENT_REPLAY');
    });

    it('blocks the action when the dry run says it is not allowed, whatever the reason', async () => {
        const el = mount({ dryRun: true, allowed: false, effects: [],
            blockedBy: { code: 'invalid-state', detail: 'The saga has passed its pivot' } });
        type(el, 'Customer cancelled the order by phone');
        await flush();
        expect(el.shadowRoot.querySelector('.blocked').textContent)
            .toBe('Not allowed now: The saga has passed its pivot (invalid-state)');
        expect(el.shadowRoot.querySelector('.confirm').disabled).toBe(true);
    });

    it('cancels', async () => {
        const el = mount(undefined);
        const handler = jest.fn();
        el.addEventListener('cancel', handler);
        el.shadowRoot.querySelector('.cancel').click();
        expect(handler).toHaveBeenCalledTimes(1);
    });
});
