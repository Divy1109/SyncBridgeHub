import { LightningElement, api } from 'lwc';
import read from '@salesforce/apex/SyncMonitorController.read';
import { errorMessage, itemsOf } from 'c/syncMonitorUtils';

/**
 * CMP-14 record page component for Account and Opportunity (docs/06 §8): the record's sync status from API-05 and,
 * on request, its timeline from API-36. Read-only; actions live in the Sync Monitor.
 */
export default class SyncRecordStatus extends LightningElement {
    @api recordId;
    @api objectApiName;

    record;
    error;
    loaded = false;
    timeline;

    async connectedCallback() {
        try {
            const result = await read({ path: `/sync-records?sfId=${encodeURIComponent(this.recordId)}&limit=1` });
            this.record = itemsOf(JSON.parse(result.body))[0];
        } catch (e) {
            this.error = errorMessage(e);
        } finally {
            this.loaded = true;
        }
    }

    get objectLabel() {
        return this.objectApiName === 'Opportunity' ? 'opportunity' : 'account';
    }

    get erpId() {
        return this.record.erpId || 'not linked yet';
    }

    get lastSynced() {
        return this.record.lastSyncedAt || 'never';
    }

    get warnings() {
        const parts = [];
        if (this.record.openConflicts > 0) {
            parts.push(`${this.record.openConflicts} open conflict(s)`);
        }
        if (this.record.blockedInboxEvents > 0) {
            parts.push(`${this.record.blockedInboxEvents} blocked event(s)`);
        }
        return parts.join(' · ');
    }

    get hasWarnings() {
        return this.warnings.length > 0;
    }

    async handleTimeline() {
        try {
            const result = await read({ path: `/sync-records/${encodeURIComponent(this.record.id)}/timeline` });
            this.timeline = itemsOf(JSON.parse(result.body)).map((e, i) => ({ ...e, key: `${i}-${e.ref}` }));
        } catch (e) {
            this.error = errorMessage(e);
        }
    }
}
