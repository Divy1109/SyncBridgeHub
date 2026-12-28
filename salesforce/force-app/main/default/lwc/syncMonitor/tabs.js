/**
 * The tabs of docs/06 §8 and their actions with the least role of docs/11 §3. Paths and bodies use `{field}`
 * placeholders filled from the row; `dryRun` marks the recovery mutations that are previewed first (§2.10).
 */
const VIEWER = 'VIEWER';
const OPERATOR = 'OPERATOR';
const ADMIN = 'ADMIN';

const text = (label, fieldName) => ({ label, fieldName, type: 'text' });
const date = (label, fieldName) => ({
    label,
    fieldName,
    type: 'date',
    typeAttributes: { year: 'numeric', month: 'short', day: '2-digit', hour: '2-digit', minute: '2-digit' }
});
const number = (label, fieldName) => ({ label, fieldName, type: 'number' });

export const FLOWS = {
    key: 'flows',
    title: 'Flows',
    path: '/flows',
    keyField: 'flowId',
    columns: [text('Flow', 'flowId'), text('State', 'state'), text('Effect', 'effect'), text('Reason', 'reason')],
    actions: [
        { name: 'pause', label: 'Pause', least: OPERATOR, method: 'PUT', path: '/flows/{flowId}/state',
            body: { state: 'PAUSED', expectedVersion: '{version}' } },
        { name: 'resume', label: 'Resume', least: OPERATOR, method: 'PUT', path: '/flows/{flowId}/state',
            body: { state: 'RUNNING', expectedVersion: '{version}' } }
    ]
};

export const RECORDS = {
    key: 'records',
    title: 'Sync records',
    path: '/sync-records',
    columns: [text('Entity', 'entity'), text('Salesforce ID', 'sfId'), text('ERP ID', 'erpId'),
        text('Status', 'status'), number('Open conflicts', 'openConflicts'), date('Last synced', 'lastSyncedAt')],
    actions: [
        { name: 'timeline', label: 'Timeline', least: VIEWER, event: 'timeline' },
        { name: 'resync', label: 'Resync', least: OPERATOR, method: 'POST', path: '/sync-records/{id}/resync',
            body: { direction: 'SF_TO_ERP' }, dryRun: true }
    ]
};

export const BLOCKED_EVENTS = {
    key: 'blocked',
    title: 'Blocked inbox events',
    path: '/inbox-events?status=QUARANTINED',
    columns: [text('Source', 'source'), text('Entity', 'entity'), text('Record', 'entityId'),
        text('Event', 'eventType'), text('Error', 'lastErrorCode'), date('Received', 'receivedAt')],
    actions: [
        { name: 'retry', label: 'Retry', least: OPERATOR, method: 'POST', path: '/inbox-events/{id}/retry',
            dryRun: true },
        { name: 'skip', label: 'Skip', least: OPERATOR, method: 'POST', path: '/inbox-events/{id}/skip', dryRun: true }
    ]
};

export const SAGAS = {
    key: 'sagas',
    title: 'Order sagas',
    path: '/sagas',
    columns: [text('Opportunity', 'businessKey'), text('Status', 'status'), text('Step', 'currentStep'),
        text('Failure', 'failureReason'), date('Deadline', 'stepDeadlineAt'), date('Updated', 'updatedAt')],
    actions: [
        { name: 'retry', label: 'Retry step', least: OPERATOR, method: 'POST', path: '/sagas/{id}/retry',
            body: { expectedVersion: '{version}' }, dryRun: true },
        { name: 'compensate', label: 'Force compensation', least: OPERATOR, method: 'POST',
            path: '/sagas/{id}/compensation', body: { expectedVersion: '{version}' }, dryRun: true }
    ]
};

export const DLQ = {
    key: 'dlq',
    title: 'Dead-letter messages',
    path: '/dlq-messages?status=NEW',
    columns: [text('Queue', 'queue'), text('Type', 'messageType'), text('Group', 'messageGroupId'),
        text('Failure', 'lastFailureCode'), number('Receives', 'receiveCount'), date('Ingested', 'ingestedAt')],
    actions: [
        { name: 'replay', label: 'Replay', least: OPERATOR, method: 'POST', path: '/dlq-messages/{id}/replay',
            dryRun: true },
        { name: 'discard', label: 'Discard', least: ADMIN, method: 'POST', path: '/dlq-messages/{id}/discard',
            dryRun: true }
    ]
};

export const CONFLICTS = {
    key: 'conflicts',
    title: 'Open conflicts',
    path: '/conflicts?status=OPEN',
    columns: [text('Type', 'caseType'), text('Entity', 'entity'), text('Field group', 'fieldGroup'),
        text('Strategy', 'strategyApplied'), date('Opened', 'createdAt')],
    actions: [
        { name: 'takeSalesforce', label: 'Take Salesforce', least: OPERATOR, method: 'POST',
            path: '/conflicts/{id}/resolution', body: { resolution: 'TAKE_SALESFORCE', expectedVersion: '{version}' },
            dryRun: true },
        { name: 'takeErp', label: 'Take ERP', least: OPERATOR, method: 'POST', path: '/conflicts/{id}/resolution',
            body: { resolution: 'TAKE_ERP', expectedVersion: '{version}' }, dryRun: true }
    ]
};

export const RUNS = {
    key: 'runs',
    title: 'Reconciliation runs',
    path: '/reconciliation-runs',
    columns: [text('Trigger', 'trigger'), text('Status', 'status'), number('Diffs', 'diffsFound'),
        date('Started', 'startedAt'), date('Completed', 'completedAt')],
    actions: [{ name: 'diffs', label: 'Show diffs', least: VIEWER, event: 'diffs' }],
    panelActions: [
        { name: 'runNow', label: 'Run now', least: OPERATOR, method: 'POST', path: '/reconciliation-runs',
            body: { scope: ['account', 'opportunity', 'product', 'price'] } }
    ]
};

/** The diffs of one run; the parent sets the run's path. */
export const DIFFS = {
    key: 'diffs',
    title: 'Diffs',
    path: '/reconciliation-runs/{runId}/diffs',
    columns: [text('Entity', 'entity'), text('Salesforce ID', 'sfId'), text('ERP ID', 'erpId'),
        text('Type', 'diffType'), text('Field group', 'fieldGroup'), text('Repair', 'repairAction'),
        text('Status', 'status'), text('Failure', 'failure')],
    // FC-46: why Salesforce refused the repair write (details.repairFailure, API-29)
    row: (item) => {
        const f = item.details && item.details.repairFailure;
        return { failure: f ? `${f.code}: ${f.message}` : '' };
    },
    actions: [
        { name: 'repair', label: 'Repair', least: OPERATOR, method: 'POST', path: '/reconciliation-diffs/{id}/repair',
            dryRun: true },
        { name: 'dismiss', label: 'Dismiss', least: OPERATOR, method: 'POST',
            path: '/reconciliation-diffs/{id}/dismissal' }
    ]
};

export const TABS = [
    { name: 'overview', label: 'Overview', overview: true, panels: [FLOWS] },
    { name: 'records', label: 'Records', records: true, panels: [RECORDS, BLOCKED_EVENTS] },
    { name: 'sagas', label: 'Sagas', panels: [SAGAS] },
    { name: 'dlq', label: 'DLQ', panels: [DLQ] },
    { name: 'conflicts', label: 'Conflicts', panels: [CONFLICTS] },
    { name: 'reconciliation', label: 'Reconciliation', reconciliation: true, panels: [RUNS] }
];
