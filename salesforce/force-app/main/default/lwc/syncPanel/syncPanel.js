import { LightningElement, api } from 'lwc';
import { ShowToastEvent } from 'lightning/platformShowToastEvent';
import read from '@salesforce/apex/SyncMonitorController.read';
import preview from '@salesforce/apex/SyncMonitorController.preview';
import mutate from '@salesforce/apex/SyncMonitorController.mutate';
import { allows, errorMessage, fill, itemsOf, newKey } from 'c/syncMonitorUtils';

/**
 * One list of the Sync Monitor (docs/06 §8) with the actions the caller's role allows (FR-37). An action with a dry
 * run is previewed first (FR-44); every action asks for a reason, sends one Idempotency-Key per click and re-reads
 * the list afterwards. A view action (`event`) only tells the parent, e.g. to show a timeline.
 *
 * `config`: `{ key, title, path, keyField?, columns, actions?, panelActions? }`; an action is
 * `{ name, label, least, method, path, body?, dryRun?, event? }` with `{field}` placeholders filled from the row.
 */
export default class SyncPanel extends LightningElement {
    @api config;
    @api role;
    @api query = '';

    rows = [];
    error;
    loadedAt;
    masked = false;
    loading = false;
    busy = false;
    dialog;

    connectedCallback() {
        this.load();
    }

    /** Reads the list again (also after each action). */
    @api
    async load() {
        this.loading = true;
        try {
            const separator = this.config.path.includes('?') ? '&' : '?';
            const path = this.query ? `${this.config.path}${separator}${this.query}` : this.config.path;
            const result = await read({ path });
            const keyField = this.config.keyField || 'id';
            this.rows = itemsOf(JSON.parse(result.body || '{}')).map((item) => ({
                ...item,
                ...(this.config.row ? this.config.row(item) : {}),
                _key: String(item[keyField])
            }));
            this.masked = result.masked === true;
            this.error = undefined;
            this.loadedAt = new Date().toISOString();
        } catch (e) {
            this.error = errorMessage(e);
        } finally {
            this.loading = false;
        }
    }

    get rowActions() {
        return (this.config.actions || []).filter((a) => allows(this.role, a.least));
    }

    get panelActions() {
        return (this.config.panelActions || []).filter((a) => allows(this.role, a.least));
    }

    get columns() {
        const columns = [...this.config.columns];
        const actions = this.rowActions;
        if (actions.length > 0) {
            columns.push({
                type: 'action',
                typeAttributes: { rowActions: actions.map((a) => ({ label: a.label, name: a.name })) }
            });
        }
        return columns;
    }

    get showEmpty() {
        return !this.loading && !this.error && this.rows.length === 0;
    }

    /** CMP-14: ops-api unreachable → the error with the time of the last good read. */
    get errorText() {
        return this.loadedAt ? `${this.error} Last loaded ${this.loadedAt}.` : this.error;
    }

    handleRefresh() {
        this.load();
    }

    handleRowAction(event) {
        const action = this.rowActions.find((a) => a.name === event.detail.action.name);
        if (action) {
            this.start(action, event.detail.row);
        }
    }

    handlePanelAction(event) {
        const action = this.panelActions.find((a) => a.name === event.target.dataset.name);
        if (action) {
            this.start(action, {});
        }
    }

    async start(action, row) {
        if (action.event) {
            this.dispatchEvent(new CustomEvent(action.event, { detail: { row } }));
            return;
        }
        const path = fill(action.path, row);
        const body = action.body ? fill(action.body, row) : {};
        let previewResult;
        if (action.dryRun) {
            try {
                const result = await preview({ method: action.method, path, body: JSON.stringify(body) });
                previewResult = JSON.parse(result.body);
            } catch (e) {
                this.toast('error', errorMessage(e));
                return;
            }
        }
        const subject = row[this.config.keyField || 'id'];
        this.dialog = {
            title: subject ? `${action.label} · ${subject}` : action.label,
            confirmLabel: action.label,
            action,
            path,
            body,
            preview: previewResult,
            key: newKey()
        };
    }

    handleCancel() {
        this.dialog = undefined;
    }

    async handleConfirm(event) {
        const d = this.dialog;
        this.busy = true;
        try {
            await mutate({
                method: d.action.method,
                path: d.path,
                body: JSON.stringify(d.body),
                reason: event.detail.reason,
                idempotencyKey: d.key
            });
            this.toast('success', `${d.action.label}: done.`);
            this.dialog = undefined;
            await this.load();
            this.dispatchEvent(new CustomEvent('changed'));
        } catch (e) {
            // the dialog stays open with the same key: confirming again repeats the same request (idempotent)
            this.toast('error', errorMessage(e));
        } finally {
            this.busy = false;
        }
    }

    toast(variant, message) {
        this.dispatchEvent(new ShowToastEvent({ title: 'Sync Monitor', message, variant }));
    }
}
