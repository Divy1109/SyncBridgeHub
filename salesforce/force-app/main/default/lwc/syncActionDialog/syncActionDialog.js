import { LightningElement, api } from 'lwc';

/**
 * Asks for the reason every Sync Monitor action needs (10–500 characters, docs/06 §8) and shows the dry-run preview
 * (FR-44): what will happen and its risk, or why the action is blocked now. Fires `confirm` with the trimmed reason.
 */
export default class SyncActionDialog extends LightningElement {
    @api title;
    @api confirmLabel = 'Confirm';
    @api preview;
    @api busy = false;

    reason = '';

    get blocked() {
        return Boolean(this.preview) && this.preview.allowed === false;
    }

    get blockedText() {
        const b = (this.preview && this.preview.blockedBy) || {};
        return [b.detail, b.code ? `(${b.code})` : null].filter(Boolean).join(' ');
    }

    get effects() {
        const list = (this.preview && this.preview.effects) || [];
        return list.map((text, i) => ({ key: String(i), text }));
    }

    get reasonValid() {
        const n = this.reason.trim().length;
        return n >= 10 && n <= 500;
    }

    get confirmDisabled() {
        return this.busy || this.blocked || !this.reasonValid;
    }

    handleReason(event) {
        this.reason = (event.detail && event.detail.value) || '';
    }

    handleCancel() {
        this.dispatchEvent(new CustomEvent('cancel'));
    }

    handleConfirm() {
        if (!this.confirmDisabled) {
            this.dispatchEvent(new CustomEvent('confirm', { detail: { reason: this.reason.trim() } }));
        }
    }
}
