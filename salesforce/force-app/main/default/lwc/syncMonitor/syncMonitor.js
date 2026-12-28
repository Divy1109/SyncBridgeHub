import { LightningElement } from 'lwc';
import access from '@salesforce/apex/SyncMonitorController.access';
import read from '@salesforce/apex/SyncMonitorController.read';
import { errorMessage, itemsOf } from 'c/syncMonitorUtils';
import { DIFFS, TABS } from './tabs';

/**
 * CMP-14 Sync Monitor (FR-37): Overview, Records, Sagas, DLQ, Conflicts and Reconciliation tabs over the ops-api,
 * through SyncMonitorController only. The caller's role (from their permission set) decides which actions appear.
 */
export default class SyncMonitor extends LightningElement {
    tabs = TABS;
    role;
    error;
    status;
    statusError;
    statusLoadedAt;
    searchField = 'sfId';
    searchValue = '';
    query = '';
    timeline;
    diffs;

    searchOptions = [
        { label: 'Salesforce ID', value: 'sfId' },
        { label: 'ERP ID', value: 'erpId' },
        { label: 'Correlation ID', value: 'correlationId' }
    ];

    async connectedCallback() {
        try {
            const a = await access();
            this.role = a.role;
        } catch (e) {
            this.error = errorMessage(e);
            return;
        }
        await this.loadStatus();
    }

    /** API-01; also after every action, so counts follow what the operator just did. */
    async loadStatus() {
        try {
            const result = await read({ path: '/status' });
            this.status = JSON.parse(result.body);
            this.statusError = undefined;
            this.statusLoadedAt = this.status.generatedAt;
        } catch (e) {
            this.statusError = errorMessage(e);
        }
    }

    get statusErrorText() {
        return this.statusLoadedAt
            ? `${this.statusError} Showing the state of ${this.statusLoadedAt}.`
            : this.statusError;
    }

    get summary() {
        const s = this.status;
        if (!s) {
            return [];
        }
        const b = s.backlogs || {};
        const g = s.governor || {};
        const lags = ((s.listener && s.listener.channels) || []).map((c) => `${c.channel} ${c.lagSeconds == null ? 'no events yet' : `${c.lagSeconds} s`}`);
        const last = s.lastReconciliation;
        return [
            { label: 'Listener lag', value: lags.join(', ') || 'no channels' },
            { label: 'Inbox pending', value: `${b.inboxPending} (oldest ${b.inboxOldestAgeSeconds} s)` },
            { label: 'Inbox blocked', value: String(b.inboxQuarantined) },
            { label: 'Outbox unpublished', value: `${b.outboxUnpublished} (oldest ${b.outboxOldestAgeSeconds} s)` },
            { label: 'Salesforce writes pending', value: `${b.sfWritesPending} (oldest ${b.sfWritesOldestAgeSeconds} s)` },
            { label: 'DLQ open', value: String((s.dlq || {}).open) },
            { label: 'Open conflicts', value: String((s.conflicts || {}).open) },
            { label: 'Stuck sagas', value: String((s.sagas || {}).stuck) },
            { label: 'API budget', value: `${g.state}, share ${g.sharePercent}%, used ${g.observedUsed} of ${g.observedMax}` },
            { label: 'Last reconciliation', value: last ? `${last.status}, ${last.diffsFound} diffs` : 'none yet' }
        ];
    }

    handleSearchField(event) {
        this.searchField = event.detail.value;
    }

    handleSearchValue(event) {
        this.searchValue = event.detail.value;
    }

    async handleSearch() {
        const value = (this.searchValue || '').trim();
        this.query = value ? `${this.searchField}=${encodeURIComponent(value)}` : '';
        this.timeline = undefined;
        await Promise.resolve();
        const records = this.template.querySelector('c-sync-panel[data-key="records"]');
        if (records) {
            records.load();
        }
    }

    /** API-36 for the chosen record. */
    async handleTimeline(event) {
        const row = event.detail.row;
        try {
            const result = await read({ path: `/sync-records/${encodeURIComponent(row.id)}/timeline` });
            const body = JSON.parse(result.body);
            this.timeline = {
                title: `Timeline · ${row.entity} ${row.sfId || row.erpId}${body.truncated ? ' (first 500)' : ''}`,
                entries: itemsOf(body).map((e, i) => ({ ...e, key: `${i}-${e.ref}` }))
            };
        } catch (e) {
            this.timeline = { title: `Timeline unavailable: ${errorMessage(e)}`, entries: [] };
        }
    }

    /** Shows the diffs of the chosen run; a panel already on screen is re-read for the new run. */
    async handleDiffs(event) {
        const shown = Boolean(this.diffs);
        this.diffs = { ...DIFFS, title: `Diffs of run ${event.detail.row.id}`,
            path: DIFFS.path.replace('{runId}', encodeURIComponent(event.detail.row.id)) };
        if (shown) {
            await Promise.resolve();
            this.template.querySelector('c-sync-panel[data-key="diffs"]').load();
        }
    }
}
